"""PySide6 Users widget for Admin demo.

Compliance with 02-QUAN-LY-NGUOI-DUNG.md:
- Filter combo (All, user, admin)
- Context-sensitive button (Global Auto Call vs Add Account)
- Countdown checking (optional UI detail)
- Table with status, countdown, warning, delete/edit actions
"""
from __future__ import annotations
from typing import List, Optional, Any

from PySide6.QtWidgets import (
    QComboBox,
    QLabel,
    QTableWidget,
    QTableWidgetItem,
    QVBoxLayout,
    QWidget,
    QHBoxLayout,
    QPushButton,
    QMessageBox,
    QStyle,
    QDialog,
    QLineEdit,
    QFormLayout,
    QCheckBox,
    QSpinBox,
    QFrame,
    QScrollArea,
    QHeaderView,
    QSplitter
)
from PySide6.QtGui import QColor, QBrush
from PySide6.QtCore import Qt, QTimer, QSize, QCoreApplication
import time
from .icon_utils import load_icon, create_icon_button
from .active_pair_card import create_pair_card
from ..models import UserDto

class AddUserDialog(QDialog):
    def __init__(self, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Thêm tài khoản")
        self.setFixedWidth(300)
        
        layout = QFormLayout(self)
        
        self.phone_input = QLineEdit()
        self.phone_input.setPlaceholderText("Số điện thoại")
        layout.addRow("SĐT:", self.phone_input)
        
        self.role_combo = QComboBox()
        self.role_combo.addItems(["user", "admin"])
        layout.addRow("Quyền:", self.role_combo)
        
        btn_layout = QHBoxLayout()
        cancel_btn = QPushButton("Hủy")
        cancel_btn.clicked.connect(self.reject)
        
        save_btn = QPushButton("Lưu")
        save_btn.setStyleSheet("background-color: #4CAF50; color: white; font-weight: bold;")
        save_btn.clicked.connect(self.accept)
        
        btn_layout.addWidget(cancel_btn)
        btn_layout.addWidget(save_btn)
        
        layout.addRow("", btn_layout)

    def get_values(self):
        return self.phone_input.text().strip(), self.role_combo.currentText()


class EditUserDialog(QDialog):
    def __init__(self, user_data: Any, parent=None):
        super().__init__(parent)
        self.setWindowTitle(f"Sửa cài đặt: {getattr(user_data, 'phone', 'User')}")
        self.setFixedWidth(400)
        
        layout = QFormLayout(self)
        
        self.hangup_input = QSpinBox()
        self.hangup_input.setRange(0, 3600)
        self.hangup_input.setValue(int(getattr(user_data, "hangup_delay_sec", 10) or 10))
        layout.addRow("Trễ gác máy:", self.hangup_input)
        
        self.recall_input = QSpinBox()
        self.recall_input.setRange(0, 3600)
        self.recall_input.setValue(int(getattr(user_data, "recall_delay_sec", 7) or 7))
        layout.addRow("Trễ gọi lại:", self.recall_input)

        self.max_hangup_input = QSpinBox()
        self.max_hangup_input.setRange(0, 3600)
        self.max_hangup_input.setValue(int(getattr(user_data, "max_hangup_delay_sec", 0) or 0))
        layout.addRow("Trễ gác máy tối đa (0=không):", self.max_hangup_input)

        self.max_recall_input = QSpinBox()
        self.max_recall_input.setRange(0, 3600)
        self.max_recall_input.setValue(int(getattr(user_data, "max_recall_delay_sec", 0) or 0))
        layout.addRow("Trễ gọi lại tối đa (0=không):", self.max_recall_input)
        
        self.zero_bal_check = QCheckBox("Luôn ghép cặp khi hết tiền")
        self.zero_bal_check.setChecked(bool(getattr(user_data, "always_pair_zero_balance", False)))
        layout.addRow("", self.zero_bal_check)
        
        btn_layout = QHBoxLayout()
        cancel_btn = QPushButton("Hủy")
        cancel_btn.clicked.connect(self.reject)
        
        save_btn = QPushButton("Lưu thay đổi")
        save_btn.setStyleSheet("background-color: #1976D2; color: white; font-weight: bold;")
        save_btn.clicked.connect(self.accept)
        
        btn_layout.addWidget(cancel_btn)
        btn_layout.addWidget(save_btn)
        layout.addRow("", btn_layout)

    def get_values(self):
        return {
            "hangup_delay_sec": self.hangup_input.value(),
            "recall_delay_sec": self.recall_input.value(),
            "max_hangup_delay_sec": self.max_hangup_input.value(),
            "max_recall_delay_sec": self.max_recall_input.value(),
            "always_pair_zero_balance": self.zero_bal_check.isChecked()
        }


class UsersWidget(QWidget):
    COLUMNS = [
        "phone",
        "role",
        "account_balance",
        "status",
        "warning",
    ]

    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.api = None
        self.room_code = ""

        # Layout
        main_layout = QVBoxLayout(self)
        main_layout.setContentsMargins(12, 12, 12, 12)

        header_layout = QHBoxLayout()
        header_layout.addWidget(QLabel("Bộ lọc:"))
        
        self.filter = QComboBox()
        self.filter.addItems(["user", "Tất cả", "admin"])
        self.filter.setCurrentIndex(0)
        self.filter.currentTextChanged.connect(self._on_filter_changed)
        header_layout.addWidget(self.filter)
        
        header_layout.addStretch()
        
        self.action_btn = QPushButton("Tải dữ liệu...")
        self.action_btn.clicked.connect(self._on_action_btn_clicked)
        header_layout.addWidget(self.action_btn)
        
        main_layout.addLayout(header_layout)

        # ── Ping Check Card (Initially Hidden) ──
        self.ping_card = QFrame()
        self.ping_card.setStyleSheet("background: #fff8e1; border: 1px solid #ffcc80; border-radius: 8px;")
        self.ping_card.setVisible(False)
        self.ping_card.setMinimumHeight(40)
        ping_layout = QHBoxLayout(self.ping_card)
        ping_layout.setContentsMargins(10, 5, 10, 5)

        self.countdown_label = QLabel("")
        self.countdown_label.setStyleSheet("color: #e65100; font-weight: bold; font-size: 13px;")
        ping_layout.addWidget(self.countdown_label)

        self.btn_cancel_ping = QPushButton("Hủy (Dừng logic)")
        self.btn_cancel_ping.setStyleSheet("background-color: #f44336; color: white; padding: 5px 10px;")
        self.btn_cancel_ping.clicked.connect(self._cancel_ping_check)
        ping_layout.addWidget(self.btn_cancel_ping)

        main_layout.addWidget(self.ping_card)
        # Splitter to force 50/50 balance
        self.splitter = QSplitter(Qt.Vertical)
        
        # 1. Active Pairs Section
        self.pairs_area = QWidget()
        pairs_area_layout = QVBoxLayout(self.pairs_area)
        pairs_area_layout.setContentsMargins(0, 0, 0, 0)

        self.pairs_lbl = QLabel("=== Cặp đang gọi ===")
        self.pairs_lbl.setStyleSheet("font-weight: bold; color: #1565C0; margin-top: 5px;")
        pairs_area_layout.addWidget(self.pairs_lbl)
        
        self.pairs_scroll = QScrollArea()
        self.pairs_scroll.setWidgetResizable(True)
        self.pairs_scroll.setFrameShape(QFrame.NoFrame)
        
        self.pairs_container = QWidget()
        self.pairs_layout = QVBoxLayout(self.pairs_container)
        self.pairs_layout.setContentsMargins(0, 0, 5, 0)
        self.pairs_layout.setSpacing(8)
        self.pairs_layout.addStretch() # Push cards to top
        
        self.pairs_scroll.setWidget(self.pairs_container)
        pairs_area_layout.addWidget(self.pairs_scroll)
        
        self.pairs_area.setVisible(False)
        self.splitter.addWidget(self.pairs_area)

        # Single Users Section (Grouped for Layout)
        self.single_area = QWidget()
        single_area_layout = QVBoxLayout(self.single_area)
        single_area_layout.setContentsMargins(0, 5, 0, 0)

        self.single_lbl = QLabel("=== Danh sách nhân viên ===")
        self.single_lbl.setStyleSheet("font-weight: bold; color: #333;")
        single_area_layout.addWidget(self.single_lbl)

        # Table
        self.table = QTableWidget(0, 6) # Columns + 1 for actions
        self.table.setHorizontalHeaderLabels([
            "SĐT",
            "Vai trò",
            "Số dư",
            "Trạng thái",
            "Cảnh báo",
            "Thao tác"
        ])
        self.table.setSelectionBehavior(self.table.SelectionBehavior.SelectRows)
        self.table.horizontalHeader().setHighlightSections(False)
        self.table.verticalHeader().setVisible(False)
        self.table.setShowGrid(False)
        self.table.setStyleSheet("QTableWidget { gridline-color: transparent; border: none; background: white; }")
        
        # Header appearance and resizing
        h_header = self.table.horizontalHeader()
        h_header.setStretchLastSection(True)
        h_header.setSectionResizeMode(0, QHeaderView.Stretch)       # Phone
        h_header.setSectionResizeMode(1, QHeaderView.ResizeToContents) # Role
        h_header.setSectionResizeMode(2, QHeaderView.Stretch)       # Balance
        h_header.setSectionResizeMode(3, QHeaderView.Stretch)       # Status
        h_header.setSectionResizeMode(4, QHeaderView.Stretch)       # Warning
        h_header.setSectionResizeMode(5, QHeaderView.ResizeToContents) # Actions
        
        single_area_layout.addWidget(self.table)
        self.splitter.addWidget(self.single_area)
        
        # Default sizes for 50/50
        self.splitter.setSizes([400, 400])
        
        main_layout.addWidget(self.splitter)
        

        # Real-time state
        self.global_auto_pairing = False
        self.any_auto_pairing = False

        # Color tokens for table text — full status palette
        self.COLOR_STATUS = {
            "calling": QColor("#1565C0"),      # Blue đậm - đang gọi
            "receiving": QColor("#6A1B9A"),    # Tím - đang nhận cuộc gọi
            "waiting_recall": QColor("#E65100"), # Cam - đang chờ gọi lại
            "idle": QColor("#2E7D32"),         # Green - rảnh
            "disconnected": QColor("#9E9E9E"),
            "unknown": QColor("#6B6B76"),
        }
        self.COLOR_BALANCE_POS = QColor("#2E7D32")
        self.COLOR_BALANCE_ZERO = QColor("#1565C0")
        self.COLOR_BALANCE_NEG = QColor("#D32F2F")
        self.COLOR_WARNING = QColor("#D84315")

        # Dynamic refresh for countdown
        self._cached_users = []
        self.ui_timer = QTimer(self)
        self.ui_timer.timeout.connect(self._update_status_ui)
        self.ui_timer.start(1000) # Every 1s
        
        # Disabled local sync_timer to prevent blocking UI thread. 
        # State updates are now pushed from PairingService's background thread
        # self.sync_timer = QTimer(self)
        # self.sync_timer.timeout.connect(self._refresh_auto_pairing_state)
        # self.sync_timer.start(5000) 
        
        self._is_ping_checking = False
        # No local ping timer - ping logic is centralized in AdminApp

    def resizeEvent(self, event):
        super().resizeEvent(event)
        self._adjust_column_widths()

    def _adjust_column_widths(self):
        total_w = self.table.width() - 20 # Account for scrollbar/margins
        if total_w <= 0: return
        
        # Cố định cột Thao tác (cột 5) = 100px
        col5_w = 100
        rem_w = total_w - col5_w
        if rem_w > 0:
            unit = rem_w // 5
            for i in range(5):
                self.table.setColumnWidth(i, unit)
        self.table.setColumnWidth(5, col5_w)

    def load_from_supabase(self, api, room_code: str) -> None:
        self.api = api
        self.room_code = room_code
        self._refresh_auto_pairing_state()
        self._refresh_data()

    def _refresh_auto_pairing_state(self):
        if not self.api or self._is_ping_checking: return
        try:
            ap = self.api.get_auto_pairing(self.room_code)
            config = self.api.get_global_config(self.room_code)
            groups = self.api.get_groups(self.room_code)
            self.update_sync_state(ap, config, groups)
        except Exception:
            pass
        self._update_action_btn_ui()

    def _update_action_btn_ui(self):
        f = self.filter.currentText()
        if f == "admin":
            self.action_btn.setText("Thêm tài khoản")
            self.action_btn.setStyleSheet("background-color: #4CAF50; color: white;")
        else:
            if self.global_auto_pairing:
                self.action_btn.setText("Tắt tự động gọi")
                self.action_btn.setStyleSheet("background-color: #f44336; color: white;")
            else:
                self.action_btn.setText("Bật tự động gọi")
                self.action_btn.setStyleSheet("background-color: #1976D2; color: white;")

    def _on_filter_changed(self, text: str):
        self._update_action_btn_ui()
        self._is_filtering = True
        
        # Gọi Filter nhưng đã có flag _is_filtering = True nên nó sẽ xài Cache thay vì Tải lại từ API
        if hasattr(self, "_cached_users_raw") and self._cached_users_raw:
             self._refresh_data(all_users=self._cached_users_raw)
        else:
             self._refresh_data()

    def _set_loading(self, btn, is_loading, text, style_override=""):
        btn.setEnabled(not is_loading)
        if is_loading:
            btn.setText(" Đang xử lý...")
            # If it's a small button with only icon, it might look weird, 
            # but for action_btn it's fine.
        else:
            btn.setText(text)
            if style_override:
                btn.setStyleSheet(style_override)
        QCoreApplication.processEvents()

    def _on_action_btn_clicked(self):
        f = self.filter.currentText()
        if f == "admin":
            # Add admin user
            dlg = AddUserDialog(self)
            if dlg.exec() == QDialog.Accepted:
                phone, role = dlg.get_values()
                if phone:
                    self._add_user(phone, role)
        else:
            # Toggle global
            if not self.api: return
            
            orig_text = self.action_btn.text()
            orig_style = self.action_btn.styleSheet()
            self._set_loading(self.action_btn, True, orig_text, orig_style)
            
            try:
                if not self.global_auto_pairing:
                    # Request Ping Check from main window
                    win = self.window()
                    if hasattr(win, "trigger_ping_check"):
                        win.trigger_ping_check("global")
                else:
                    # Tắt auto-call + gửi hangup tất cả user đang gọi
                    win = self.window()
                    if hasattr(win, "disable_auto_pairing_with_hangup"):
                        win.disable_auto_pairing_with_hangup("global")
                    else:
                        try:
                            ap = self.api.get_auto_pairing(self.room_code)
                            target_id = ap.id if ap else self.room_code
                            self.api.set_global_auto_pairing(target_id, False)
                        except Exception as e:
                            print(f"Disable global error: {e}")
            except Exception as e:
                print(f"Toggle error: {e}")
            finally:
                self._set_loading(self.action_btn, False, orig_text, orig_style)

    def update_sync_state(self, auto_p, config=None, groups=None):
        """Called by AdminApp to sync external UI changes."""
        enabled = auto_p.enabled if auto_p else False
        self.global_auto_pairing = enabled
        
        any_ap = enabled
        if config and getattr(config, "master_auto_call_enabled", False):
            any_ap = True
        if groups and any(getattr(g, "auto_pairing_enabled", False) for g in groups):
            any_ap = True
            
        self.any_auto_pairing = any_ap
        self._update_action_btn_ui()

    def show_ping_check_ui(self, visible: bool, seconds: int = 0):
        self._is_ping_checking = visible
        self.ping_card.setVisible(visible)
        if visible:
            self.update_ping_seconds(seconds)

    def update_ping_seconds(self, seconds: int):
        self.countdown_label.setText(f"Đang kiểm tra kết nối User và Số dư... còn {seconds} giây")

    def _cancel_ping_check(self):
        """Delegate cancel to AdminApp. Tắt và dừng gọi."""
        win = self.window()
        if hasattr(win, "ping_timer") and win.ping_timer.isActive():
            win.ping_timer.stop()
            win.is_ping_checking = False
        self._is_ping_checking = False
        self.ping_card.setVisible(False)

    # Removed local _finish_ping_check as it's now in AdminApp

    def _add_user(self, phone: str, role: str):
        if not self.api: return
        QCoreApplication.processEvents()
        try:
            self.api.register_user(phone, role, self.room_code)
            self._refresh_data()
        except Exception as e:
            QMessageBox.warning(self, "Lỗi", str(e))

    def _delete_user(self, phone: str):
        if not self.api: return
        reply = QMessageBox.question(self, "Xóa User", f"Bạn có muốn xóa {phone}?", QMessageBox.Yes | QMessageBox.No)
        if reply == QMessageBox.Yes:
            QCoreApplication.processEvents()
            try:
                self.api.delete_user(phone)
                self._refresh_data()
            except Exception as e:
                QMessageBox.warning(self, "Lỗi xóa user", str(e))

    def _format_balance(self, val: Any) -> str:
        try:
            v_int = int(float(val or 0))
            return f"{v_int:,} đồng".replace(',', '.')
        except:
            return f"{val} đồng"

    def _get_value(self, obj: Any, key: str) -> str:
        if obj is None: return ""
        if isinstance(obj, dict): return str(obj.get(key, ""))
        return str(getattr(obj, key, ""))

    def _set_table_loading(self, widget, is_loading: bool):
        """Standardize the look and feel during data fetch."""
        widget.setEnabled(not is_loading)
        if is_loading:
            from PySide6.QtGui import QCursor
            widget.setCursor(Qt.WaitCursor)
        else:
            widget.setCursor(Qt.ArrowCursor)

    def _refresh_data(self, all_users=None, health_checks=None) -> None:
        if not self.api: return
        self._set_table_loading(self.table, True)
        self._set_table_loading(self.pairs_scroll, True)
        self._current_health_checks = health_checks # Store for timer
        try:
            if all_users is None:
                if getattr(self, "_is_filtering", False) and hasattr(self, "_cached_users_raw") and self._cached_users_raw is not None:
                    # Chống Lag: Dùng cục Cache chứ không bốc lại request trên main Thread nếu chỉ đang Filter Data
                    all_users = self._cached_users_raw
                else:    
                    all_users = self.api.get_users(self.room_code)
            
            # Cập nhật cache local để dùng cho Filtering
            self._cached_users_raw = all_users
            self._is_filtering = False
            
            # Reset table
            self.table.setRowCount(0)
            f = self.filter.currentText()
            if f == "user":
                all_users = [u for u in all_users if getattr(u, 'role', '') == 'user']
            elif f == "admin":
                all_users = [u for u in all_users if getattr(u, 'role', '') == 'admin']

            # Separate Paired vs Single
            paired_phones = set()
            pairs = []
            
            # Identify pairs
            user_map = {getattr(u, "phone", ""): u for u in all_users}
            for u in all_users:
                phone = getattr(u, "phone", "")
                partner = getattr(u, "current_partner", "")
                if phone in paired_phones: continue
                
                if partner and partner in user_map:
                    p_obj = user_map[partner]
                    if getattr(p_obj, "current_partner", "") == phone:
                        # It's a pair
                        paired_phones.add(phone)
                        paired_phones.add(partner)
                        
                        # Xác định initiator: ưu tiên pair_role, fallback vào status
                        if getattr(u, "pair_role", "") == "initiator" or getattr(u, "status", "") == "calling":
                            pairs.append((u, p_obj))  # u là initiator
                        elif getattr(p_obj, "pair_role", "") == "initiator" or getattr(p_obj, "status", "") == "calling":
                            pairs.append((p_obj, u))  # p_obj là initiator
                        else:
                            pairs.append((u, p_obj))  # default

            single_users = [u for u in all_users if getattr(u, "phone", "") not in paired_phones]

            # 1. Update Pairs UI
            # Clear old pairs (except stretch)
            while self.pairs_layout.count() > 1:
                child = self.pairs_layout.takeAt(0)
                if child.widget():
                    child.widget().deleteLater()
            
            # Visibility: show if there are pairs AND any auto-pairing is active
            show_pairs = bool(pairs and getattr(self, "any_auto_pairing", self.global_auto_pairing))
            self.pairs_area.setVisible(show_pairs)

            self._cached_pairs = pairs  # Store for fast UI updates

            if show_pairs:
                # Force 50/50 split if it looks unbalanced (e.g. initial show)
                sizes = self.splitter.sizes()
                if sum(sizes) > 0 and (sizes[0] < 50 or sizes[1] < 50):
                    h = self.splitter.height()
                    self.splitter.setSizes([h // 2, h // 2])

                # Add cards before the stretch
                for i, (caller, receiver) in enumerate(pairs):
                    card = create_pair_card(caller, receiver, self._edit_user, self._delete_user)
                    self.pairs_layout.insertWidget(i, card)

            # 2. Update Single Users Table
            users = single_users
            self.table.setRowCount(0)
            for r, u in enumerate(users):
                self.table.insertRow(r)
                
                phone = self._get_value(u, "phone")
                role = self._get_value(u, "role")
                bal = self._get_value(u, "account_balance")
                status = self._get_value(u, "status")
                
                # Check warnings
                warn = ""
                warn_level = "error"  # "error"=đỏ, "warn"=vàng
                if getattr(u, "disconnected", False):
                    warn = "Mất kết nối"
                    warn_level = "error"
                elif not getattr(u, "status_paring", True) and not getattr(u, "current_partner", ""):
                    # Máy chưa phản hồi ping (đang bị health check hoặc mất kết nối tạm thời)
                    warn = "Chưa phản hồi"
                    warn_level = "warn"
                elif getattr(u, "insufficient_balance", False) and not getattr(u, "always_pair_zero_balance", False):
                    warn = "Hết tiền"
                    warn_level = "warn"


                phone_item = QTableWidgetItem(phone)
                phone_item.setTextAlignment(Qt.AlignCenter)
                self.table.setItem(r, 0, phone_item)

                role_item = QTableWidgetItem(role)
                role_item.setTextAlignment(Qt.AlignCenter)
                self.table.setItem(r, 1, role_item)
                
                # Sổ dư with QLabel for forced color
                bal_str = self._format_balance(bal)
                fbal = 0
                try: fbal = float(bal or 0)
                except: pass
                bal_lbl = QLabel(bal_str)
                if fbal == 0:
                    bal_lbl.setStyleSheet(f"color: {self.COLOR_BALANCE_ZERO.name()}; font-weight: bold;")
                elif fbal < 0:
                    bal_lbl.setStyleSheet(f"color: {self.COLOR_BALANCE_NEG.name()}; font-weight: bold;")
                else:
                    bal_lbl.setStyleSheet(f"color: {self.COLOR_BALANCE_POS.name()}; font-weight: bold;")
                bal_lbl.setAlignment(Qt.AlignCenter)
                self.table.setCellWidget(r, 2, bal_lbl)

                # Trạng thái with QLabel
                status_lbl = QLabel(status) # Placeholder text
                status_lbl.setObjectName(f"status_{phone}")
                status_lbl.setAlignment(Qt.AlignCenter)
                self.table.setCellWidget(r, 3, status_lbl)

                # Warning with QLabel
                warn_lbl = QLabel(warn)
                if warn:
                    if warn_level == "error":
                        warn_lbl.setStyleSheet("color: #FF4444; font-weight: bold;")
                    else:
                        warn_lbl.setStyleSheet("color: #FFB300; font-weight: bold;")
                warn_lbl.setAlignment(Qt.AlignCenter)
                self.table.setCellWidget(r, 4, warn_lbl)

                
                # Action buttons (Pure Icon)
                btn_widget = QWidget()
                btn_layout = QHBoxLayout(btn_widget)
                btn_layout.setContentsMargins(0, 0, 0, 0)
                btn_layout.setSpacing(6)
                btn_layout.setAlignment(Qt.AlignCenter)
                
                edit_btn = create_icon_button("save.svg", tooltip="Chỉnh sửa", icon_size=18, btn_size=30)
                edit_btn.clicked.connect(lambda checked=False, p=phone: self._edit_user(p))

                del_btn = create_icon_button("trash.svg", tooltip="Xóa", icon_size=18, btn_size=30)
                del_btn.clicked.connect(lambda checked=False, p=phone: self._delete_user(p))
                
                btn_layout.addWidget(edit_btn)
                btn_layout.addWidget(del_btn)
                self.table.setCellWidget(r, 5, btn_widget)
                self.table.setRowHeight(r, 38)
        except Exception as exc:
            print(f"Error loading users: {exc}")
        finally:
            self._set_table_loading(self.table, False)
            self._set_table_loading(self.pairs_scroll, False)
        self._cached_users = users # Store for timer
        self._update_status_ui() # Initial UI update

    # ─────────────────────────────────────────────────────────────────────────
    # STATUS DISPLAY HELPERS
    # ─────────────────────────────────────────────────────────────────────────

    _STATUS_LABEL = {
        "calling": "Đang gọi",
        "receiving": "Đang nhận cuộc gọi",
        "waiting_recall": "Đang chuẩn bị gọi lại",
        "idle": "Rảnh",
        "disconnected": "Mất kết nối",
    }

    def _recall_window(self, u) -> tuple[int, int]:
        """Return (recall_delay_sec, max_recall_delay_sec) as ints."""
        recall = 0
        max_recall = 0
        try: recall = int(getattr(u, "recall_delay_sec", 0) or 0)
        except: pass
        try: max_recall = int(getattr(u, "max_recall_delay_sec", 0) or 0)
        except: pass
        return recall, max_recall

    def _status_text_for_user(self, u, now_ms: int) -> str:
        """Compute display text for a user's status column.
        
        Rules (per 13-LOGIC-TU-DONG-GOI-DAY-DU.md & 08-TU-DONG-GHEP-CAP.md):
        - calling / receiving       → đếm LÊN từ lúc pair bắt đầu
        - waiting_recall            → đếm XUỐNG recall_delay..max_recall_delay giây
        - idle + recall_ts > 0      → đếm XUỐNG
        - others                    → tên trạng thái thuần
        """
        raw_status = str(getattr(u, "status", "")).lower()
        label = self._STATUS_LABEL.get(raw_status, raw_status)

        if raw_status in ("calling", "receiving"):
            # Đếm lên: bao lâu kể từ pair_timestamp
            p_ts = 0
            try: p_ts = int(getattr(u, "pair_timestamp", 0) or 0)
            except: pass
            if p_ts > 0:
                elapsed = max(0, (now_ms - p_ts) // 1000)
                m, s = divmod(elapsed, 60)
                return f"{label} ({m:02d}:{s:02d})"
            return label

        if raw_status == "waiting_recall":
            recall_ts = 0
            try: recall_ts = int(getattr(u, "recall_timestamp", 0) or 0)
            except: pass

            if recall_ts > 0:
                # Deadline thực tế là recall_ts + 25s buffer
                end_ts = recall_ts + 25000 
                remaining = max(0, (end_ts - now_ms) // 1000)
                return f"Đếm ngược gọi lại/Kẹt: {remaining}s"
            return label

        if raw_status == "idle":
            # Trường hợp đang trong cooldown trước khi gọi lại
            recall_ts = 0
            try: recall_ts = int(getattr(u, "recall_timestamp", 0) or 0)
            except: pass
            if recall_ts > 0:
                end_ts = recall_ts + 25000
                remaining = max(0, (end_ts - now_ms) // 1000)
                if remaining > 0:
                    return f"Đợi gọi lại: {remaining}s"

        # ── Health Check Countdown (Online/Balance check) ──
        h_checks = getattr(self, "_current_health_checks", None)
        if h_checks:
            phone = getattr(u, "phone", "")
            for check in h_checks.values():
                if phone in check.get('phones', []):
                    reason = str(check.get('reason', '')).lower()
                    start_ts = check.get('start_ts', 0)
                    duration_ms = 26500 # Should ideally match PairingService._health_check_duration_ms
                    remaining = max(0, (start_ts + duration_ms - now_ms) // 1000)
                    
                    if "case 2" in reason:
                        return f"Check Số dư/Vòng mới: {remaining}s"
                    elif "case 3" in reason or "time" in reason:
                        return f"Check Online/Số dư: {remaining}s"
                    elif "stuck" in reason:
                        return f"Check Kẹt/Online: {remaining}s"
                    return f"Đang kiểm tra: {remaining}s"

        return label

    def _update_status_ui(self):
        """Update ONLY the status column labels with countdowns if necessary."""
        now_ms = int(time.time() * 1000)
        
        # 1. Update cặp đang gọi
        for caller, receiver in getattr(self, "_cached_pairs", []):
            try:
                c_lbl = self.pairs_container.findChild(QLabel, f"pair_caller_{caller.phone}")
                if c_lbl:
                    c_lbl.setText(f"({self._status_text_for_user(caller, now_ms)})")
                    
                r_lbl = self.pairs_container.findChild(QLabel, f"pair_receiver_{receiver.phone}")
                if r_lbl:
                    r_lbl.setText(f"({self._status_text_for_user(receiver, now_ms)})")
            except Exception:
                pass
                
        if not getattr(self, "_cached_users", None): return
        
        # 2. Update bảng user đơn lẻ
        for r in range(self.table.rowCount()):
            if r >= len(self._cached_users): break
            u = self._cached_users[r]
            raw_status = str(getattr(u, "status", "")).lower()
            
            widget = self.table.cellWidget(r, 3)
            if not isinstance(widget, QLabel): continue
            
            status_text = self._status_text_for_user(u, now_ms)
            widget.setText(status_text)
            
            status_color = self.COLOR_STATUS.get(raw_status, self.COLOR_STATUS.get("unknown"))
            if status_color:
                widget.setStyleSheet(f"color: {status_color.name()}; font-weight: bold;")
            else:
                widget.setStyleSheet("color: #6B6B76; font-weight: bold;")

    def _edit_user(self, phone: str):
        if not self.api: return
        try:
            # Find user object in table or fetch again
            users = self.api.get_users(self.room_code)
            target = next((u for u in users if getattr(u, "phone", "") == phone), None)
            if not target:
                QMessageBox.warning(self, "Lỗi", "Không tìm thấy thông tin nhân viên.")
                return
                
            dlg = EditUserDialog(target, self)
            if dlg.exec() == QDialog.Accepted:
                vals = dlg.get_values()
                QCoreApplication.processEvents()
                self.api.update_user_settings(
                    phone,
                    vals["hangup_delay_sec"],
                    vals["recall_delay_sec"],
                    vals["max_hangup_delay_sec"],
                    vals["max_recall_delay_sec"],
                    vals["always_pair_zero_balance"]
                )
                self._refresh_data()
                QMessageBox.information(self, "Thành công", f"Đã cập nhật cài đặt cho {phone}")
        except Exception as e:
            QMessageBox.warning(self, "Lỗi", f"Không thể lưu cài đặt: {e}")

