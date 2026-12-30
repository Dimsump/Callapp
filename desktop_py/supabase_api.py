from __future__ import annotations

import time
import uuid
from dataclasses import asdict, fields
from typing import Any
from urllib.parse import quote

import requests

try:
    from desktop_py.models import AutoPairingDto, GlobalConfigDto, GroupDto, ScheduleDto, StatDto, UserDto
except Exception:
    from models import AutoPairingDto, GlobalConfigDto, GroupDto, ScheduleDto, StatDto, UserDto


class SupabaseAdminApi:
    def __init__(self, base_url: str, api_key: str) -> None:
        if not base_url or not api_key:
            raise ValueError("Supabase URL and API key are required.")
        self.base_url = base_url.rstrip("/")
        self.session = requests.Session()
        
        # Cấu hình tự động thử lại (Retry) khi gặp lỗi kết nối hoặc server bận
        from urllib3.util.retry import Retry
        from requests.adapters import HTTPAdapter
        
        retries = Retry(
            total=3,                # Thử lại tối đa 3 lần
            backoff_factor=1,       # Đợi 1s, 2s, 4s giữa các lần thử
            status_forcelist=[500, 502, 503, 504], # Thử lại với các mã lỗi server
            raise_on_status=False
        )
        adapter = HTTPAdapter(max_retries=retries)
        self.session.mount("https://", adapter)
        self.session.mount("http://", adapter)

        self.session.headers.update(
            {
                "apikey": api_key,
                "Authorization": f"Bearer {api_key}",
                "Content-Type": "application/json",
            }
        )

    def _url(self, path: str) -> str:
        return f"{self.base_url}/rest/v1/{path}"

    def _get(self, path: str) -> list[dict[str, Any]]:
        res = self.session.get(self._url(path), timeout=20)
        res.raise_for_status()
        return res.json()

    def _patch(self, path: str, payload: dict[str, Any]) -> bool:
        headers = {"Prefer": "return=minimal"}
        res = self.session.patch(self._url(path), json=payload, headers=headers, timeout=20)
        return res.ok

    def _post(self, path: str, payload: dict[str, Any]) -> bool:
        headers = {"Prefer": "return=minimal"}
        res = self.session.post(self._url(path), json=payload, headers=headers, timeout=20)
        if not res.ok:
            print(f"Post failed to {path}: {res.status_code} - {res.text}")
        return res.ok

    def _upsert(self, path: str, payload: dict[str, Any]) -> bool:
        headers = {"Prefer": "resolution=merge-duplicates,return=minimal"}
        res = self.session.post(self._url(path), json=payload, headers=headers, timeout=20)
        if not res.ok:
            print(f"Upsert failed to {path}: {res.status_code} - {res.text}")
        return res.ok

    def _post_bulk(self, path: str, payloads: list[dict[str, Any]]) -> bool:
        headers = {"Prefer": "return=minimal"}
        res = self.session.post(self._url(path), json=payloads, headers=headers, timeout=20)
        if not res.ok:
            print(f"Bulk post failed to {path}: {res.status_code} - {res.text}")
        return res.ok

    def _delete(self, path: str) -> bool:
        res = self.session.delete(self._url(path), timeout=20)
        return res.ok

    @staticmethod
    def _map_dataclass(dto_type: type, payload: dict[str, Any]) -> Any:
        allowed = {f.name for f in fields(dto_type)}
        filtered = {k: v for k, v in payload.items() if k in allowed}
        return dto_type(**filtered)

    @staticmethod
    def _normalize_days_of_week(value: Any) -> str:
        if value is None:
            return "1,2,3,4,5,6,7"
        if isinstance(value, str):
            return value
        if isinstance(value, list):
            vals: list[str] = []
            for item in value:
                try:
                    vals.append(str(int(item)))
                except Exception:
                    continue
            return ",".join(vals) if vals else "1,2,3,4,5,6,7"
        return "1,2,3,4,5,6,7"

    def login_admin_by_phone(self, phone: str, room_code: str) -> UserDto | None:
        path = f"users?select=*&phone=eq.{quote(phone)}&role=eq.admin"
        if room_code:
            path += f"&room_code=eq.{quote(room_code)}"
        rows = self._get(path)
        if not rows:
            return None
        return self._map_dataclass(UserDto, rows[0])

    def get_users(self, room_code: str) -> list[UserDto]:
        rows = self._get(f"users?select=*&room_code=eq.{quote(room_code)}")
        return [self._map_dataclass(UserDto, x) for x in rows]

    def get_groups(self, room_code: str) -> list[GroupDto]:
        rows = self._get(f"groups?select=*&room_code=eq.{quote(room_code)}")
        return [self._map_dataclass(GroupDto, x) for x in rows]

    def get_group_by_id(self, group_id: str) -> GroupDto | None:
        rows = self._get(f"groups?select=*&id=eq.{quote(group_id)}&limit=1")
        return self._map_dataclass(GroupDto, rows[0]) if rows else None

    def get_stats(self, room_code: str) -> list[StatDto]:
        rows = self._get(f"stats?select=*&room_code=eq.{quote(room_code)}&order=start_ts.desc")
        out: list[StatDto] = []
        for x in rows:
            out.append(
                StatDto(
                    id=x.get("id", ""),
                    from_phone=x.get("from", ""),
                    to_phone=x.get("to", ""),
                    start_ts=x.get("start_ts", 0),
                    end_ts=x.get("end_ts", 0),
                    room_code=x.get("room_code", ""),
                )
            )
        return out

    def get_stats_range(self, room_code: str, start_ts: int, end_ts: int) -> list[StatDto]:
        rows = self._get(
            f"stats?select=*&room_code=eq.{quote(room_code)}"
            f"&start_ts=gte.{start_ts}&start_ts=lte.{end_ts}&order=start_ts.desc"
        )
        out: list[StatDto] = []
        for x in rows:
            out.append(
                StatDto(
                    id=x.get("id", ""),
                    from_phone=x.get("from", ""),
                    to_phone=x.get("to", ""),
                    start_ts=x.get("start_ts", 0),
                    end_ts=x.get("end_ts", 0),
                    room_code=x.get("room_code", ""),
                )
            )
        return out

    def get_schedules(self, room_code: str) -> list[ScheduleDto]:
        try:
            rows = self._get(f"auto_call_schedule?select=*&room_code=eq.{quote(room_code)}")
        except Exception:
            rows = self._get(f"auto_call_schedules?select=*&room_code=eq.{quote(room_code)}")
        out: list[ScheduleDto] = []
        for x in rows:
            normalized = dict(x)
            normalized["days_of_week"] = self._normalize_days_of_week(x.get("days_of_week"))
            out.append(self._map_dataclass(ScheduleDto, normalized))
        return out

    def get_global_config(self, room_code: str) -> GlobalConfigDto | None:
        rows = self._get(f"global_config?select=*&room_code=eq.{quote(room_code)}")
        return self._map_dataclass(GlobalConfigDto, rows[0]) if rows else None

    def get_auto_pairing(self, room_code: str) -> AutoPairingDto | None:
        rows = self._get(f"auto_pairing?select=*&id=eq.{quote(room_code)}")
        if rows:
            return self._map_dataclass(AutoPairingDto, rows[0])
        rows = self._get("auto_pairing?select=*&id=eq.global")
        return self._map_dataclass(AutoPairingDto, rows[0]) if rows else None

    def get_test_mode_enabled(self, room_code: str) -> bool:
        rows = self._get(f"auto_pairing?select=test_mode&id=eq.{quote(room_code)}")
        if rows:
            return bool(rows[0].get("test_mode", False))
        rows = self._get("auto_pairing?select=test_mode&id=eq.global")
        return bool(rows[0].get("test_mode", False)) if rows else False

    def set_test_mode_enabled(self, room_code: str, enabled: bool) -> bool:
        target_id = room_code if room_code else "global"
        ok = self._patch(f"auto_pairing?id=eq.{quote(target_id)}", {"test_mode": enabled})
        if ok:
            return True
        return self._patch("auto_pairing?id=eq.global", {"test_mode": enabled})

    def add_user_to_group(self, phone: str, group_id: str) -> bool:
        group = self.get_group_by_id(group_id)
        if not group:
            return False
        members = list(getattr(group, "members", []) or [])
        if phone not in members:
            if len(members) >= 10:
                return False
            members.append(phone)
        ok1 = self._patch(f"users?phone=eq.{quote(phone)}", {"group_id": group_id})
        ok2 = self._patch(f"groups?id=eq.{quote(group_id)}", {"members": members})
        return ok1 and ok2

    def remove_user_from_group(self, phone: str, group_id: str) -> bool:
        group = self.get_group_by_id(group_id)
        members = list(getattr(group, "members", []) or []) if group else []
        members = [m for m in members if str(m) != phone]
        ok1 = self._patch(f"users?phone=eq.{quote(phone)}&group_id=eq.{quote(group_id)}", {"group_id": ""})
        ok2 = self._patch(f"groups?id=eq.{quote(group_id)}", {"members": members}) if group else True
        return ok1 and ok2

    def register_user(self, phone: str, role: str, room_code: str) -> bool:
        cfg = self.get_global_config(room_code)
        payload = {
            "phone": phone,
            "role": role,
            "room_code": room_code,
            "hangup_delay_sec": int(getattr(cfg, "default_hangup_delay_sec", 10) or 10),
            "recall_delay_sec": int(getattr(cfg, "default_recall_delay_sec", 7) or 7),
            "max_hangup_delay_sec": int(getattr(cfg, "default_max_hangup_delay_sec", 0) or 0),
            "max_recall_delay_sec": int(getattr(cfg, "default_max_recall_delay_sec", 0) or 0),
            "call_mode": "bidirectional",
            "always_pair_zero_balance": False,
            "group_id": "",
            "current_partner": "",
            "pair_role": "",
            "pair_timestamp": 0,
            "status": "idle",
            "recall_timestamp": 0,
        }
        return self._post("users", payload)

    def delete_user(self, phone: str) -> bool:
        return self._delete(f"users?phone=eq.{quote(phone)}")

    def send_signal(self, to_phone: str, room_code: str, sig_type: str, from_phone: str = "system", target: str = "") -> bool:
        payload = {
            "to": to_phone,
            "phone": to_phone,
            "phone_id": to_phone,
            "from": from_phone,
            "type": sig_type,
            "room_code": room_code,
            "timestamp": int(time.time() * 1000)
        }
        if target:
            payload["command_target"] = target
        return self._post("signals", payload)

    def batch_send_signals(self, phones: list[str], room_code: str, sig_type: str, from_phone: str = "system") -> bool:
        if not phones: 
            print("Warning: batch_send_signals called with empty phones list")
            return True
        print(f"DEBUG: Sending {sig_type} signal to {len(phones)} users: {phones}")
        payloads = []
        now = int(time.time() * 1000)
        for p in phones:
            payloads.append({
                "to": p,
                "phone": p,
                "phone_id": p,
                "from": from_phone,
                "type": sig_type,
                "room_code": room_code,
                "timestamp": now
            })
        return self._post_bulk("signals", payloads)

    def reset_users_pairing_status(self, room_code: str, phones: list[str] = None) -> bool:
        # Reset status_paring to false for users in scope
        payload = {"status_paring": False}
        success = True
        if phones and len(phones) > 0:
            # Batch into 20 phones per request to avoid URL too long
            chunk_size = 20
            for i in range(0, len(phones), chunk_size):
                chunk = phones[i:i + chunk_size]
                path = f"users?room_code=eq.{quote(room_code)}"
                path += f"&phone=in.({','.join([quote(p) for p in chunk])})"
                if not self._patch(path, payload):
                    success = False
        else:
            # Reset all users in the room
            path = f"users?room_code=eq.{quote(room_code)}&role=eq.user"
            success = self._patch(path, payload)
        return success

    def update_user_role(self, phone: str, role: str) -> bool:
        return self._patch(f"users?phone=eq.{quote(phone)}", {"role": role})

    def update_user_settings(
        self,
        phone: str,
        hangup_delay_sec: int,
        recall_delay_sec: int,
        max_hangup_delay_sec: int,
        max_recall_delay_sec: int,
        always_pair_zero_balance: bool,
    ) -> bool:
        payload = {
            "hangup_delay_sec": hangup_delay_sec,
            "recall_delay_sec": recall_delay_sec,
            "max_hangup_delay_sec": max_hangup_delay_sec,
            "max_recall_delay_sec": max_recall_delay_sec,
            "always_pair_zero_balance": always_pair_zero_balance,
        }
        return self._patch(f"users?phone=eq.{quote(phone)}", payload)

    def update_user_call_mode(self, phone: str, call_mode: str) -> bool:
        return self._patch(f"users?phone=eq.{quote(phone)}", {"call_mode": call_mode})

    def update_user_pairing(self, phone: str, partner: str, role: str, ts: int) -> bool:
        payload = {
            "current_partner": partner,
            "pair_role": role,
            "pair_timestamp": ts if partner else 0,
            "status_timestamp": int(time.time() * 1000)
        }
        if not partner:
            payload["status"] = "idle"
            payload["bidirectional_completed"] = False
        else:
            # Nếu bắt đầu ghép cặp mới, reset cờ bù gọi
            payload["bidirectional_completed"] = False

        return self._patch(f"users?phone=eq.{quote(phone)}", payload)

    def update_user_status(self, phone: str, status: str, recall_timestamp: int = 0) -> bool:
        payload = {
            "status": status,
            "status_timestamp": int(time.time() * 1000)
        }
        if recall_timestamp > 0:
            payload["recall_timestamp"] = recall_timestamp
        elif status == "idle":
            payload["recall_timestamp"] = 0
            
        return self._patch(f"users?phone=eq.{quote(phone)}", payload)

    def set_bidirectional_completed(self, phone: str, completed: bool) -> bool:
        """Đánh dấu hoàn thành vòng gọi 2 chiều."""
        return self._patch(f"users?phone=eq.{quote(phone)}", {"bidirectional_completed": completed})

    def set_user_disconnected(self, phone: str, disconnected: bool) -> bool:
        payload = {
            "disconnected": disconnected,
            "status_paring": False if disconnected else True,
            "status_timestamp": int(time.time() * 1000)
        }
        return self._patch(f"users?phone=eq.{quote(phone)}", payload)

    def create_group(self, name: str, room_code: str) -> bool:
        payload = {"id": str(uuid.uuid4()), "name": name, "room_code": room_code, "auto_pairing_enabled": False}
        return self._post("groups", payload)

    def delete_group(self, group_id: str) -> bool:
        return self._delete(f"groups?id=eq.{quote(group_id)}")

    def set_group_auto_pairing(self, group_id: str, enabled: bool) -> bool:
        return self._patch(f"groups?id=eq.{quote(group_id)}", {"auto_pairing_enabled": enabled})

    def set_master_auto_call(self, room_code: str, enabled: bool) -> bool:
        return self._patch(f"global_config?room_code=eq.{quote(room_code)}", {"master_auto_call_enabled": enabled})

    def set_all_groups_auto_pairing(self, room_code: str, enabled: bool) -> bool:
        # Bulk update all groups in this room
        return self._patch(f"groups?room_code=eq.{quote(room_code)}", {"auto_pairing_enabled": enabled})

    def claim_controller(self, room_code: str, device_id: str) -> bool:
        """Claim controller slot.
        
        Strategy:
        1. Read current controller from auto_pairing table.
        2. If another device holds it and it's fresh (<5 min), skip.
        3. Try to write our device_id. If columns don't exist, fall back.
        """
        now = int(time.time() * 1000)
        target_id = room_code if room_code else "global"

        # ── Read current state from auto_pairing ──
        auto_p = self.get_auto_pairing(room_code)
        if auto_p:
            cid = getattr(auto_p, "controller_id", "")
            cts = getattr(auto_p, "controller_ts", 0)
            if cid and cid != device_id:
                age_ms = now - (cts or 0)
                if age_ms < 300_000:  # 5 mins
                    print(f"[CONTROLLER] Held by '{cid}' ({age_ms/1000:.0f}s ago) – skipping")
                    return False

        # ── Try to claim ──
        ok = self._patch(
            f"auto_pairing?id=eq.{quote(target_id)}",
            {"controller_id": device_id, "controller_ts": now},
        )
        if ok:
            return True

        # Fallback if specific room ID doesn't exist yet in auto_pairing
        if target_id != "global":
            ok_global = self._patch(
                "auto_pairing?id=eq.global",
                {"controller_id": device_id, "controller_ts": now},
            )
            if ok_global:
                return True

        print(f"[CONTROLLER] ⚠ Claim failed for '{target_id}' – falling back to True")
        return True

    def set_global_auto_pairing(self, auto_pairing_id: str, enabled: bool) -> bool:
        return self._patch(f"auto_pairing?id=eq.{quote(auto_pairing_id)}", {"enabled": enabled})

    def update_global_defaults(self, room_code: str, h: int, r: int, mh: int, mr: int) -> bool:
        return self._patch(
            f"global_config?room_code=eq.{quote(room_code)}",
            {
                "default_hangup_delay_sec": h,
                "default_recall_delay_sec": r,
                "default_max_hangup_delay_sec": mh,
                "default_max_recall_delay_sec": mr,
            },
        )

    def upsert_schedule(self, schedule: ScheduleDto) -> bool:
        payload = asdict(schedule)
        if not payload.get("id"):
            payload["id"] = str(uuid.uuid4())
        payload["days_of_week"] = self._normalize_days_of_week(payload.get("days_of_week"))
        payload["last_updated"] = int(time.time() * 1000)
        ok = self._upsert("auto_call_schedules", payload)
        if ok:
            return True
        return self._upsert("auto_call_schedule", payload)

    def set_schedule_enabled(self, schedule_id: str, schedule_enabled: bool) -> bool:
        """User toggle: Bật/Tắt công tắc chủ của lịch."""
        payload = {"schedule_enabled": schedule_enabled, "last_updated": int(time.time() * 1000)}
        ok = self._patch(f"auto_call_schedules?id=eq.{quote(schedule_id)}", payload)
        if ok:
            return True
        return self._patch(f"auto_call_schedule?id=eq.{quote(schedule_id)}", payload)

    def set_schedule_runtime_state(self, schedule_id: str, enabled: bool) -> bool:
        """System update: Cập nhật trạng thái 'đang chạy' (enabled) dựa trên thời gian thực."""
        payload = {"enabled": enabled, "last_updated": int(time.time() * 1000)}
        ok = self._patch(f"auto_call_schedules?id=eq.{quote(schedule_id)}", payload)
        if ok:
            return True
        return self._patch(f"auto_call_schedule?id=eq.{quote(schedule_id)}", payload)

    def delete_schedule(self, schedule_id: str) -> bool:
        ok = self._delete(f"auto_call_schedules?id=eq.{quote(schedule_id)}")
        if ok:
            return True
        return self._delete(f"auto_call_schedule?id=eq.{quote(schedule_id)}")

    # --- Pairing History & Reservations ---

    def get_pairing_history(self, room_code: str, scope_type: str = "global", scope_id: str = "") -> list[str]:
        path = f"pairing_history?select=pair_key&room_code=eq.{quote(room_code)}&scope_type=eq.{quote(scope_type)}"
        if scope_id:
            path += f"&scope_id=eq.{quote(scope_id)}"
        else:
            path += "&scope_id=eq." # empty string as per default
        try:
            rows = self._get(path)
            return [x["pair_key"] for x in rows]
        except Exception:
            return []

    def add_to_pairing_history(self, room_code: str, scope_type: str, scope_id: str, pair_key: str) -> bool:
        payload = {
            "room_code": room_code,
            "scope_type": scope_type,
            "scope_id": scope_id or "",
            "pair_key": pair_key,
            "created_at": int(time.time() * 1000)
        }
        return self._post("pairing_history", payload)

    def reset_pairing_history(self, room_code: str, scope_type: str = "global", scope_id: str = "") -> bool:
        path = f"pairing_history?room_code=eq.{quote(room_code)}&scope_type=eq.{quote(scope_type)}"
        if scope_id:
            path += f"&scope_id=eq.{quote(scope_id)}"
        return self._delete(path)

    def try_reserve_users(self, phones: list[str], reservation_id: str) -> bool:
        now = int(time.time() * 1000)
        success = True
        for p in phones:
            ok = self._patch(f"users?phone=eq.{quote(p)}", {
                "reservation": reservation_id,
                "reservation_ts": now
            })
            if not ok: success = False
        return success

    def clear_auto_pairing_state(self, phone: str) -> bool:
        """Xóa trạng thái ghép cặp và đặt lại status về idle."""
        return self._patch(f"users?phone=eq.{quote(phone)}", {
            "current_partner": "",
            "pair_role": "",
            "pair_timestamp": 0,
            "reservation": "",
            "reservation_ts": 0,
            "bidirectional_completed": False,
            "status": "idle",
            "recall_timestamp": 0,
            "status_timestamp": int(time.time() * 1000),
        })

    def hangup_all_paired_users(self, room_code: str, group_id: str = None) -> int:
        """Gửi hangup_command và clear state cho toàn bộ user đang paired.
        
        Theo 13-LOGIC-TU-DONG-GOI-DAY-DU.md mục 15 (Tắt tự động gọi):
        - Gửi hangup_command signal
        - clearAutoPairingState: current_partner='', status='idle'
        
        Returns: số user đã được xử lý
        """
        try:
            all_users = self.get_users(room_code)
        except Exception as e:
            print(f"[HANGUP_ALL] Error fetching users: {e}")
            return 0

        # Lọc users đang có current_partner
        paired = [
            u for u in all_users
            if getattr(u, "current_partner", "")
            and (group_id is None or str(getattr(u, "group_id", "")) == group_id)
        ]

        count = 0
        for u in paired:
            phone = str(getattr(u, "phone", ""))
            if not phone:
                continue
            # 1. Gửi lệnh gác máy đến thiết bị
            self.send_signal(phone, room_code, "hangup_command", from_phone="admin")
            # 2. Xóa trạng thái ghép cặp trong DB
            self.clear_auto_pairing_state(phone)
            print(f"[HANGUP_ALL] ✓ Hangup + clear: {phone}")
            count += 1

        print(f"[HANGUP_ALL] Done — {count} user(s) cleared")
        return count

    def update_user_status_paring(self, phone: str, status_paring: bool) -> bool:
        """Cập nhật cờ status_paring (đã phản hồi ping hay chưa)."""
        return self._patch(f"users?phone=eq.{quote(phone)}", {"status_paring": status_paring})

    def batch_reset_status_paring(self, phones: list[str]) -> bool:
        """Reset hàng loạt status_paring về False để bắt đầu đợt ping mới."""
        if not phones: return True
        success = True
        chunk_size = 20
        for i in range(0, len(phones), chunk_size):
            chunk = phones[i:i + chunk_size]
            in_str = f"({','.join([quote(p) for p in chunk])})"
            if not self._patch(f"users?phone=in.{in_str}", {"status_paring": False}):
                success = False
        return success

    def send_status_check(self, phone: str, room_code: str) -> bool:
        """Gửi tín hiệu TYPE_STATUS_CHECK yêu cầu device kiểm tra số dư và online."""
        return self.send_signal(phone, room_code, "status_check")
