"""PySide6 Groups widget for Admin demo.

Shows groups on the left, members on the right.
Compliance with `03-QUAN-LY-NHOM.md`:
- Create group
- Toggle master auto call
- List / delete groups
- Load members
"""
from __future__ import annotations

from typing import List, Optional

from PySide6.QtWidgets import (
    QLabel,
    QListWidget,
    QTableWidget,
    QTableWidgetItem,
    QVBoxLayout,
    QWidget,
    QHBoxLayout,
    QPushButton,
    QLineEdit,
    QMessageBox,
    QStyle,
    QDialog,
    QFormLayout,
    QComboBox,
    QFrame,
    QScrollArea,
    QListWidgetItem,
    QSplitter,
    QHeaderView
)
from PySide6.QtGui import QColor, QIcon, QBrush, QFont
from PySide6.QtCore import Qt, QTimer, QCoreApplication
import time
from .icon_utils import load_icon, create_icon_button
from .active_pair_card import create_pair_card


class AddMemberDialog(QDialog):
    """Dialog to select a free user and add to group."""
    def __init__(self, api, room_code, parent=None):
        super().__init__(parent)
        self.api = api
        self.room_code = room_code
        self.setWindowTitle("Thêm thành viên vào nhóm")
        self.setFixedWidth(350)
        
        layout = QVBoxLayout(self)
        layout.addWidget(QLabel("Chọn thành viên rảnh để thêm:"))
        
        self.member_combo = QComboBox()
        layout.addWidget(self.member_combo)
        
        # Load free users
        self._load_free_users()
        
        btn_layout = QHBoxLayout()
        cancel_btn = QPushButton("Hủy")
        cancel_btn.clicked.connect(self.reject)
        
        add_btn = QPushButton("Thêm")
        add_btn.setStyleSheet("background-color: #1976D2; color: white; font-weight: bold;")
        add_btn.clicked.connect(self.accept)
        
        btn_layout.addStretch()
        btn_layout.addWidget(cancel_btn)
        btn_layout.addWidget(add_btn)
        layout.addLayout(btn_layout)

    def _load_free_users(self):
        if not self.api: return
        try:
            users = self.api.get_users(self.room_code)
            # Filter users not in any group
            free = []
            for u in users:
                gid = getattr(u, "group_id", "")
                role = getattr(u, "role", "")
                if (not gid or str(gid).strip() == "") and role == "user":
                    free.append(u)
            
            for u in free:
                phone = str(getattr(u, "phone", ""))
                self.member_combo.addItem(phone, phone)
        except: pass

    def get_selected_phone(self):
        return self.member_combo.currentData()

