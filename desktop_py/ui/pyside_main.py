"""PySide6 demo entry for Admin shell (Material style)

Integrating 01-DANG-NHAP.md and admin tabs.
"""
from __future__ import annotations

import sys
import os
from typing import List

from PySide6.QtWidgets import (
    QApplication,
    QMainWindow,
    QStackedWidget,
    QWidget,
    QHBoxLayout,
    QListWidget,
    QVBoxLayout,
    QPushButton,
    QMessageBox,
    QLabel
)
from PySide6.QtCore import Qt, QTimer, QPropertyAnimation, QEasingCurve
from PySide6.QtGui import QFont

from .pyside_login import LoginWidget
from .pyside_users_tab import UsersWidget
from .pyside_groups_tab import GroupsWidget
from .pyside_schedules_tab import SchedulesWidget
from .pyside_stats_tab import StatsWidget
from .pyside_settings_tab import SettingsWidget
from ..pairing_service import PairingService
from ..scheduler_service import ScheduleRuntimeService
from PySide6.QtCore import QThread, Signal

class DataPreloaderThread(QThread):
    finished = Signal(dict)
    
    def __init__(self, api, room_code):
        super().__init__()
        self.api = api
        self.room_code = room_code
        
    def run(self):
        data = {}
        try:
            data['users'] = self.api.get_users(self.room_code)
            data['groups'] = self.api.get_groups(self.room_code)
            data['config'] = self.api.get_global_config(self.room_code)
            data['auto_p'] = self.api.get_auto_pairing(self.room_code)
        except Exception:
            pass
        self.finished.emit(data)

try:
    from qt_material import apply_stylesheet
except Exception:
    apply_stylesheet = None

