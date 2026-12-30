import time
import random
import socket
from typing import List, Set, Tuple
from PySide6.QtCore import QThread, Signal

from .supabase_api import SupabaseAdminApi
from .models import UserDto, GroupDto, GlobalConfigDto, AutoPairingDto

# ─── CONFIG ───────────────────────────────────────────────────────────────────
STALE_PAIR_TIMEOUT_MS = 120_000   # Configuration
REQUIRE_PING_CHECK = False  # Set to False to allow pairing without prior ping check
BLOCK_SAME_CARRIER = True
SAME_CARRIER_ALLOW_PERCENT = 20
MAX_CONCURRENT_PAIRS = 4
# ──────────────────────────────────────────────────────────────────────────────


class PairingService(QThread):
    """Refined Pairing Service following logic in 13-LOGIC-TU-DONG-GOI-DAY-DU.md"""
    finished      = Signal()
    log_message   = Signal(str)
    state_updated = Signal(object, object, list, list, dict)  # (GlobalConfigDto, AutoPairingDto, List[GroupDto], List[UserDto], Dict[str, dict])
    cycle_completed = Signal(str, str)  # scope_type, scope_id

    def __init__(self, api: SupabaseAdminApi, room_code: str):
        super().__init__()
        self.api = api
        self.room_code = room_code
        self.device_id = f"Desktop_{socket.gethostname()}"

        self._is_running = False
        self._reserved_phones: Set[str] = set()
        self._cycle_count = 0
        self._interval_ms = 5000

        # ── PairHealthMonitor State ──
        # key -> {'start_ts': ms, 'reason': str, 'phones': [str]}
        self._pending_health_checks: dict = {}
        self._health_check_duration_ms = 26_500  # ~26.5s wait as per MD

        # ── Recall State ──
        # key = pair_key e.g. "0901-0902", value = {'initiator': phone, 'receiver': phone, 'deadline_ms': int, ...}
        self._pending_recalls: dict = {}

        self._is_controller = False # Initialize state

    # ── Service Lifecycle ──────────────────────────────────────────────────────

    def start(self, interval_ms: int = 5000):
        if not self._is_running:
            self._interval_ms = interval_ms
            self._is_running = True
            super().start()

    def stop(self):
        if self._is_running:
            self._is_running = False
            self.wait(2000)
            self._dbg("⏹ PairingService stopped")

    def _dbg(self, msg: str):
        print(f"[PAIRING] {msg}")
        self.log_message.emit(msg)

    # ── Main Cycle ─────────────────────────────────────────────────────────────

    def run(self):
        while self._is_running:
            self._run_cycle()
            for _ in range(self._interval_ms // 100):
                if not self._is_running:
                    break
                time.sleep(0.1)

    def _run_cycle(self):
        self._cycle_count += 1
        cycle = self._cycle_count
        try:
            # 1. Fetch data for UI update regardless of controller status
            config    = self.api.get_global_config(self.room_code)
            auto_p    = self.api.get_auto_pairing(self.room_code)
            groups    = self.api.get_groups(self.room_code)
            all_users = self.api.get_users(self.room_code)

            if not config: return

            # self.state_updated.emit moved to end of cycle to show updated states immediately

            # 2. Controller check - only the controller can modify states/send signals
            is_controller = self.api.claim_controller(self.room_code, self.device_id)
            self._is_controller = is_controller # Store for sub-methods

            if not is_controller:
                # If we are not the controller, ONLY run health monitor to clear local memory.
                # any_active=False ensures we don't start new checks or recalls,
                # and internal check ensures we don't call clear APIs.
                self._run_health_monitor(all_users, False)
                return

            # 3. Determine active scopes
            global_active = auto_p and auto_p.enabled
            master_active = config and config.master_auto_call_enabled
            active_groups = [g for g in groups if g.auto_pairing_enabled]
            any_active    = global_active or master_active or len(active_groups) > 0

            # 4. Health Monitor & Cleanup (Cases 3-6)
            try:
                self._run_health_monitor(all_users, any_active)
            except Exception as e:
                self._dbg(f"  [ERROR] Monitor cycle failed: {e}")

            # Process active scopes only if enabled
            if any_active:
                if global_active:
                    self._process_scope(all_users, None)
                else:
                    if master_active:
                        for g in groups:
                            if g.auto_pairing_enabled:
                                mems = [u for u in all_users if u.group_id == g.id]
                                self._process_scope(mems, g.id)
                    else:
                        for g in active_groups:
                            mems = [u for u in all_users if u.group_id == g.id]
                            self._process_scope(mems, g.id)
            
            # 4. Emit state AFTER processing to show new pairings/statuses immediately
            self.state_updated.emit(config, auto_p, groups, all_users, self._pending_health_checks)

        except Exception as e:
            import traceback
            self._dbg(f"[#{cycle}] ❌ CYCLE ERROR: {e}\n{traceback.format_exc()}")

    # ── Health Monitor (Cases 2-6) ─────────────────────────────────────────────

    def _run_health_monitor(self, all_users: List[UserDto], any_active: bool):
        """Implements Cases 2-6 from section 10 of MD 13."""
        now           = int(time.time() * 1000)
        user_map      = {u.phone: u for u in all_users}
        is_controller = self._is_controller # Use stored state

        # ── Part A: Evaluate finished health checks (after 26.5s wait) ──
        finished_keys = []
        # Use list() to avoid dictionary mutation error during iteration
        for key, check in list(self._pending_health_checks.items()):
            try:
                if now - check['start_ts'] >= self._health_check_duration_ms:
                    self._dbg(f"  [HEALTH] Timeout reached for {key}. Evaluating...")
                    self._evaluate_health_check_result(key, check, user_map)
                    finished_keys.append(key)
            except Exception as e:
                self._dbg(f"  [ERROR] Health evaluation error for {key}: {e}")
                finished_keys.append(key) # Clear it to avoid infinite error loop

        for k in finished_keys:
            self._pending_health_checks.pop(k, None)

        # ── Part B: Evaluate pending recalls ──
        self._run_pending_recalls(now, user_map)

        # ── Part C: Cleanup Orphaned/Mismatched Pairs & Detect new issues ──
        for u in all_users:
            if not u.current_partner:
                continue

            p = user_map.get(u.current_partner)

            # Cleanup mismatch immediately
            if not p:
                if is_controller:
                    self._dbg(f"  [CLEANUP] {u.phone} points to non-existent {u.current_partner}")
                    self.api.clear_auto_pairing_state(u.phone)
                continue

            if p.current_partner != u.phone:
                # Nếu P trống partner nhưng U vẫn trỏ tới P -> Thử 'HEAL' (khôi phục link) thay vì xóa ngay
                # Thường do device app tự ý xóa partner trong DB
                if is_controller and not p.current_partner and u.pair_role:
                    self._dbg(f"  [HEAL] Detect link break: {u.phone}->{p.phone} but {p.phone}->EMPTY. Restoring...")
                    role_p = "receiver" if u.pair_role == "initiator" else "initiator"
                    # Khôi phục link cho P, giữ nguyên pair_timestamp của U
                    self.api.update_user_pairing(p.phone, u.phone, role_p, u.pair_timestamp)
                else:
                    if is_controller:
                        self._dbg(f"  [CLEANUP] Orphan/Mismatch: {u.phone}(->{u.current_partner}) type: WrongPartner({p.current_partner})")
                        self.api.clear_auto_pairing_state(u.phone)
                continue

            # ── Part D: Detect issues (only if auto-call system is active) ──
            if not any_active:
                continue
            if u.phone in self._reserved_phones:
                continue

            pair_key = "-".join(sorted([u.phone, p.phone]))

            # Skip if pair is already being handled
            if pair_key in self._pending_health_checks:
                continue
            if pair_key in self._pending_recalls:
                continue

            # CASE 1: One or both machines in pair are offline (status_paring=0)
            # Immediate check if they are currently supposed to be in a session
            if (not u.status_paring or not p.status_paring):
                self._initiate_health_check(
                    pair_key, [u.phone, p.phone],
                    f"CASE 1: offline_detected (U:{u.status_paring}, P:{p.status_paring})"
                )
                continue

            # Use max of pair_duration and status_duration to avoid missing stuck states
            pair_dur   = now - (u.pair_timestamp or 0)
            status_dur = now - (u.status_timestamp or 0)
            dur        = max(pair_dur, status_dur)

            # Dynamic Thresholds from user config
            h_delay = max(
                int(getattr(u, "hangup_delay_sec", 0) or 0),
                int(getattr(u, "max_hangup_delay_sec", 0) or 0)
            )
            if h_delay <= 0:
                h_delay = 25
            h_threshold = (h_delay + 3) * 1000

            r_delay = max(
                int(getattr(u, "recall_delay_sec", 0) or 0),
                int(getattr(u, "max_recall_delay_sec", 0) or 0)
            )
            if r_delay <= 0:
                r_delay = 15
            r_threshold = (r_delay + 3) * 1000

            # Lỗi 2 máy đều cùng trạng thái calling hoặc nhận -> Lỗi trạng thái
            invalid_combination = (u.status == p.status and u.status in ("calling", "receiving"))
            if invalid_combination:
                self._initiate_health_check(
                    pair_key, [u.phone, p.phone],
                    f"CASE 4: invalid_combination ({u.status} & {p.status})"
                )
                continue

            # CASE 3: Partner stuck in "calling" or "receiving" but didn't connect/timeout
            if (u.status == "calling" or u.status == "receiving"):
                p_h_delay = max(
                    int(getattr(u, "hangup_delay_sec", 0) or 0),
                    int(getattr(u, "max_hangup_delay_sec", 0) or 0)
                )
                if p_h_delay <= 0: p_h_delay = 25
                
                # Máy gọi k tự ngắt sau 25s do đệm quá dài. Chỉ cộng thêm 3s đệm.
                stuck_threshold = (p_h_delay + 3) * 1000
                
                if dur > stuck_threshold:
                    self._initiate_health_check(
                        pair_key, [u.phone, p.phone],
                        f"CASE 3: stuck_in_{u.status} ({p_h_delay}s)"
                    )

            # CASE 5: User stuck in "waiting_recall" (đang đợi máy kia gọi lại hoặc chuẩn bị gọi lại)
            elif u.status == "waiting_recall" and dur > (r_threshold + 25000): # Thêm 25s đệm
                self._initiate_health_check(
                    pair_key, [u.phone, p.phone],
                    f"CASE 5: recall_stuck ({r_delay}s)"
                )

            # CASE 6: Both idle but still paired → trigger recall (like Android)
            elif u.status == "idle" and p.status == "idle":
                self._handle_both_idle_recall(u, p, pair_key, now, dur)

    # ── CASE 6: Recall Logic ───────────────────────────────────────────────────

    def _handle_both_idle_recall(
        self, u: UserDto, p: UserDto, pair_key: str, now: int, dur: int
    ):
        """
        CASE 6 - Khi cả 2 máy về idle nhưng vẫn còn paired:
          → Desktop gửi recall_command cho 'receiver' để gọi lại 'caller'.
          → Nếu receiver không gọi lại trong thời gian cho phép → Dissolve pair.

        Tương đương RecallHandler.kt trong Android.
        """
        BOTH_IDLE_MIN_MS = 2_000   # Giảm xuống 2s để recall nhanh hơn
        BOTH_IDLE_MAX_MS = 30_000  # Tăng lên 30s đệm

        if dur < BOTH_IDLE_MIN_MS:
            return  # Còn quá sớm, chờ thêm máy ổn định trạng thái rảnh

        # Xác định initiator / receiver theo pair_role
        if u.pair_role == "initiator":
            initiator, receiver = u, p
        elif p.pair_role == "initiator":
            initiator, receiver = p, u
        else:
            # Không có pair_role → không thể xác định role → Dissolve sớm để giải phóng
            if dur > 10_000:
                self._dbg(
                    f"  [CASE 6] {u.phone}<->{p.phone}: "
                    f"cả 2 rảnh {dur//1000}s nhưng mất role → Dissolve"
                )
                self._dissolve_pair(u.phone, p.phone, "both_idle_no_role")
            return

        # Nếu bidirectional_completed → gọi cả 2 chiều xong → Dissolve
        bc_initiator = getattr(initiator, "bidirectional_completed", False)
        bc_recv      = getattr(receiver, "bidirectional_completed", False)

        if bc_initiator or bc_recv:
            self._dbg(
                f"  [CASE 6] {initiator.phone}<->{receiver.phone}: "
                f"Dissolve (bidirectional_completed: initiator={bc_initiator}, receiver={bc_recv})"
            )
            self._dissolve_pair(initiator.phone, receiver.phone, "bidirectional_done")
            return
        
        self._dbg(f"  [CASE 6] Chấp nhận recall: {initiator.phone}(i)<->{receiver.phone}(r) | dur={dur//1000}s")

        # Xác định recall_delay từ config của receiver
        recall_delay     = int(getattr(receiver, "recall_delay_sec", 0) or 0)
        max_recall_delay = int(getattr(receiver, "max_recall_delay_sec", 0) or 0)
        if recall_delay <= 0:
            recall_delay = 7  # Default 7s
        actual_delay = max_recall_delay if max_recall_delay > 0 else recall_delay

        recall_ts = now + actual_delay * 1000

        # ── Swap roles for Recall (Role reversal for 2nd call) ──
        self._dbg(f"  [RECALL] Hoán đổi vai trò: {receiver.phone} trở thành initiator.")
        try:
            # 1. Swap roles in database
            self.api.update_user_pairing(receiver.phone, initiator.phone, "initiator", initiator.pair_timestamp)
            self.api.update_user_pairing(initiator.phone, receiver.phone, "receiver", receiver.pair_timestamp)
            
            # 2. Mark bidirectional completed in database
            self.api.set_bidirectional_completed(initiator.phone, True)
            self.api.set_bidirectional_completed(receiver.phone, True)
            
            # 3. Update local objects for immediate UI consistency
            receiver.pair_role = "initiator"
            receiver.bidirectional_completed = True
            initiator.pair_role = "receiver"
            initiator.bidirectional_completed = True
        except Exception as api_err:
            self._dbg(f"  [ERROR] Lỗi hoán đổi vai trò trên DB: {api_err}")

        # 1. Cập nhật trạng thái NEW initiator (old receiver) → waiting_recall
        self.api.update_user_status(receiver.phone, "waiting_recall", recall_ts)
        # Update local object for immediate UI refresh
        receiver.status = "waiting_recall"
        receiver.recall_timestamp = recall_ts
        receiver.status_timestamp = now

        # 2. Lưu vào pending_recalls để xử lý theo thời gian thực (đợi countdown xong mới gửi lệnh)
        self._pending_recalls[pair_key] = {
            'initiator':       receiver.phone, # Đã đảo vai trò: receiver cũ là người gọi lại
            'receiver':        initiator.phone,
            'trigger_ts':      recall_ts,      # Thời điểm thực tế sẽ phát lệnh gọi
            'is_triggered':    False,          # Cờ đánh dấu đã gửi tín hiệu hay chưa
            'deadline_ms':     recall_ts + 45000, # Hạn cuối để dissolve nếu ko gọi được
        }
        self._dbg(f"  [RECALL] Đã lên lịch gọi lại: {receiver.phone} calls {initiator.phone} tại {recall_ts}")

    def _run_pending_recalls(self, now: int, user_map: dict):
        """Kiểm tra recall đã kích hoạt — nếu quá deadline mà receiver chưa gọi → dissolve."""
        done_keys = []

        for key, recall in list(self._pending_recalls.items()):
            try:
                initiator_phone = recall['initiator']
                receiver_phone  = recall['receiver']

                initiator = user_map.get(initiator_phone)
                receiver  = user_map.get(receiver_phone)

                if not initiator or not receiver:
                    done_keys.append(key)
                    continue

                # Nếu pair đã bị dissolved (từ nguồn khác) → xóa
                if (initiator.current_partner != receiver_phone or
                        receiver.current_partner != initiator_phone):
                    self._dbg(
                        f"  [RECALL] {initiator_phone}<->{receiver_phone} "
                        f"đã dissolved bên ngoài → bỏ qua"
                    )
                    done_keys.append(key)
                    continue

                # ── Kích hoạt cuộc gọi (Trigger) ──
                if now >= recall['trigger_ts'] and not recall.get('is_triggered', False):
                    self._dbg(f"  [RECALL] 🚀 Đã đủ thời gian chờ, phát lệnh gọi: {initiator_phone} -> {receiver_phone}")
                    # Gửi tín hiệu 'call' cho máy nhận trước để chuẩn bị auto-answer
                    self.api.send_signal(receiver_phone, self.room_code, "call", from_phone=initiator_phone)
                    # Sau đó gửi lệnh gọi cho máy gọi
                    self.api.send_signal(initiator_phone, self.room_code, "call_command", target=receiver_phone)
                    
                    recall['is_triggered'] = True
                    # Cập nhật trạng thái máy gọi sang 'calling' để đồng bộ
                    self.api.update_user_status(initiator_phone, "calling")
                    if initiator: initiator.status = "calling"

                # Nếu đã gửi lệnh gọi, kiểm tra xem máy gọi đã bắt đầu chuyển status chưa
                if recall.get('is_triggered'):
                    if receiver and receiver.status in ("calling", "receiving"):
                        self._dbg(f"  [RECALL] ✅ {receiver_phone} đã nhận cuộc gọi thành công.")
                        done_keys.append(key)
                        continue
                    if initiator and initiator.status in ("calling", "talking"): #talking nghĩa là đã thông
                         self._dbg(f"  [RECALL] ✅ {initiator_phone} đã bắt đầu quay số.")
                         # Chúng ta vẫn để nó trong list đến khi receiver bắt máy hoặc hết deadline
                
                # Còn trong cửa sổ chờ trigger hoặc chờ deadline
                if now < recall['deadline_ms'] and not (recall.get('is_triggered') and now > recall['deadline_ms']):
                    continue

                # ── Quá deadline ──
                if receiver.status_paring:
                    self._dbg(
                        f"  [RECALL] ⚠️ {receiver_phone} timeout sau "
                        f"{recall['recall_delay_ms']//1000}s, không gọi lại → Dissolve"
                    )
                else:
                    self._dbg(
                        f"  [RECALL] ✗ {receiver_phone} offline, không gọi lại "
                        f"→ Dissolve + Mark disconnected"
                    )
                    try: self.api.set_user_disconnected(receiver_phone, True)
                    except: pass

                self._dissolve_pair(initiator_phone, receiver_phone, "recall_timeout")
                done_keys.append(key)
            except Exception as e:
                self._dbg(f"  [ERROR] Recall check error for {key}: {e}")
                done_keys.append(key)

        for k in done_keys:
            self._pending_recalls.pop(k, None)

    def _dissolve_pair(self, phone1: str, phone2: str, reason: str):
        """Giải tán cặp ghép: clear state cho cả 2 user."""
        self._dbg(f"  [DISSOLVE] {phone1} <-> {phone2} ({reason})")
        self.api.clear_auto_pairing_state(phone1)
        self.api.clear_auto_pairing_state(phone2)

    # ── Health Check ───────────────────────────────────────────────────────────

    def _initiate_health_check(self, key: str, phones: list, reason: str):
        self._dbg(f"🔍 Health Check [{reason}]: Pinging {phones} (wait 26.5s)")

        # Immediate hangup for CASE 3/4 (don't wait the full 26.5s)
        # CASE 5 (Recall) should NOT hangup immediately as they might just be slow to dial
        if any(c in reason for c in ["CASE 3", "CASE 4"]):
            for p in phones:
                self.api.send_signal(p, self.room_code, "hangup_command", from_phone="system")

        self.api.batch_reset_status_paring(phones)
        for p in phones:
            self.api.send_status_check(p, self.room_code)

        self._pending_health_checks[key] = {
            'start_ts': int(time.time() * 1000),
            'reason':   reason,
            'phones':   phones,
        }

    def _evaluate_health_check_result(self, key: str, check: dict, user_map: dict):
        self._dbg(f"⏱ Evaluating Health Check [{check['reason']}] for {check['phones']}")
        offline_phones = []
        is_all_ok = True

        # 1. Evaluate each phone's status
        for phone in check['phones']:
            u = user_map.get(phone)
            is_ok = False

            if u and u.status_paring:  # Device replied to ping
                balance_ok = u.account_balance > 0 or u.always_pair_zero_balance
                if balance_ok:
                    if u.disconnected:
                        self._dbg(f"  ✓ {phone}: Đã reconnect, xóa cờ disconnected")
                        self.api.set_user_disconnected(phone, False)
                    is_ok = True
                else:
                    self._dbg(f"  ✗ {phone}: Hết số dư")
            else:
                self._dbg(f"  ✗ {phone}: Offline (không phản hồi ping)")
                offline_phones.append(phone)

            if not is_ok:
                is_all_ok = False

        # 2. Process based on overall pair health
        if is_all_ok:
            if any(c in check['reason'] for c in ["CASE 3", "CASE 4", "CASE 5"]):
                self._dbg(f"  [HEALTH] All OK. Forcing 'idle' for {check['phones']} to trigger Recall cycle.")
                for phone in check['phones']:
                    u = user_map.get(phone)
                    try:
                        self.api.update_user_status(phone, "idle")
                        if u:
                            u.status = "idle"
                            u.status_timestamp = int(time.time() * 1000)
                    except Exception as api_err:
                        self._dbg(f"  [ERROR] Failed to force idle logic for {phone}: {api_err}")
            else:
                self._dbg(f"  [HEALTH] All OK (Timeout Restart). Continuing...")
        else:
            self._dbg(f"  [HEALTH] Pair failed health check. Dissolving all in check.")
            for phone in check['phones']:
                try:
                    self.api.clear_auto_pairing_state(phone)
                    self.api.send_signal(phone, self.room_code, "hangup_command", from_phone="system")
                except Exception as api_err:
                    self._dbg(f"  [ERROR] Failed API cleanup for {phone}: {api_err}")

        if offline_phones:
            self._dbg(f"  ⚠️ Marking disconnected: {offline_phones}")
            for phone in offline_phones:
                try:
                    self.api.set_user_disconnected(phone, True)
                except: pass

    # ── Scope Processing ───────────────────────────────────────────────────────

    def _process_scope(self, pool: List[UserDto], group_id: str | None):
        scope_name = group_id if group_id else "global"
        only_users = [u for u in pool if u.role == "user"]

        # Filter available users for new pairing
        available = []
        any_busy  = False # Wave pairing protection
        for u in only_users:
            # Skip users currently in health check or recall
            is_checking = any(
                u.phone in c['phones']
                for c in self._pending_health_checks.values()
            )
            is_recalling = any(
                u.phone in (r['initiator'], r['receiver'])
                for r in self._pending_recalls.values()
            )
            if is_checking or is_recalling:
                any_busy = True
                continue

            # All conditions must be met:
            if (u.status.lower() == "idle"
                    and not u.current_partner
                    and u.phone not in self._reserved_phones
                    and not u.disconnected
                    and u.status_paring           # Must have responded to ping
                    and (u.account_balance > 0 or u.always_pair_zero_balance)):
                available.append(u)

        # ── Check Cycle Completeness & Build Candidates ──
        # Detect if there are any active pairs in this scope
        active_any = any(u.current_partner for u in only_users)
        
        s_type    = "group" if group_id else "global"
        s_id      = group_id or ""
        history   = self.api.get_pairing_history(self.room_code, s_type, s_id)

        candidates = []
        
        # Nếu đang có cặp bận (calling/talking/waiting_recall), hãy chờ quy trình xong hẳn
        # Điều này tránh việc chen ngang khi máy khác chưa hoàn thành lượt.
        if active_any or any_busy:
            if self._cycle_count % 3 == 0: # Giảm log để tránh spam
                reason = "active_pairs" if active_any else "health_checks/recalls"
                self._dbg(f"  [{scope_name}] Đang có máy bận ({reason}), chờ quy trình lượt này xong...")
            return

        if len(available) >= 2:
            candidates = self._build_candidates(available, history)

        # CASE 2: No more possible candidates -> cycle might be complete
        if not candidates:
            # If no one is actively pairing/calling, trigger restart cycle
            if not active_any and len(only_users) >= 2:
                if history:
                    self._dbg(f"♻ [{scope_name}] Cycle Complete! Yêu cầu UI mô phỏng TẮT và BẬT lại tự động gọi.")
                    self.api.reset_pairing_history(self.room_code, s_type, s_id)
                    
                    # Phát tín hiệu lên UI để UI thực hiện thao tác tắt/bật lại giao diện (giống như user ấn nút)
                    # UI sẽ tự gọi disable_auto_pairing_with_hangup() sau đó gọi trigger_ping_check()
                    self.cycle_completed.emit(s_type, s_id)
                else:
                    self._dbg(f"  [{scope_name}] Không có tổ hợp khả thi (available={len(available)}), chờ...")
            return

        # Regular pairing
        try:
            selected = self._select_unique_pairs(candidates)

            if MAX_CONCURRENT_PAIRS > 0:
                selected = selected[:MAX_CONCURRENT_PAIRS]

            for u1, u2 in selected:
                self._execute_pairing(u1, u2, group_id)

        except Exception as e:
            print(f"Error in _process_scope [{scope_name}]: {e}")

    # ── Helpers ────────────────────────────────────────────────────────────────

    def _are_users_compatible(self, u1: UserDto, u2: UserDto) -> bool:
        pm1 = getattr(u1, "call_mode", "")
        pm2 = getattr(u2, "call_mode", "")
        if pm1 == "call_only"    and pm2 == "call_only":    return False
        if pm1 == "receive_only" and pm2 == "receive_only": return False
        return True

    def _determine_roles(self, u1: UserDto, u2: UserDto) -> Tuple[UserDto, UserDto]:
        m1 = getattr(u1, "call_mode", "bidirectional")
        m2 = getattr(u2, "call_mode", "bidirectional")
        if m1 == "call_only":    return u1, u2
        if m2 == "call_only":    return u2, u1
        if m1 == "receive_only": return u2, u1
        if m2 == "receive_only": return u1, u2
        return (u1, u2) if u1.phone < u2.phone else (u2, u1)

    def _build_candidates(
        self, available: List[UserDto], history: list
    ) -> List[Tuple[UserDto, UserDto]]:
        h_set = set(history)
        ready = list(available)
        random.shuffle(ready)
        cands = []
        for i in range(len(ready)):
            for j in range(i + 1, len(ready)):
                u1, u2 = ready[i], ready[j]
                if not self._are_users_compatible(u1, u2):
                    continue
                pk1 = f"{u1.phone}:{u2.phone}"
                pk2 = f"{u2.phone}:{u1.phone}"
                if pk1 not in h_set and pk2 not in h_set:
                    cands.append((u1, u2))
        random.shuffle(cands)
        return cands

    def _select_unique_pairs(
        self, candidates: List[Tuple[UserDto, UserDto]]
    ) -> List[Tuple[UserDto, UserDto]]:
        selected: List[Tuple[UserDto, UserDto]] = []
        used: Set[str] = set()
        for u1, u2 in candidates:
            if u1.phone not in used and u2.phone not in used:
                selected.append((u1, u2))
                used.add(u1.phone)
                used.add(u2.phone)
        return selected

    def _execute_pairing(self, u1: UserDto, u2: UserDto, group_id: str | None):
        res_id = f"PAIR_{int(time.time() * 1000)}_{random.randint(10, 999)}"
        if not self.api.try_reserve_users([u1.phone, u2.phone], res_id):
            return

        self._reserved_phones.update([u1.phone, u2.phone])
        initiator, receiver = self._determine_roles(u1, u2)
        now = int(time.time() * 1000)

        # Sử dụng 'initiator' thay vì 'caller' để đồng bộ với App Android
        ok_init = self.api.update_user_pairing(initiator.phone, receiver.phone, "initiator", now)
        ok_recv = self.api.update_user_pairing(receiver.phone,  initiator.phone, "receiver",  now)

        if ok_init and ok_recv:
            s_type = "group" if group_id else "global"
            s_id   = group_id or ""
            pk     = f"{initiator.phone}:{receiver.phone}"
            self.api.add_to_pairing_history(self.room_code, s_type, s_id, pk)

            # caller → "calling"  (device tự gọi)
            # receiver → "idle"   (chờ chuông đổ)
            self.api.update_user_status(initiator.phone, "calling")
            self.api.update_user_status(receiver.phone,  "idle")

            # Cập nhật local object để UI hiển thị ngay
            initiator.status = "calling"
            initiator.current_partner = receiver.phone
            initiator.pair_role = "initiator"
            initiator.pair_timestamp = now
            initiator.status_timestamp = now
            
            receiver.status = "idle"
            receiver.current_partner = initiator.phone
            receiver.pair_role = "receiver"
            receiver.pair_timestamp = now
            receiver.status_timestamp = now

            self.api.send_signal(
                initiator.phone, self.room_code, "call_command", target=receiver.phone
            )
            self.api.send_signal(
                receiver.phone, self.room_code, "call", from_phone=initiator.phone
            )
            self._dbg(
                f"✅ Pair executed: {pk} | "
                f"{initiator.phone}(caller) → {receiver.phone}(receiver) | "
                f"Reset bidirectional_completed=False"
            )
        else:
            self._dbg(
                f"❌ Pair commit failed ({initiator.phone}/{receiver.phone}), rolling back"
            )
            self.api.clear_auto_pairing_state(u1.phone)
            self.api.clear_auto_pairing_state(u2.phone)

        self._reserved_phones.discard(u1.phone)
        self._reserved_phones.discard(u2.phone)