class GroupsWidget(QWidget):
    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.api = None
        self.room_code = ""
        self.master_auto_call = False
        # Color tokens (match Android-like palette used in Users widget)
        self.COLOR_STATUS = {
            "calling": QColor("#1976D2"),
            "idle": QColor("#2E7D32"),
            "disconnected": QColor("#9E9E9E"),
            "unknown": QColor("#6B6B76"),
        }
        self.COLOR_BALANCE_POS = QColor("#2E7D32")
        self.COLOR_BALANCE_ZERO = QColor("#1565C0")
        self.COLOR_BALANCE_NEG = QColor("#D32F2F")
        self.COLOR_WARNING = QColor("#D84315")

        # Dynamic refresh for countdown
        self._cached_members = []
        self._cached_groups = []
        self._cached_all_users = []
        self.ui_timer = QTimer(self)
        self.ui_timer.timeout.connect(self._update_members_status_ui)
        self.ui_timer.start(1000) # Every 1s
        
        # Disabled local sync_timer to prevent blocking UI thread. 
        # State updates are now pushed from PairingService's background thread
        # self.sync_timer = QTimer(self)
        # self.sync_timer.timeout.connect(self._sync_states_periodically)
        # self.sync_timer.start(5000) 
        
        self._is_ping_checking = False
        
        root = QVBoxLayout(self)
        root.setContentsMargins(12, 12, 12, 12)

        # ── Ping Check Card (Initially Hidden) ──
        self.ping_card = QFrame()
        self.ping_card.setStyleSheet("background: #fff8e1; border: 1px solid #ffcc80; border-radius: 8px;")
        self.ping_card.setVisible(False)
        self.ping_card.setMinimumHeight(40)
        ping_layout = QHBoxLayout(self.ping_card)
        ping_layout.setContentsMargins(10, 5, 10, 5)

        self.ping_lbl = QLabel("")
        self.ping_lbl.setStyleSheet("color: #e65100; font-weight: bold; font-size: 13px;")
        ping_layout.addWidget(self.ping_lbl)

        self.btn_cancel_ping = QPushButton("Hủy (Dừng logic)")
        self.btn_cancel_ping.setStyleSheet("background-color: #f44336; color: white; padding: 5px 10px;")
        self.btn_cancel_ping.clicked.connect(self._cancel_ping_check)
        ping_layout.addWidget(self.btn_cancel_ping)
        
        root.addWidget(self.ping_card)

        # Header bar - Modernized and spaced
        header_card = QFrame()
        header_card.setStyleSheet("background: white; border-radius: 8px; border: 1px solid #e0e0e0;")
        header_card_layout = QVBoxLayout(header_card)
        
        header_bar = QHBoxLayout()
        header_bar.setContentsMargins(10, 5, 10, 5)
        
        # Group Creation Group
        create_box = QHBoxLayout()
        self.group_name_input = QLineEdit()
        self.group_name_input.setPlaceholderText("Nhập tên nhóm mới...")
        self.group_name_input.setMinimumWidth(150)
        self.group_name_input.setMinimumHeight(40) # Match button height
        create_box.addWidget(self.group_name_input)
        
        self.create_group_btn = QPushButton(" Tạo nhóm")
        self.create_group_btn.setIcon(load_icon("file.svg"))
        self.create_group_btn.setMinimumHeight(40)
        self.create_group_btn.clicked.connect(self._create_group)
        create_box.addWidget(self.create_group_btn)
        header_bar.addLayout(create_box)
        
        header_bar.addStretch()
        
        # Global Auto Call Toggle
        self.master_auto_call_btn = QPushButton(" BẬT TẤT CẢ TỰ ĐỘNG GỌI")
        self.master_auto_call_btn.setIcon(load_icon("play.svg"))
        self.master_auto_call_btn.setMinimumHeight(40)
        self.master_auto_call_btn.setMinimumWidth(220)
        self.master_auto_call_btn.clicked.connect(self._toggle_master_auto_call)
        header_bar.addWidget(self.master_auto_call_btn)
        
        header_card_layout.addLayout(header_bar)
        root.addWidget(header_card)
        root.addSpacing(10)

        # Left-right content
        content_layout = QHBoxLayout()
        
        # Left col: groups
        left_col = QVBoxLayout()
        left_col.addWidget(QLabel("Danh sách nhóm"))
        
        self.group_list = QListWidget()
        self.group_list.setFixedWidth(250)
        self.group_list.currentItemChanged.connect(self._on_group_changed)
        left_col.addWidget(self.group_list)
        
        self.delete_group_btn = QPushButton(" XÓA NHÓM")
        self.delete_group_btn.setIcon(load_icon("trash.svg"))
        self.delete_group_btn.setMinimumHeight(40)
        self.delete_group_btn.setStyleSheet("background-color: #fce4ec; color: #d81b60; font-weight: bold; border: 1px solid #f8bbd0;")
        self.delete_group_btn.clicked.connect(self._delete_selected_group)
        left_col.addWidget(self.delete_group_btn)
        
        content_layout.addLayout(left_col)

        # Right col: members
        right_col = QVBoxLayout()
        
        members_header = QHBoxLayout()
        members_header.addWidget(QLabel("Thành viên"))
        members_header.addStretch()
        
        self.group_auto_call_btn = QPushButton(" BẬT TỰ ĐỘNG GỌI")
        self.group_auto_call_btn.setIcon(load_icon("play.svg"))
        self.group_auto_call_btn.setMinimumHeight(40)
        self.group_auto_call_btn.clicked.connect(self._toggle_group_auto_call)
        members_header.addWidget(self.group_auto_call_btn)
        
        self.add_member_btn = QPushButton(" Thêm")
        self.add_member_btn.setIcon(load_icon("plus.svg"))
        self.add_member_btn.setMinimumHeight(40)
        self.add_member_btn.clicked.connect(self._add_member)
        members_header.addWidget(self.add_member_btn)
        
        right_col.addLayout(members_header)
        
        # Splitter for 50-50 or custom resizable space
        self.right_splitter = QSplitter(Qt.Vertical)
        
        # 1. Pairs Area
        self.pairs_area = QWidget()
        pairs_area_lay = QVBoxLayout(self.pairs_area)
        pairs_area_lay.setContentsMargins(0, 0, 0, 0)

        self.pairs_lbl = QLabel("=== Cặp đang gọi ===")
        self.pairs_lbl.setStyleSheet("font-weight: bold; color: #1565C0; margin-top: 5px;")
        pairs_area_lay.addWidget(self.pairs_lbl)
        
        self.pairs_scroll = QScrollArea()
        self.pairs_scroll.setWidgetResizable(True)
        self.pairs_scroll.setFrameShape(QFrame.NoFrame)
        
        self.pairs_container = QWidget()
        self.pairs_layout = QVBoxLayout(self.pairs_container)
        self.pairs_layout.setContentsMargins(0, 0, 5, 0)
        self.pairs_layout.setSpacing(8)
        self.pairs_layout.addStretch()
        
        self.pairs_scroll.setWidget(self.pairs_container)
        pairs_area_lay.addWidget(self.pairs_scroll)
        
        self.pairs_area.setVisible(False)
        self.right_splitter.addWidget(self.pairs_area)
        
        # 2. Members Table Area
        self.members_area = QWidget()
        members_area_lay = QVBoxLayout(self.members_area)
        members_area_lay.setContentsMargins(0, 5, 0, 0)
        
        self.members_table = QTableWidget(0, 5)
        self.members_table.setHorizontalHeaderLabels([
            "SĐT",
            "Số dư",
            "Trạng thái",
            "Cảnh báo",
            "Thao tác"
        ])
        self.members_table.verticalHeader().setDefaultSectionSize(38)
        self.members_table.verticalHeader().setVisible(False)
        self.members_table.setShowGrid(False)
        self.members_table.setStyleSheet("QTableWidget { gridline-color: transparent; border: none; background: white; }")
        
        gh = self.members_table.horizontalHeader()
        gh.setStretchLastSection(True)
        gh.setSectionResizeMode(0, QHeaderView.Stretch)
        gh.setSectionResizeMode(1, QHeaderView.Stretch)
        gh.setSectionResizeMode(2, QHeaderView.Stretch)
        gh.setSectionResizeMode(3, QHeaderView.Stretch)
        gh.setSectionResizeMode(4, QHeaderView.ResizeToContents)
        
        members_area_lay.addWidget(self.members_table)
        
        self.right_splitter.addWidget(self.members_area)
        
        # Set initial sizes for 50-50
        self.right_splitter.setSizes([300, 300])
        
        right_col.addWidget(self.right_splitter)
        content_layout.addLayout(right_col, 1)

        root.addLayout(content_layout)
        
        root.addLayout(content_layout)

    def update_sync_state(self, config: GlobalConfigDto, groups: list[GroupDto]):
        """Called by main app to sync UI with state pushed from background."""
        if not config: return
        self._cached_groups = groups
        
        # 1. Update Master Button State
        self.master_auto_call = bool(getattr(config, "master_auto_call_enabled", False))
        if self.master_auto_call:
            self.master_auto_call_btn.setText(" TẮT TẤT CẢ TỰ ĐỘNG GỌI")
            self.master_auto_call_btn.setIcon(load_icon("stop.svg"))
            self.master_auto_call_btn.setStyleSheet("background-color: #d32f2f; color: white; font-weight: bold;")
        else:
            self.master_auto_call_btn.setText(" BẬT TẤT CẢ TỰ ĐỘNG GỌI")
            self.master_auto_call_btn.setIcon(load_icon("play.svg"))
            self.master_auto_call_btn.setStyleSheet("background-color: #1976D2; color: white; font-weight: bold;")
            
        # 2. Update Group List Item Colors
        for i in range(self.group_list.count()):
            item = self.group_list.item(i)
            gid = item.data(Qt.UserRole)
            group_obj = next((gx for gx in groups if gx.id == gid), None)
            if group_obj:
                enabled = bool(getattr(group_obj, "auto_pairing_enabled", False))
                col = QColor("#C8E6C9") if enabled else QColor("#f5f5f5")
                item.setBackground(col)
                
        # 3. Update Current Group Button State
        current = self.group_list.currentItem()
        if current:
            cid = current.data(Qt.UserRole)
            self._update_group_button_state(cid)
        else:
            # No group selected, reset button to default
            self.group_auto_call_btn.setText(" BẬT TỰ ĐỘNG GỌI")
            self.group_auto_call_btn.setIcon(load_icon("play.svg"))
            self.group_auto_call_btn.setStyleSheet("background-color: #1976D2; color: white; font-weight: bold;")

    def load_from_supabase(self, api, room_code: str) -> None:
        self.api = api
        self.room_code = room_code
        self._refresh_master_state()
        self._refresh_groups()

    def _refresh_master_state(self):
        if not self.api or self._is_ping_checking: return
        try:
            cfg = self.api.get_global_config(self.room_code)
            if cfg:
                self.master_auto_call = bool(getattr(cfg, "master_auto_call_enabled", False))
                if self.master_auto_call:
                    self.master_auto_call_btn.setText(" TẮT TẤT CẢ TỰ ĐỘNG GỌI")
                    self.master_auto_call_btn.setIcon(load_icon("stop.svg"))
                    self.master_auto_call_btn.setStyleSheet("background-color: #d32f2f; color: white; font-weight: bold;")
                else:
                    self.master_auto_call_btn.setText(" BẬT TẤT CẢ TỰ ĐỘNG GỌI")
                    self.master_auto_call_btn.setIcon(load_icon("play.svg"))
                    self.master_auto_call_btn.setStyleSheet("background-color: #1976D2; color: white; font-weight: bold;")
        except Exception:
            pass

    def _sync_states_periodically(self):
        """Called every 5s to sync UI with DB."""
        if not self.api or self._is_ping_checking: return
        self._refresh_master_state()
        current = self.group_list.currentItem()
        if current:
            gid = current.data(Qt.UserRole)
            self._update_group_button_state(gid)

    def _refresh_groups(self):
        if not self.api: return
        self._set_table_loading(self.group_list, True)
        try:
            groups = self.api.get_groups(self.room_code)
            self._cached_groups = groups
            self.group_list.clear()
            # Sort groups oldest to newest (ascending)
            groups.sort(key=lambda g: (getattr(g, "created_at", "") or "", getattr(g, "id", "")))
            for g in groups:
                name = getattr(g, "name", "Nhóm N")
                enabled = bool(getattr(g, "auto_pairing_enabled", False))
                item = QListWidgetItem(name)
                item.setData(Qt.UserRole, g.id)
                # Background color based on auto call status
                col = QColor("#C8E6C9") if enabled else QColor("#f5f5f5")
                item.setBackground(col)
                self.group_list.addItem(item)
                
            if self.group_list.count():
                self.group_list.setCurrentRow(0)
            else:
                self.members_table.setRowCount(0)
        except Exception as exc:
            QMessageBox.warning(self, "Lỗi", f"Không thể tải nhóm: {exc}")
        finally:
            self._set_table_loading(self.group_list, False)

    def _on_group_changed(self, current, previous) -> None:
        if not current or not self.api:
            return
        gid = current.data(Qt.UserRole)
        # Use cache if available
        self._load_members(gid, self._cached_all_users)
        self._update_group_button_state(gid)

    def _update_group_button_state(self, gid: str):
        if not self.api: return
        # Use cache if available to prevent UI lag
        group = next((g for g in self._cached_groups if g.id == gid), None)
        if not group and self.api:
             # Fallback only if cache is empty (rare after login)
             group = self.api.get_group_by_id(gid)
             
        if group:
            enabled = bool(getattr(group, "auto_pairing_enabled", False))
            self._current_group_auto_call = enabled
            if enabled:
                self.group_auto_call_btn.setText(" TẮT TỰ ĐỘNG GỌI")
                self.group_auto_call_btn.setIcon(load_icon("stop.svg"))
                self.group_auto_call_btn.setStyleSheet("background-color: #d32f2f; color: white; font-weight: bold;")
            else:
                self.group_auto_call_btn.setText(" BẬT TỰ ĐỘNG GỌI")
                self.group_auto_call_btn.setIcon(load_icon("play.svg"))
                self.group_auto_call_btn.setStyleSheet("background-color: #1976D2; color: white; font-weight: bold;")

    def _translate_status(self, status: str) -> str:
        s = status.lower()
        if s == "idle": return "Đang rảnh"
        if s == "calling": return "Đang gọi"
        if s == "disconnected": return "Mất kết nối"
        if s == "pending": return "Chờ xử lý"
        return status


    def _format_time(self, timestamp_or_iso: Any) -> str:
        if not timestamp_or_iso: return ""
        try:
            from datetime import datetime
            val = str(timestamp_or_iso)
            # Try Unix timestamp
            if val.replace('.','',1).isdigit():
                dt = datetime.fromtimestamp(float(val))
            else:
                # Try ISO format
                dt = datetime.fromisoformat(val.replace('Z', '+00:00'))
            return dt.strftime("%H:%M:%S %d/%m/%Y")
        except:
            return str(timestamp_or_iso)

    def _format_balance(self, val: Any) -> str:
        try:
            v_int = int(float(val or 0))
            return f"{v_int:,} đồng".replace(',', '.')
        except:
            return f"{val} đồng"

    def _refresh_data(self, all_users: list[UserDto], health_checks: Optional[dict] = None):
        """Called by AdminApp periodically to refresh members and pairs UI without blocking."""
        self._cached_all_users = all_users
        self._current_health_checks = health_checks # Store for timer
        current = self.group_list.currentItem()
        if current:
            gid = current.data(Qt.UserRole)
            self._load_members(gid, all_users)

    def _set_table_loading(self, widget, is_loading: bool):
        """Standardize the look and feel during data fetch."""
        widget.setEnabled(not is_loading)
        if is_loading:
            from PySide6.QtGui import QCursor
            widget.setCursor(Qt.WaitCursor)
        else:
            widget.setCursor(Qt.ArrowCursor)

    def _load_members(self, gid: str, all_users: list[UserDto] | None = None) -> None:
        if not self.api: return
        self._set_table_loading(self.members_table, True)
        try:
            if all_users is None:
                if self._cached_all_users:
                    all_users = self._cached_all_users
                else:
                    all_users = self.api.get_users(self.room_code)
            
            self._cached_all_users = all_users
            members = [u for u in all_users if str(getattr(u, "group_id", "")) == gid]
            self._cached_members = members
            
            self.members_table.setRowCount(0)
            for r, u in enumerate(members):
                self.members_table.insertRow(r)
                phone = str(getattr(u, "phone", ""))
                phone_item = QTableWidgetItem(phone)
                phone_item.setTextAlignment(Qt.AlignCenter)
                self.members_table.setItem(r, 0, phone_item)
                
                # Sổ dư with QLabel
                bal_val = getattr(u, "account_balance", 0)
                bal_str = self._format_balance(bal_val)
                bal_lbl = QLabel(bal_str)
                try:
                    fbal = float(bal_val or 0)
                    if fbal == 0:
                        bal_lbl.setStyleSheet(f"color: {self.COLOR_BALANCE_ZERO.name()}; font-weight: bold;")
                    elif fbal < 0:
                        bal_lbl.setStyleSheet(f"color: {self.COLOR_BALANCE_NEG.name()}; font-weight: bold;")
                    else:
                        bal_lbl.setStyleSheet(f"color: {self.COLOR_BALANCE_POS.name()}; font-weight: bold;")
                except: pass
                bal_lbl.setAlignment(Qt.AlignCenter)
                self.members_table.setCellWidget(r, 1, bal_lbl)
                
                # Status with QLabel
                st_val = str(getattr(u, "status", ""))
                trans_st = self._translate_status(st_val)
                st_lbl = QLabel(trans_st)
                st_lbl.setObjectName(f"member_status_{phone}")
                st_lbl.setAlignment(Qt.AlignCenter)
                
                # Color status
                s_lower = st_val.lower()
                color = self.COLOR_STATUS.get(s_lower, self.COLOR_STATUS["unknown"])
                st_lbl.setStyleSheet(f"color: {color.name()}; font-weight: bold;")
                self.members_table.setCellWidget(r, 2, st_lbl)
                
                # compute warning
                disconnected = getattr(u, "disconnected", False)
                n_bal = getattr(u, "insufficient_balance", False)
                always_pair = getattr(u, "always_pair_zero_balance", False)
                
                warn = ""
                if disconnected: 
                    warn = "Mất kết nối"
                elif n_bal and not always_pair: 
                    warn = "Hết tiền"

                # Warning
                warn_lbl = QLabel(warn)
                if warn:
                    warn_lbl.setStyleSheet(f"color: {self.COLOR_WARNING.name()}; font-weight: bold;")
                warn_lbl.setAlignment(Qt.AlignCenter)
                self.members_table.setCellWidget(r, 3, warn_lbl)
                
                # Action: Remove from group
                del_btn = create_icon_button("trash.svg", tooltip="Xóa khỏi nhóm", icon_size=16, btn_size=30)
                del_btn.clicked.connect(lambda checked=False, p=phone: self._remove_member_from_group(p))
                
                container = QWidget()
                lay = QHBoxLayout(container)
                lay.setContentsMargins(0, 0, 0, 0)
                lay.setAlignment(Qt.AlignCenter)
                lay.addWidget(del_btn)
                self.members_table.setCellWidget(r, 4, container)

            # --- Update Active Cards ---
            paired_phones = set()
            pairs = []
            user_map = {getattr(u, "phone", ""): u for u in all_users}
            for u in members:
                phone = getattr(u, "phone", "")
                partner = getattr(u, "current_partner", "")
                if phone in paired_phones: continue
                if partner and partner in user_map:
                    p_obj = user_map[partner]
                    if getattr(p_obj, "current_partner", "") == phone:
                        paired_phones.add(phone)
                        paired_phones.add(partner)
                        # Xác định initiator: ưu tiên pair_role
                        if getattr(u, "pair_role", "") == "initiator":
                            pairs.append((u, p_obj))
                        elif getattr(p_obj, "pair_role", "") == "initiator":
                            pairs.append((p_obj, u))
                        else:
                            pairs.append((u, p_obj))

            # Visibility logic: Only show pairs if some form of auto-calling is active
            group_auto_enabled = False
            group_obj = next((g for g in self._cached_groups if g.id == gid), None)
            if group_obj:
                group_auto_enabled = bool(getattr(group_obj, "auto_pairing_enabled", False))

            show_pairs = bool(pairs and (self.master_auto_call or group_auto_enabled))
            self.pairs_area.setVisible(show_pairs)

            # Clear old cards
            while self.pairs_layout.count() > 1:
                child = self.pairs_layout.takeAt(0)
                if child.widget():
                    child.widget().deleteLater()
            
            self._cached_pairs = pairs if show_pairs else []

            if show_pairs:
                for i, (caller, receiver) in enumerate(pairs):
                    card = create_pair_card(caller, receiver, None, None)
                    self.pairs_layout.insertWidget(i, card)
            else:
                self._cached_pairs = []

        except Exception as e:
            print(f"Error loading members: {e}")
        finally:
            self._set_table_loading(self.members_table, False)
        self._cached_members = members
        self._update_members_status_ui()

    _STATUS_LABEL = {
        "calling": "Đang gọi",
        "receiving": "Đang nhận cuộc gọi",
        "waiting_recall": "Đang chuẩn bị gọi lại",
        "idle": "Rảnh",
        "disconnected": "Mất kết nối",
    }

    def _status_text_for_user(self, u, now_ms: int) -> str:
        raw_status = str(getattr(u, "status", "")).lower()
        label = self._STATUS_LABEL.get(raw_status, raw_status)

        if raw_status in ("calling", "receiving"):
            p_ts = 0
            try: p_ts = int(getattr(u, "pair_timestamp", 0) or 0)
            except: pass
            if p_ts > 0:
                elapsed = max(0, (now_ms - p_ts) // 1000)
                m, s = divmod(elapsed, 60)
                return f"{label} ({m:02d}:{s:02d})"
            return label

        if raw_status == "waiting_recall" or raw_status == "idle":
            # 1. Check Recall logic
            recall = 0
            try: recall = int(getattr(u, "recall_delay_sec", 0) or 0)
            except: pass
            max_r = 0
            try: max_r = int(getattr(u, "max_recall_delay_sec", 0) or 0)
            except: pass
            
            recall_ts = 0
            try: recall_ts = int(getattr(u, "recall_timestamp", 0) or 0)
            except: pass

            if recall_ts > 0:
                end_ts = recall_ts + 25000
                remaining = max(0, (end_ts - now_ms) // 1000)
                if remaining > 0:
                    prefix = "Đếm ngược gọi lại/Kẹt" if raw_status == "waiting_recall" else "Đợi gọi lại"
                    return f"{prefix}: {remaining}s"

        # 2. Health Check Countdown (Online/Balance check)
        h_checks = getattr(self, "_current_health_checks", None)
        if h_checks:
            phone = getattr(u, "phone", "")
            for check in h_checks.values():
                if phone in check.get('phones', []):
                    reason = str(check.get('reason', '')).lower()
                    start_ts = check.get('start_ts', 0)
                    duration_ms = 26500 
                    remaining = max(0, (start_ts + duration_ms - now_ms) // 1000)
                    
                    if "case 2" in reason:
                        return f"Check Số dư/Vòng mới: {remaining}s"
                    elif "case 3" in reason or "time" in reason:
                        return f"Check Online/Số dư: {remaining}s"
                    elif "stuck" in reason:
                        return f"Check Kẹt/Online: {remaining}s"
                    return f"Đang kiểm tra: {remaining}s"
        
        return label

    def _update_members_status_ui(self):
        """Update ONLY the status column labels for members with countdowns if necessary."""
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
            except Exception: pass
                
        if not getattr(self, "_cached_members", None): return
        
        # 2. Update bảng thành viên đơn lẻ
        for r in range(self.members_table.rowCount()):
            if r >= len(self._cached_members): break
            u = self._cached_members[r]
            raw_status = str(getattr(u, "status", "")).lower()
            
            widget = self.members_table.cellWidget(r, 2)
            if not isinstance(widget, QLabel): continue
            
            st_text = self._status_text_for_user(u, now_ms)
            widget.setText(st_text)

            color = self.COLOR_STATUS.get(raw_status, self.COLOR_STATUS.get("unknown"))
            if color:
                widget.setStyleSheet(f"color: {color.name()}; font-weight: bold;")

    def _set_loading(self, btn: QPushButton, is_loading: bool, text: str, icon_name: str = ""):
        """Helper to set button loading state."""
        btn.setEnabled(not is_loading)
        if is_loading:
            btn.setText(" Đang xử lý...")
            # Use a dummy icon or none during loading
            btn.setIcon(QIcon()) 
        else:
            btn.setText(text)
            if icon_name:
                btn.setIcon(load_icon(icon_name))
        QCoreApplication.processEvents()

    def _remove_member_from_group(self, phone: str):
        if not self.api: return
        current = self.group_list.currentItem()
        if not current: return
        gid = current.data(Qt.UserRole)
        
        reply = QMessageBox.question(self, "Xóa thành viên", f"Xóa {phone} khỏi nhóm này?", QMessageBox.Yes | QMessageBox.No)
        if reply == QMessageBox.Yes:
            try:
                # Find the button in the table to show loading if possible, 
                # but for simplicity we'll just process events
                self.api.remove_user_from_group(phone, gid)
                self._load_members(gid)
            except Exception as exc:
                QMessageBox.warning(self, "Lỗi", f"Không thể xóa thành viên: {exc}")

    def _create_group(self):
        if not self.api: return
        name = self.group_name_input.text().strip()
        if not name:
            QMessageBox.warning(self, "Lỗi", "Vui lòng nhập tên nhóm!")
            return
            
        self._set_loading(self.create_group_btn, True, " Tạo nhóm", "file.svg")
        try:
            self.api.create_group(name, self.room_code)
            self.group_name_input.clear()
            self._refresh_groups()
        except Exception as exc:
            QMessageBox.warning(self, "Lỗi", f"Không thể tạo nhóm: {exc}")
        finally:
            self._set_loading(self.create_group_btn, False, " Tạo nhóm", "file.svg")

    def _toggle_group_auto_call(self):
        if not self.api or self._is_ping_checking: return
        current = self.group_list.currentItem()
        if not current: return
        gid = current.data(Qt.UserRole)
        
        orig_text = self.group_auto_call_btn.text()
        orig_icon = "stop.svg" if "TẮT" in orig_text else "play.svg"
        
        self._set_loading(self.group_auto_call_btn, True, orig_text, orig_icon)
        try:
            g = self.api.get_group_by_id(gid)
            if not g: 
                self._set_loading(self.group_auto_call_btn, False, orig_text, orig_icon)
                return
            
            if not g.auto_pairing_enabled:
                # Request Ping Check from main window
                win = self.window()
                if hasattr(win, "trigger_ping_check"):
                    # The ping check UI will handle its own loading/blocking
                    win.trigger_ping_check("group", gid)
            else:
                # Tắt auto-call + gửi hangup cho user trong nhóm đang gọi
                win = self.window()
                if hasattr(win, "disable_auto_pairing_with_hangup"):
                    win.disable_auto_pairing_with_hangup("group", gid)
                else:
                    self.api.set_group_auto_pairing(gid, False)
                
                # Cập nhật UI button ngay lập tức
                self._update_group_button_state(gid)
                
                # Đồng bộ nút Master nếu chỉ có 1 nhóm
                if len(self._cached_groups) == 1:
                     self._refresh_master_state()
        except Exception as exc:
            print(f"Group toggle error: {exc}")
        finally:
             # State update might come from background, but we unlock it now
             self._set_loading(self.group_auto_call_btn, False, orig_text, orig_icon)

    def _toggle_master_auto_call(self):
        if not self.api or self._is_ping_checking: return
        
        orig_text = self.master_auto_call_btn.text()
        orig_icon = "stop.svg" if "TẮT" in orig_text else "play.svg"
        
        self._set_loading(self.master_auto_call_btn, True, orig_text, orig_icon)
        try:
            if not self.master_auto_call:
                win = self.window()
                if hasattr(win, "trigger_ping_check"):
                    win.trigger_ping_check("master")
            else:
                # Tắt master + gửi hangup tất cả user đang gọi
                win = self.window()
                if hasattr(win, "disable_auto_pairing_with_hangup"):
                    win.disable_auto_pairing_with_hangup("all_groups")
                else:
                    self.api.set_master_auto_call(self.room_code, False)
                    self.api.set_all_groups_auto_pairing(self.room_code, False)
        except Exception as exc:
            print(f"Master toggle error: {exc}")
        finally:
            self._set_loading(self.master_auto_call_btn, False, orig_text, orig_icon)


    def show_ping_check_ui(self, visible: bool, seconds: int = 0, scope: str = "", group_id: str = ""):
        self._is_ping_checking = visible
        self.ping_card.setVisible(visible)
        if visible:
            self.update_ping_seconds(seconds)

    def update_ping_seconds(self, seconds: int):
        self.ping_lbl.setText(f"Đang kiểm tra kết nối User và Số dư... còn {seconds} giây")

    def _cancel_ping_check(self):
        """Delegate cancel request to AdminApp's centralized ping check."""
        win = self.window()
        if hasattr(win, "ping_timer") and win.ping_timer.isActive():
            win.ping_timer.stop()
            win.is_ping_checking = False
        self._is_ping_checking = False
        self.ping_card.setVisible(False)

    def _add_member(self):
        if not self.api: return
        current = self.group_list.currentItem()
        if not current:
            QMessageBox.warning(self, "Lỗi", "Vui lòng chọn nhóm để thêm thành viên.")
            return
            
        gid = current.data(Qt.UserRole)
        dlg = AddMemberDialog(self.api, self.room_code, self)
        if dlg.exec() == QDialog.Accepted:
            phone = dlg.get_selected_phone()
            if phone:
                self._set_loading(self.add_member_btn, True, " Thêm", "plus.svg")
                try:
                    self.api.add_user_to_group(phone, gid)
                    self._load_members(gid)
                except Exception as exc:
                    QMessageBox.warning(self, "Lỗi", f"Không thể thêm thành viên: {exc}")
                finally:
                    self._set_loading(self.add_member_btn, False, " Thêm", "plus.svg")

    def _delete_selected_group(self):
        if not self.api: return
        current = self.group_list.currentItem()
        if not current:
            QMessageBox.warning(self, "Lỗi", "Vui lòng chọn nhóm để xóa.")
            return
            
        gid = current.data(Qt.UserRole)
        reply = QMessageBox.question(self, "Xác nhận xóa", f"Bạn có chắc muốn xóa nhóm {current.text()}?",
                                     QMessageBox.Yes | QMessageBox.No, QMessageBox.No)
        
        if reply == QMessageBox.Yes:
            self.delete_group_btn.setEnabled(False)
            self.delete_group_btn.setText(" Đang xóa...")
            QCoreApplication.processEvents()
            try:
                # API currently does not reset group_id on deletion, we might need to manually reset or it's handled server side?
                # Best effort: remove user from group explicitly
                users = self.api.get_users(self.room_code)
                for u in users:
                    if str(getattr(u, "group_id", "")) == gid:
                        self.api.remove_user_from_group(str(getattr(u, "phone", "")), gid)
                
                self.api.delete_group(gid)
                self._refresh_groups()
            except Exception as exc:
                QMessageBox.warning(self, "Lỗi", f"Không thể xóa nhóm: {exc}")
            finally:
                self.delete_group_btn.setEnabled(True)
                self.delete_group_btn.setText(" XÓA NHÓM")