class AdminApp(QMainWindow):
    def __init__(self) -> None:
        super().__init__()
        self.setWindowTitle("Call Admin Desktop")
        self.resize(1100, 700)
        
        self.root_stack = QStackedWidget(self)
        self.setCentralWidget(self.root_stack)
        
        # Background Services
        self.pairing_service = None
        self.schedule_service = None
        self.schedule_timer = QTimer(self)
        self.schedule_timer.timeout.connect(self._run_schedule_check)
        
        # Central Ping Check State
        self.is_ping_checking = False
        self.ping_seconds = 0
        self.ping_scope = ""
        self.ping_group_id = ""
        self.ping_timer = QTimer(self)
        self.ping_timer.timeout.connect(self._on_ping_tick)
        
        # Transition State
        self.fade_anim = None
        
        # Status Bar
        self.statusBar().showMessage("Sẵn sàng")
        
        # 1. Login View
        self.login_widget = LoginWidget(on_success=self.on_login_success)
        self.root_stack.addWidget(self.login_widget)
        
        # 2. Main Admin View
        self.main_admin_container = QWidget()
        self._setup_main_admin_ui()
        self.root_stack.addWidget(self.main_admin_container)
        
        # Start at login
        self.root_stack.setCurrentWidget(self.login_widget)

    def _setup_main_admin_ui(self):
        h = QHBoxLayout(self.main_admin_container)
        h.setContentsMargins(8, 8, 8, 8)

        # Left Column for Nav + Logout
        nav_col = QVBoxLayout()
        nav_col.setContentsMargins(0, 0, 0, 0)
        self.nav = QListWidget()
        self.nav.setObjectName("NavMenu")
        self.nav.setFixedWidth(220)
        self.nav.addItems(["Người dùng", "Nhóm", "Cài đặt", "Lịch", "Thống kê"])
        nav_col.addWidget(self.nav)
        
        self.logout_btn = QPushButton("Đăng xuất")
        self.logout_btn.setStyleSheet("background-color: #f44336; color: white;")
        self.logout_btn.clicked.connect(self._logout)
        nav_col.addWidget(self.logout_btn)
        
        h.addLayout(nav_col)

        # Content stack
        self.tab_stack = QStackedWidget()
        
        self.users = UsersWidget()
        self.tab_stack.addWidget(self.users)
        
        self.groups = GroupsWidget()
        self.tab_stack.addWidget(self.groups)
        
        self.settings = SettingsWidget()
        self.tab_stack.addWidget(self.settings)

        self.schedules = SchedulesWidget()
        self.tab_stack.addWidget(self.schedules)
        
        self.stats = StatsWidget()
        self.tab_stack.addWidget(self.stats)

        h.addWidget(self.tab_stack, 1)


        self.nav.currentRowChanged.connect(self._on_tab_changed)
        self.nav.setCurrentRow(0)

    def _on_tab_changed(self, index: int):
        self.tab_stack.setCurrentIndex(index)
        
        # Lazy Load Component if not loaded
        widget = self.tab_stack.widget(index)
        if hasattr(widget, "load_from_supabase") and not getattr(widget, "_is_loaded", False):
            if hasattr(self, "api") and self.api:
                self._show_tab_loading_overlay()
                try:
                    # Fetch Data & Render GUI
                    widget.load_from_supabase(self.api, self.room_code)
                    widget._is_loaded = True
                except Exception as e:
                    print(f"Error loading tab {index}: {e}")
                finally:
                    self._hide_tab_loading_overlay()

    def on_login_success(self, api, room_code, user):
        self.api = api
        self.room_code = room_code
        self.user = user
        self.setWindowTitle(f"Call Admin Desktop — Room: {room_code}")
        
        # Start Preloading Data in Background without blocking UI spinner
        self.preloader = DataPreloaderThread(self.api, self.room_code)
        self.preloader.finished.connect(self._on_preload_finished)
        self.preloader.start()

    def _on_preload_finished(self, data):
        # 1. Inject data directly into Users tab (Active Tab index 0)
        self.users.api = self.api
        self.users.room_code = self.room_code
        if data:
            self.users.update_sync_state(data.get('auto_p'), data.get('config'), data.get('groups'))
            if hasattr(self.users, "_refresh_data"):
                self.users._refresh_data(all_users=data.get('users'))
        self.users._is_loaded = True
        
        # 2. Assign API instances to other tabs so they can Lazy Load when clicked
        self.groups.api = self.api
        self.groups.room_code = self.room_code
        self.settings.api = self.api
        self.settings.room_code = self.room_code
        self.stats.api = self.api
        self.stats.room_code = self.room_code
        self.schedules.api = self.api
        self.schedules.room_code = self.room_code
        
        # 3. Resume loading animation status and switch screen
        if hasattr(self, "login_widget"):
            self.login_widget._stop_loading()
        self.root_stack.setCurrentWidget(self.main_admin_container)
        
        # 4. Start Background Services
        self.pairing_service = PairingService(self.api, self.room_code)
        self.pairing_service.log_message.connect(lambda msg: self.statusBar().showMessage(msg, 3000))
        self.pairing_service.state_updated.connect(self._on_state_updated)
        self.pairing_service.cycle_completed.connect(self._on_cycle_completed)
        self.pairing_service.start(5000) # Every 5s
        
        self.schedule_service = ScheduleRuntimeService(self.api, self.room_code)
        self.schedule_timer.start(30000) # Every 30s

    def resizeEvent(self, event):
        """Handle resize to ensure overlay covers the tab area properly."""
        super().resizeEvent(event)
        if hasattr(self, "tab_loading_overlay") and self.tab_loading_overlay.isVisible():
            self.tab_loading_overlay.resize(self.tab_stack.size())

    def _show_tab_loading_overlay(self):
        if not hasattr(self, "tab_loading_overlay"):
            self.tab_loading_overlay = QWidget(self.tab_stack)
            self.tab_loading_overlay.setStyleSheet("background-color: rgba(255, 255, 255, 0.9); border-radius: 8px;")
            lay = QVBoxLayout(self.tab_loading_overlay)
            lbl = QLabel("Đang lấy dữ liệu từ máy chủ...")
            lbl.setStyleSheet("font-size: 16px; font-weight: bold; color: #1976D2;")
            lbl.setAlignment(Qt.AlignCenter)
            lay.addWidget(lbl)
        
        self.tab_loading_overlay.resize(self.tab_stack.size())
        self.tab_loading_overlay.show()
        self.tab_loading_overlay.raise_()
        
        # Force Qt event loop to draw overlay before freezing it for DB request
        QApplication.processEvents()

    def _hide_tab_loading_overlay(self):
        if hasattr(self, "tab_loading_overlay"):
            self.tab_loading_overlay.hide()

    def _run_schedule_check(self):
        if self.schedule_service:
            res = self.schedule_service.check_and_apply(
                on_activate=self.trigger_ping_check,
                on_deactivate=self._on_schedule_deactivate
            )
            self.statusBar().showMessage(f"Lịch trình: {res}", 3000)

    def _on_state_updated(self, config, auto_p, groups, all_users, health_checks=None):
        """Sync UI state for all tabs based on DB state (called periodically by PairingService in BG)."""
        # Sync toggle states
        self.users.update_sync_state(auto_p, config, groups)
        self.groups.update_sync_state(config, groups)
        
        # Refresh tabs without blocking UI thread
        if hasattr(self.users, "_refresh_data"):
            self.users._refresh_data(all_users=all_users, health_checks=health_checks)
        if hasattr(self.groups, "_refresh_data"):
            self.groups._refresh_data(all_users=all_users, health_checks=health_checks)

    def trigger_ping_check(self, scope, group_id=""):
        """Central ping check trigger from UI or Scheduler.
        Supported scopes: 'global', 'system', 'all_groups', 'specific_group', 'group'
        """
        if self.is_ping_checking: return
        
        try:
            # Normalize scope aliases
            if scope == "system":
                scope = "global"
            elif scope == "specific_group":
                scope = "group"  # internal alias used by ping/pairing
            
            # 1. Scope Validation - filter users
            users = self.api.get_users(self.room_code)
            if scope == "group":
                users = [u for u in users if str(getattr(u, "group_id", "")) == group_id]
            # For 'global' and 'all_groups': use all users (no filter)
            users = [u for u in users if getattr(u, "role", "") == "user"]
            
            if not users:
                self.statusBar().showMessage(f"PingCheck Skipped: No users in scope [{scope}]", 5000)
                return

            phones = [str(getattr(u, "phone", "")) for u in users]
            self.api.reset_users_pairing_status(self.room_code, phones)
            self.api.batch_send_signals(phones, self.room_code, "status_check")
            self.api.batch_send_signals(phones, self.room_code, "balance_check")

            # 2. State
            self.is_ping_checking = True
            self.ping_seconds = 26 # 26.5 rounded
            self.ping_scope = scope
            self.ping_group_id = group_id
            self.ping_timer.start(1000)
            
            # Notify Only Relevant Widget
            if scope == "global":
                self.users.show_ping_check_ui(True, self.ping_seconds)
                self.groups.show_ping_check_ui(False)
            else:
                self.groups.show_ping_check_ui(True, self.ping_seconds, scope, group_id)
                self.users.show_ping_check_ui(False)
            
        except Exception as e:
            self.statusBar().showMessage(f"Ping error: {e}")

    def _on_ping_tick(self):
        self.ping_seconds -= 1
        if self.ping_seconds <= 0:
            self.ping_timer.stop()
            self._finish_ping_check()
        else:
            if self.ping_scope == "global":
                self.users.update_ping_seconds(self.ping_seconds)
            else:
                self.groups.update_ping_seconds(self.ping_seconds)

    def _finish_ping_check(self):
        self.is_ping_checking = False
        self.users.show_ping_check_ui(False)
        self.groups.show_ping_check_ui(False)
        
        try:
            users = self.api.get_users(self.room_code)
            if self.ping_scope == "group":
                users = [u for u in users if str(getattr(u, "group_id", "")) == self.ping_group_id]
            users = [u for u in users if getattr(u, "role", "") == "user"]
            
            # Bước 1: Khôi phục user đã phản hồi ping (disconnected -> False)
            # Nếu user trước đó bị đánh dấu disconnected nhưng giờ đã online lại
            for u in users:
                if getattr(u, "status_paring", False):
                    if getattr(u, "disconnected", False):
                        self.api.set_user_disconnected(str(getattr(u, "phone", "")), False)
                else:
                    # Máy KHÔNG phản hồi ping -> Đánh dấu offline ngay
                    if not getattr(u, "disconnected", False):
                        self.api.set_user_disconnected(str(getattr(u, "phone", "")), True)
            
            # Bước 2: Kiểm tra user đủ điều kiện
            ready_users = []
            for u in users:
                is_online = bool(getattr(u, "status_paring", False))
                balance = int(getattr(u, "account_balance", 0) or 0)
                always_zero = bool(getattr(u, "always_pair_zero_balance", False))
                if is_online and (balance > 0 or always_zero):
                    ready_users.append(u)

            if len(ready_users) >= 2:
                # ── CHẾU ĐỘ ĐỘC QUYYỀN (EXCLUSIVE MODE) ──
                # Tắt tất cả các chế độ khác trước khi bật chế độ đích để tránh xung đột "bật all mọi mode"
                ap_obj = self.api.get_auto_pairing(self.room_code)
                tid = ap_obj.id if ap_obj else self.room_code
                
                # Định tuyến mục tiêu theo scope để tránh tắt các nhóm khác nhau
                if self.ping_scope == "global":
                    self.api.set_master_auto_call(self.room_code, False)
                    self.api.set_all_groups_auto_pairing(self.room_code, False)
                    self.api.set_global_auto_pairing(tid, True)
                elif self.ping_scope in ("all_groups", "master"):
                    self.api.set_global_auto_pairing(tid, False)
                    self.api.set_master_auto_call(self.room_code, False) # Initial state
                    self.api.set_all_groups_auto_pairing(self.room_code, False)
                    
                    group_counts = {}
                    for u in ready_users:
                        gid = str(getattr(u, "group_id", ""))
                        if gid and gid != "None":
                            group_counts[gid] = group_counts.get(gid, 0) + 1
                    
                    enabled_count = 0
                    for gid, count in group_counts.items():
                        if count >= 2:
                            self.api.set_group_auto_pairing(gid, True)
                            enabled_count += 1
                    
                    if enabled_count > 0:
                        self.api.set_master_auto_call(self.room_code, True)
                        self.statusBar().showMessage(
                            f"✅ Đã bật tự động gọi cho {enabled_count} nhóm đủ điều kiện.", 6000
                        )
                    else:
                        self.statusBar().showMessage(
                            "⚠️ Không có nhóm nào đủ 2 thành viên sẵn sàng để ghép cặp.", 7000
                        )
                elif self.ping_scope == "group":
                    # Single group case: ready_users already filtered to this group
                    if len(ready_users) >= 2:
                        self.api.set_global_auto_pairing(tid, False)
                        self.api.set_group_auto_pairing(self.ping_group_id, True)
                        # Nếu hệ thống chỉ có đúng 1 nhóm, bật nhóm đó cũng đồng nghĩa bật master
                        all_groups = self.api.get_groups(self.room_code)
                        if len(all_groups) == 1:
                            self.api.set_master_auto_call(self.room_code, True)
                        self.statusBar().showMessage(f"✅ Đã bật tự động gọi cho nhóm.", 6000)
                    else:
                        self.statusBar().showMessage(f"⚠️ Nhóm này không đủ 2 thành viên sẵn sàng.", 6000)
                
                self.statusBar().showMessage(
                    f"✅ Kích hoạt thành công: [{self.ping_scope}] ({len(ready_users)} sẵn sàng)", 6000
                )
                
                # Trigger immediate UI sync to reflect new flags in DB
                if hasattr(self, "pairing_service") and self.pairing_service:
                    QTimer.singleShot(500, self.pairing_service._run_pairing_cycle)
            else:
                self.statusBar().showMessage(
                    f"⚠️ Không đủ user sẵn sàng (chỉ có {len(ready_users)}, cần ≥2)", 6000
                )
        except Exception as e:
            self.statusBar().showMessage(f"Finish Error: {e}")

    def _on_cycle_completed(self, scope_type: str, scope_id: str):
        """Called when PairingService reports all valid pairs in a scope have been exhausted."""
        print(f"[UI] Nhận tín hiệu hoàn thành chu kỳ: {scope_type} - {scope_id}")
        self.statusBar().showMessage(f"Hoàn thành vòng ghép cặp. Đang mô phỏng gác máy và bật lại...", 5000)
        
        # 1. Thực hiện gác máy và tắt tạm thời (như user ấn nút)
        self.disable_auto_pairing_with_hangup(scope_type, scope_id)
        
        # 2. Chờ 2s rồi mới kích hoạt Ping Check để bật lại (giúp DB kịp cập nhật status máy rảnh)
        QTimer.singleShot(2000, lambda: self.trigger_ping_check(scope_type, scope_id))

    def _on_schedule_deactivate(self, scope, group_id):
        """Tắt các chế độ tự động gọi khi hết lịch — gác máy các user đang pair."""
        try:
            # Tắt sạch mọi mode để đảm bảo an toàn khi kết thúc lịch
            ap_obj = self.api.get_auto_pairing(self.room_code)
            tid = ap_obj.id if ap_obj else self.room_code
            
            if scope in ("system", "global"):
                # Dừng toàn hệ thống
                self.api.set_global_auto_pairing(tid, False)
                self.api.set_master_auto_call(self.room_code, False)
                self.api.set_all_groups_auto_pairing(self.room_code, False)
                hung = self.api.hangup_all_paired_users(self.room_code)
            elif scope == "all_groups":
                self.api.set_master_auto_call(self.room_code, False)
                self.api.set_all_groups_auto_pairing(self.room_code, False)
                hung = self.api.hangup_all_paired_users(self.room_code)
            elif scope in ("specific_group", "group"):
                if group_id:
                    self.api.set_group_auto_pairing(group_id, False)
                    hung = self.api.hangup_all_paired_users(self.room_code, group_id=group_id)
                    all_groups = self.api.get_groups(self.room_code)
                    if len(all_groups) == 1:
                        self.api.set_master_auto_call(self.room_code, False)
                else:
                    hung = 0
            else:
                hung = 0
            
            self.statusBar().showMessage(
                f"⏹ Đã dừng tự động gọi [{scope}] | Gác máy {hung} user", 6000
            )
        except Exception as e:
            self.statusBar().showMessage(f"Deactivate error: {e}")

    def disable_auto_pairing_with_hangup(self, scope: str = "global", group_id: str = "") -> None:
        """Thử được gọi từ bất kỳ widget nào khi người dùng NHẤN TẪT auto-call.
        - Tắt flag trong DB
        - Gửi hangup_command và clear state tất cả user đang paired
        """
        if not self.api:
            return
        try:
            if scope == "global":
                ap = self.api.get_auto_pairing(self.room_code)
                target_id = ap.id if ap else self.room_code
                self.api.set_global_auto_pairing(target_id, False)
                hung = self.api.hangup_all_paired_users(self.room_code)
            elif scope in ("all_groups", "master"):
                self.api.set_master_auto_call(self.room_code, False)
                self.api.set_all_groups_auto_pairing(self.room_code, False)
                hung = self.api.hangup_all_paired_users(self.room_code)
            elif scope in ("group", "specific_group") and group_id:
                self.api.set_group_auto_pairing(group_id, False)
                hung = self.api.hangup_all_paired_users(self.room_code, group_id=group_id)
                # Nếu hệ thống chỉ có đúng 1 nhóm, tắt nhóm đó cũng đồng nghĩa tắt master
                all_groups = self.api.get_groups(self.room_code)
                if len(all_groups) == 1:
                    self.api.set_master_auto_call(self.room_code, False)
            else:
                hung = 0
            self.statusBar().showMessage(
                f"✅ Đã tắt tự động gọi | Gác máy {hung} user thành công", 6000
            )
        except Exception as e:
            self.statusBar().showMessage(f"Lỗi khi tắt auto-call: {e}")


    def _logout(self):
        if self.pairing_service:
            self.pairing_service.stop()
        self.schedule_timer.stop()
        self.api = None
        self.room_code = ""
        self.user = None
        self.setWindowTitle("Call Admin Desktop")
        self.root_stack.setCurrentWidget(self.login_widget)

    def closeEvent(self, event):
        """Called when the main application window is safely closed."""
        if self.pairing_service:
            self.pairing_service.stop()
        if hasattr(self, 'schedule_timer') and self.schedule_timer.isActive():
            self.schedule_timer.stop()
        if hasattr(self, 'ping_timer') and self.ping_timer.isActive():
            self.ping_timer.stop()
        super().closeEvent(event)

def main() -> None:
    app = QApplication(sys.argv)
    if apply_stylesheet:
        try:
            apply_stylesheet(app, theme="light_blue.xml")
        except Exception:
            pass
            
    # Premium Stylesheet
    font = QFont("Segoe UI Variable Display", 10)
    app.setFont(font)
    
    premium_css = """
    * {
        font-family: "Segoe UI Variable Text", "Segoe UI", sans-serif;
    }
    QMainWindow {
        background-color: #F8F9FA;
    }
    QPushButton {
        padding: 8px 16px;
        border-radius: 6px;
        min-height: 32px;
        font-weight: 600;
        background-color: #ECEFF1;
        color: #37474F;
        border: 1px solid #CFD8DC;
    }
    QPushButton:hover {
        background-color: #E3F2FD;
        border: 1px solid #90CAF9;
        color: #1976D2;
    }
    QPushButton:pressed {
        background-color: #BBDEFB;
    }
    #NavMenu {
        padding: 8px;
        background-color: #FFFFFF;
        border: 1px solid #E0E0E0;
        border-radius: 8px;
        outline: 0;
    }
    #NavMenu::item {
        padding: 10px;
        border-radius: 6px;
        margin-bottom: 4px;
        color: #263238;
        font-weight: 500;
    }
    #NavMenu::item:hover {
        background-color: #F5F5F5;
        color: #000000;
    }
    #NavMenu::item:selected, #NavMenu::item:selected:active, #NavMenu::item:selected:!active {
        background-color: #1976D2;
        color: #FFFFFF;
        font-weight: bold;
    }
    QTableWidget {
        background-color: #FFFFFF;
        border: 1px solid #EEEEEE;
        border-radius: 6px;
        gridline-color: #F5F5F5;
        selection-background-color: #E1F5FE;
        selection-color: #0277BD;
    }
    QHeaderView::section {
        background-color: #FAFAFA;
        padding: 8px;
        font-weight: bold;
        color: #455A64;
        border: none;
        border-bottom: 2px solid #EEEEEE;
    }
    #TitleLabel {
        font-size: 18px;
        font-weight: bold;
        color: #263238;
    }
    """
    app.setStyleSheet((app.styleSheet() or "") + "\n" + premium_css)
    
    win = AdminApp()
    win.show()
    sys.exit(app.exec())

if __name__ == "__main__":
    main()
