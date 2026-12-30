"""PySide6 Schedules widget for Admin demo.

Mirrors `SchedulesTab`: header with action buttons and a table of schedules.
Supports `set_group_options(groups)` to map `target_group_id` to names and
`set_rows(schedules)` to populate the table. Includes `load_demo()` and a
`load_from_supabase(api, room_code)` helper.
"""
from __future__ import annotations

from typing import List, Optional, Any
from datetime import datetime

from PySide6.QtWidgets import (
    QHBoxLayout,
    QLabel,
    QPushButton,
    QTableWidget,
    QTableWidgetItem,
    QVBoxLayout,
    QWidget,
    QStyle,
    QHeaderView,
    QFrame,
    QGridLayout,
    QDialog,
    QFormLayout,
    QComboBox,
    QLineEdit,
    QCheckBox,
    QMessageBox,
    QMenu,
    QTimeEdit
)
from PySide6.QtCore import Qt, QTimer, QRect, QPoint, QEasingCurve, QPropertyAnimation, Property, QTime, QCoreApplication
from PySide6.QtGui import QPainter, QColor, QBrush, QPen, QFont
from .icon_utils import load_icon, create_icon_button
from .time_picker import TimePickerWrapper


class ToggleSwitch(QPushButton):
    def __init__(self, parent=None, width=60, height=24):
        super().__init__(parent)
        self.setCheckable(True)
        self.setFixedSize(width, height)
        # Force styles to avoid global interference
        self.setStyleSheet("background: transparent; border: none; padding: 0px; margin: 0px;")
        
        # Design parameters
        self._margin = 3
        self._diam = self.height() - (self._margin * 2)
        self._circle_pos = self._margin
        
        self._anim = QPropertyAnimation(self, b"circle_pos")
        self._anim.setDuration(120)
        self._anim.setEasingCurve(QEasingCurve.OutQuad)

    @Property(float)
    def circle_pos(self):
        return self._circle_pos

    @circle_pos.setter
    def circle_pos(self, pos):
        self._circle_pos = pos
        self.update()

    def setChecked(self, checked):
        super().setChecked(checked)
        # Sync position without animation
        val = self.width() - self._diam - self._margin if checked else self._margin
        self._circle_pos = float(val)
        self.update()

    def nextCheckState(self):
        super().nextCheckState()
        val = self.width() - self._diam - self._margin if self.isChecked() else self._margin
        self._anim.stop()
        self._anim.setEndValue(float(val))
        self._anim.start()

    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        
        # 1. Draw Background Pill (White with Black Outline)
        pen = QPen(Qt.black, 1.5)
        p.setPen(pen)
        p.setBrush(Qt.white)
        # Draw slightly inside to avoid edge clipping
        bg_rect = self.rect().adjusted(1, 1, -1, -1)
        p.drawRoundedRect(bg_rect, bg_rect.height()/2, bg_rect.height()/2)
        
        # 2. Draw Text (ON/OFF)
        p.setFont(QFont("Arial", 8, QFont.Bold))
        # Text takes the remaining space not used by the circle
        text_w = self.width() - self._diam - (self._margin * 2)
        if self.isChecked():
            # Slider is at right, text at left
            p.drawText(QRect(self._margin, 0, text_w, self.height()), Qt.AlignCenter, "ON")
        else:
            # Slider is at left, text at right
            p.drawText(QRect(self.width() - text_w - self._margin, 0, text_w, self.height()), Qt.AlignCenter, "OFF")
            
        # 3. Draw Slider (Solid Black Circle)
        p.setBrush(Qt.black)
        p.setPen(Qt.NoPen)
        # Centering Y: (total height - diameter) / 2
        y_center = (self.height() - self._diam) / 2
        p.drawEllipse(self._circle_pos, y_center, self._diam, self._diam)


class ScheduleDialog(QDialog):
    def __init__(self, groups, schedule_data=None, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Cài đặt lịch tự động" if not schedule_data else "Chỉnh sửa lịch tự động")
        self.setFixedWidth(500)
        self.groups = groups # List of (id, name)
        
        layout = QFormLayout(self)
        layout.setSpacing(10)
        
        time_layout = QHBoxLayout()
        self.start_input = TimePickerWrapper()
        self.start_input.setMinimumHeight(35)
        
        self.end_input = TimePickerWrapper()
        self.end_input.setMinimumHeight(35)
        
        def get_val(obj, key, default=""):
            if obj is None: return default
            if isinstance(obj, dict): return obj.get(key, default)
            return getattr(obj, key, default)

        if schedule_data:
            from_time = get_val(schedule_data, "start_time", "00:00")
            to_time = get_val(schedule_data, "end_time", "00:00")
            self.start_input.setTime(QTime.fromString(from_time, "HH:mm"))
            self.end_input.setTime(QTime.fromString(to_time, "HH:mm"))
        else:
            self.start_input.setTime(QTime(0, 0))
            self.end_input.setTime(QTime(0, 0))
            
        time_layout.addWidget(QLabel("Từ:"))
        time_layout.addWidget(self.start_input)
        time_layout.addWidget(QLabel("đến:"))
        time_layout.addWidget(self.end_input)
        layout.addRow("Khoảng thời gian:", time_layout)
        
        # Scope
        self.scope_combo = QComboBox()
        self.scope_combo.addItem("Hệ thống", "system")
        self.scope_combo.addItem("Tất cả các nhóm", "all_groups")
        self.scope_combo.addItem("Nhóm cụ thể", "specific_group")
        
        if schedule_data:
            scope = get_val(schedule_data, "scope", "system")
            idx = self.scope_combo.findData(scope)
            if idx >= 0: self.scope_combo.setCurrentIndex(idx)
            
        layout.addRow("Phạm vi:", self.scope_combo)
        
        # Specific Group
        self.group_combo = QComboBox()
        self.group_combo.setMinimumHeight(35)
        for gid, gname in groups:
            self.group_combo.addItem(gname, gid)
            
        if schedule_data and get_val(schedule_data, "target_group_id", ""):
            idx = self.group_combo.findData(get_val(schedule_data, "target_group_id", ""))
            if idx >= 0: self.group_combo.setCurrentIndex(idx)
            
        layout.addRow("Nhóm mục tiêu:", self.group_combo)
        
        # Repetition mode
        self.repeat_mode = QComboBox()
        self.repeat_mode.addItem("Mỗi ngày", "everyday")
        self.repeat_mode.addItem("Chọn thứ trong tuần", "custom")
        layout.addRow("Lặp lại:", self.repeat_mode)

        # Days of week container using Grid for 2 rows
        self.days_container = QWidget()
        days_grid = QGridLayout(self.days_container)
        days_grid.setContentsMargins(0, 0, 0, 0)
        days_grid.setSpacing(10)
        
        self.day_checks = []
        # Mapping: (label, value_str)
        day_config = [
            ("T2", "2"), ("T3", "3"), ("T4", "4"), 
            ("T5", "5"), ("T6", "6"), ("T7", "7"), ("CN", "1")
        ]
        
        enabled_days = []
        if schedule_data:
            d_str = get_val(schedule_data, "days_of_week", "1,2,3,4,5,6,7")
            if d_str:
                enabled_days = str(d_str).split(",")
            
            # If all 7 days are checked, set to "Everyday", else "Custom"
            if len(enabled_days) >= 7:
                self.repeat_mode.setCurrentIndex(0)
            else:
                self.repeat_mode.setCurrentIndex(1)
        else:
            enabled_days = ["1", "2", "3", "4", "5", "6", "7"]
            self.repeat_mode.setCurrentIndex(0)

        for i, (label, val_str) in enumerate(day_config):
            cb = QCheckBox(label)
            cb.setProperty("day_val", val_str)
            if val_str in enabled_days:
                cb.setChecked(True)
            self.day_checks.append(cb)
            
            # Arrange in 2 rows: 3 in first, 4 in second (or 4/3)
            row = i // 4
            col = i % 4
            days_grid.addWidget(cb, row, col)
            
        layout.addRow("", self.days_container)

        # Visibility logic
        def update_vis():
            # Scope logic
            is_specific = self.scope_combo.currentData() == "specific_group"
            self.group_combo.setEnabled(is_specific)
            
            # Repetition logic
            is_custom = self.repeat_mode.currentData() == "custom"
            self.days_container.setVisible(is_custom)
        
        self.scope_combo.currentIndexChanged.connect(update_vis)
        self.repeat_mode.currentIndexChanged.connect(update_vis)
        update_vis()
        
        # Buttons
        btn_layout = QHBoxLayout()
        cancel_btn = QPushButton("Hủy")
        cancel_btn.clicked.connect(self.reject)
        
        save_btn = QPushButton("Lưu cấu hình")
        save_btn.setStyleSheet("background-color: #1976D2; color: white; font-weight: bold;")
        save_btn.clicked.connect(self.accept)
        
        btn_layout.addWidget(cancel_btn)
        btn_layout.addWidget(save_btn)
        layout.addRow("", btn_layout)

    def accept(self):
        vals = self.get_values()
        start = vals["start_time"]
        end = vals["end_time"]
        days = vals["days_of_week"].split(",") if vals["days_of_week"] else []
        
        # 1. Basic format check
        if len(start) != 5 or len(end) != 5 or ":" not in start or ":" not in end:
            QMessageBox.warning(self, "Lỗi", "Định dạng thời gian không hợp lệ (HH:mm)")
            return
            
        # 2. End > Start for single day or non-consecutive days
        # Rule: If only 1 day OR if any pair of days is separated
        is_consecutive = True
        if len(days) == 0:
            QMessageBox.warning(self, "Lỗi", "Vui lòng chọn ít nhất một ngày trong tuần.")
            return

        if len(days) == 1:
            is_consecutive = False
        else:
            # Sort days 1=Sun, 2=Mon...
            # We want to check if they are consecutive. 
            d_ints = sorted([int(d) for d in days])
            # Check if all gaps are 1 (except maybe wrap around 7->1)
            # Actually user said "nếu phạm vi chỉ trong 1 thứ duy nhất , hai thứ cách nhau ít nhất 1 ngày"
            # This means if they are NOT consecutive, they can't be overnight.
            # Simplified: check for ANY gap > 1
            for i in range(len(d_ints) - 1):
                if d_ints[i+1] - d_ints[i] > 1:
                    is_consecutive = False
                    break
            # Wrap around check (Sunday(1) to Monday(2) is handled, but Saturday(7) to Sunday(1) is special)
            if is_consecutive and d_ints[-1] == 7 and d_ints[0] == 1:
                pass # This is consecutive
            elif is_consecutive and d_ints[-1] - d_ints[0] == len(days) - 1:
                pass # Also consecutive
            else:
                is_consecutive = False

        if not is_consecutive:
            if end <= start:
                QMessageBox.warning(self, "Lỗi", "Thời gian kết thúc phải sau thời gian bắt đầu (do các ngày không liên tiếp hoặc chỉ có 1 ngày).")
                return

        super().accept()

    def get_values(self):
        if self.repeat_mode.currentData() == "everyday":
            days = ["1", "2", "3", "4", "5", "6", "7"]
        else:
            days = [cb.property("day_val") for cb in self.day_checks if cb.isChecked()]
            
        return {
            "start_time": self.start_input.time().toString("HH:mm"),
            "end_time": self.end_input.time().toString("HH:mm"),
            "scope": self.scope_combo.currentData(),
            "target_group_id": self.group_combo.currentData() if self.scope_combo.currentData() == "specific_group" else "",
            "days_of_week": ",".join(days)
        }

class SchedulesWidget(QWidget):
    COLUMNS = [
        "id",
        "scope",
        "target_group_id",
        "start_time",
        "end_time",
        "days_of_week",
        "schedule_enabled",
    ]

    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self._group_map: dict[str, str] = {}
        self._group_map_list: List[tuple[str, str]] = []

        root = QVBoxLayout(self)
        root.setContentsMargins(12, 12, 12, 12)
        root.setSpacing(15)

        # Header with Title and Action Buttons
        header_row = QHBoxLayout()
        title = QLabel("Lịch tự động gọi")
        title.setStyleSheet("font-weight:700; font-size:18px; color: #333;")
        header_row.addWidget(title)

        header_row.addStretch()
        self.add_btn = QPushButton(" THÊM LỊCH")
        self.add_btn.setIcon(load_icon("file.svg"))
        
        # Style buttons
        self.add_btn.setMinimumHeight(40)
        self.add_btn.setContentsMargins(10, 0, 10, 0)
            
        self.add_btn.clicked.connect(self._on_add_clicked)

        header_row.addWidget(self.add_btn)
        root.addLayout(header_row)

        # Status Card Section
        self.status_card = QFrame()
        self.status_card.setObjectName("statusCard")
        self.status_card.setFrameShape(QFrame.StyledPanel)
        self.status_card.setStyleSheet("""
            #statusCard {
                background-color: #f8f9fa;
                border: 1px solid #dee2e6;
                border-radius: 8px;
                padding: 15px;
            }
            QLabel { color: #555; }
            #statusTitle { font-weight: bold; font-size: 14px; color: #1976D2; }
            #statusDetail { font-size: 13px; margin-top: 5px; }
        """)
        card_layout = QVBoxLayout(self.status_card)
        
        self.status_title_lbl = QLabel("Trạng thái: Chưa có lịch đang bật")
        self.status_title_lbl.setObjectName("statusTitle")
        
        self.status_time_lbl = QLabel("--:-- - --:--")
        self.status_time_lbl.setObjectName("statusDetail")
        
        self.status_scope_lbl = QLabel("Phạm vi: --")
        self.status_scope_lbl.setObjectName("statusDetail")
        
        self.status_repeat_lbl = QLabel("Lặp lại: --")
        self.status_repeat_lbl.setObjectName("statusDetail")
        
        card_layout.addWidget(self.status_title_lbl)
        card_layout.addWidget(self.status_time_lbl)
        card_layout.addWidget(self.status_scope_lbl)
        card_layout.addWidget(self.status_repeat_lbl)
        
        root.addWidget(self.status_card)

        self.table = QTableWidget(0, len(self.COLUMNS) + 1)
        self.table.setHorizontalHeaderLabels([
            "ID",
            "Phạm vi",
            "Nhóm",
            "Bắt đầu",
            "Kết thúc",
            "Ngày",
            "Trạng thái",
            "Thao tác"
        ])
        
        # Set table styling
        self.table.setAlternatingRowColors(True)
        self.table.setSelectionBehavior(QTableWidget.SelectRows)
        self.table.horizontalHeader().setStretchLastSection(True)
        self.table.verticalHeader().setVisible(False)
        self.table.verticalHeader().setDefaultSectionSize(42) # Slightly more room for centering
        
        # Adjust column widths
        header = self.table.horizontalHeader()
        header.setDefaultAlignment(Qt.AlignCenter)
        header.setSectionResizeMode(QHeaderView.Interactive)
        # Ratio-based or fixed based on content
        self.table.setColumnWidth(0, 100) # ID
        self.table.setColumnWidth(1, 120) # Phạm vi
        self.table.setColumnWidth(2, 120) # Nhóm
        self.table.setColumnWidth(3, 80)  # Bắt đầu
        self.table.setColumnWidth(4, 80)  # Kết thúc
        self.table.setColumnWidth(5, 120) # Ngày
        self.table.setColumnWidth(6, 100) # Trạng thái
        # Last column stretches
        
        root.addWidget(self.table)

        # Timer to refresh status cards and sync with DB
        self.refresh_timer = QTimer(self)
        self.refresh_timer.timeout.connect(self._on_sync_timeout)
        self.refresh_timer.start(10000) # Every 10s
        self._schedules_cache = []
    def _on_sync_timeout(self):
        self.update_status_card()
        if hasattr(self, "_api") and hasattr(self, "_room_code"):
            # Background refresh without showing messages
            try:
                schedules = self._api.get_schedules(self._room_code)
                self.set_rows(schedules)
            except:
                pass

    def set_group_options(self, groups: List[tuple[str, str]]) -> None:
        """Accept `[(id, name), ...]` to map `target_group_id` to human names."""
        self._group_map = {str(gid): name for gid, name in groups}
        self._group_map_list = groups

    def _format_days(self, days_str: str) -> str:
        if not days_str: return "Mỗi ngày"
        try:
            days = [int(d) for d in str(days_str).split(',')]
            if len(days) >= 7: return "Mỗi ngày"
            # 1=CN, 2=T2, ...
            mapping = {1: "CN", 2: "T2", 3: "T3", 4: "T4", 5: "T5", 6: "T6", 7: "T7"}
            days.sort()
            # Move CN (1) to end if sorting logically T2->CN
            if 1 in days:
                days.remove(1)
                days.append(1)
            return ", ".join([mapping.get(d, str(d)) for d in days])
        except:
            return str(days_str)

    def _format_scope(self, scope: str, group_id: str) -> str:
        if scope == "system": return "Toàn bộ"
        if scope == "all_groups": return "Tất cả các nhóm"
        if scope == "specific_group":
            group_name = self._group_map.get(str(group_id), "Nhóm N")
            return f"Nhóm: {group_name}"
        return str(scope)

    def _set_table_loading(self, widget, is_loading: bool):
        """Standardize the look and feel during data fetch."""
        widget.setEnabled(not is_loading)
        from PySide6.QtGui import QCursor
        if is_loading:
            widget.setCursor(QCursor(Qt.WaitCursor))
        else:
            widget.setCursor(QCursor(Qt.ArrowCursor))

    def set_rows(self, schedules: List[Any]) -> None:
        self._set_table_loading(self.table, True)
        try:
            schedules = schedules or []
            self._schedules_cache = schedules
            self.table.setRowCount(0)
            for r, s in enumerate(schedules):
                self.table.insertRow(r)
                for c, key in enumerate(self.COLUMNS):
                    v = self._get_value(s, key)
                    if key == "days_of_week":
                        v = self._format_days(v)
                    elif key == "scope":
                        target_id = self._get_value(s, "target_group_id")
                        v = self._format_scope(v, target_id)
                    elif key == "target_group_id":
                        v = self._group_map.get(str(v), v) if v else ""
                    elif key == "schedule_enabled":
                        is_on = str(v).lower() == "true"
                        btn = ToggleSwitch(width=60, height=24)
                        btn.setChecked(is_on)
                        
                        # Signal handling
                        btn.clicked.connect(lambda checked, sid=self._get_value(s, "id"): self.on_toggle_clicked(sid, checked))
                        
                        container = QWidget()
                        lay = QHBoxLayout(container)
                        lay.setContentsMargins(0, 0, 0, 0)
                        lay.setSpacing(0)
                        lay.addWidget(btn)
                        lay.setAlignment(Qt.AlignCenter)
                        self.table.setCellWidget(r, c, container)
                        continue
                    
                    item = QTableWidgetItem(str(v))
                    item.setTextAlignment(Qt.AlignCenter)
                    self.table.setItem(r, c, item)
                
                # Action Column (Edit & Delete)
                edit_btn = create_icon_button("save.svg", tooltip="Sửa lịch", icon_size=16, btn_size=30)
                edit_btn.clicked.connect(lambda checked=False, s=s: self._on_edit_clicked(s))
                
                del_btn = create_icon_button("trash.svg", tooltip="Xóa lịch", icon_size=16, btn_size=30)
                del_btn.clicked.connect(lambda checked=False, sid=self._get_value(s, "id"): self._delete_schedule_by_id(sid))

                container = QWidget()
                lay = QHBoxLayout(container)
                lay.setContentsMargins(0, 0, 0, 0)
                lay.setSpacing(6)
                lay.setAlignment(Qt.AlignCenter)
                lay.addWidget(edit_btn)
                lay.addWidget(del_btn)
                self.table.setCellWidget(r, len(self.COLUMNS), container)
        except Exception as e:
            print(f"Error loading schedules: {e}")
        finally:
            self._set_table_loading(self.table, False)

        self.update_status_card()

    def _get_value(self, obj: Any, key: str) -> str:
        if obj is None:
            return ""
        if isinstance(obj, dict):
            return str(obj.get(key, ""))
        return str(getattr(obj, key, ""))

    def update_status_card(self) -> None:
        if not hasattr(self, "_schedules_cache") or not self._schedules_cache:
            self.status_title_lbl.setText("Trạng thái: Chưa có lịch nào")
            self.status_time_lbl.setText("--:-- - --:--")
            self.status_scope_lbl.setText("Phạm vi: --")
            self.status_repeat_lbl.setText("Lặp lại: --")
            return

        now = datetime.now()
        current_time_str = now.strftime("%H:%M")
        current_day = (now.weekday() + 2) # weekday() is 0=Mon, ... 6=Sun. We want 2=T2, ... 7=T7, 1=CN
        if current_day > 7: current_day = 1 # Sunday fix

        active_sched = None
        next_sched = None
        min_diff_total = float('inf')

        # Map day 1..7 to human sort: 2,3,4,5,6,7,1
        day_sort = {2:0, 3:1, 4:2, 5:3, 6:4, 7:5, 1:6}

        enabled_schedules = [s for s in self._schedules_cache if str(self._get_value(s, "schedule_enabled")).lower() == "true"]
        
        if not enabled_schedules:
            self.status_title_lbl.setText("Trạng thái: Chưa có lịch đang bật")
            self.status_title_lbl.setStyleSheet("font-weight: bold; font-size: 14px; color: #D32F2F;")
            self.status_time_lbl.setText("--:-- - --:--")
            self.status_scope_lbl.setText("Phạm vi: --")
            self.status_repeat_lbl.setText("Lặp lại: --")
            return

        for s in enabled_schedules:
            start_str = self._get_value(s, "start_time")
            end_str = self._get_value(s, "end_time")
            days_raw = self._get_value(s, "days_of_week")
            try:
                days = [int(d) for d in str(days_raw).split(',')] if days_raw else [1,2,3,4,5,6,7]
            except:
                days = [1,2,3,4,5,6,7]
            
            # Check if active today
            if current_day in days and start_str <= current_time_str <= end_str:
                active_sched = s
                break # Active takes priority

            # Find nearest occurrence
            # We check 7 days ahead starting from today
            for day_offset in range(8):
                target_day = (now.weekday() + day_offset) % 7 + 2
                if target_day > 7: target_day = 1
                
                if target_day in days:
                    h, m = map(int, start_str.split(':'))
                    # Diff in minutes from now
                    # target_day occurrence
                    diff = (day_offset * 24 * 60) + (h * 60 + m) - (now.hour * 60 + now.minute)
                    if diff > 0: # Future
                        if diff < min_diff_total:
                            min_diff_total = diff
                            next_sched = s
                        break # Found earliest for this schedule

        if active_sched:
            self.status_title_lbl.setText("Trạng thái: Đang áp dụng")
            self.status_title_lbl.setStyleSheet("font-weight: bold; font-size: 14px; color: #2E7D32;")
            self.status_time_lbl.setText(f"Thời gian: {self._get_value(active_sched, 'start_time')} - {self._get_value(active_sched, 'end_time')}")
            scope = self._get_value(active_sched, "scope")
            tid = self._get_value(active_sched, "target_group_id")
            self.status_scope_lbl.setText(f"Phạm vi: {self._format_scope(scope, tid)}")
            self.status_repeat_lbl.setText(f"Lặp lại: {self._format_days(self._get_value(active_sched, 'days_of_week'))}")
        elif next_sched:
            self.status_title_lbl.setText("Trạng thái: Lịch tiếp theo")
            self.status_title_lbl.setStyleSheet("font-weight: bold; font-size: 14px; color: #1976D2;")
            
            diff_h = min_diff_total // 60
            diff_m = min_diff_total % 60
            countdown = f"{diff_h}h {diff_m}m" if diff_h > 0 else f"{diff_m}m"
            
            start = self._get_value(next_sched, 'start_time')
            end = self._get_value(next_sched, 'end_time')
            
            self.status_time_lbl.setText(f"Lịch: {start} - {end} (Bắt đầu sau {countdown})")
            scope = self._get_value(next_sched, "scope")
            tid = self._get_value(next_sched, "target_group_id")
            self.status_scope_lbl.setText(f"Phạm vi: {self._format_scope(scope, tid)}")
            self.status_repeat_lbl.setText(f"Lặp lại: {self._format_days(self._get_value(next_sched, 'days_of_week'))}")
        else:
            self.status_title_lbl.setText("Trạng thái: Không tìm thấy lịch sắp tới")
            self.status_title_lbl.setStyleSheet("font-weight: bold; font-size: 14px; color: #9E9E9E;")
            self.status_time_lbl.setText("--:--")
            self.status_scope_lbl.setText("--")
            self.status_repeat_lbl.setText("--")

    def on_toggle_clicked(self, schedule_id: str, checked: bool) -> None:
        # Update cache so status card refreshes
        for s in self._schedules_cache:
            if self._get_value(s, "id") == schedule_id:
                if checked:
                    # Check overlap with ALREADY enabled schedules
                    for other in self._schedules_cache:
                        if self._get_value(other, "id") != schedule_id and \
                           str(self._get_value(other, "schedule_enabled")).lower() == "true":
                            if self._check_overlap(s, other):
                                QMessageBox.warning(self, "Trùng lịch", "Không thể bật lịch này vì giao thoa thời gian với một lịch khác đang hoạt động!")
                                # Revert switch
                                if hasattr(self, "table"):
                                    # We need to find the row to update the switch back to False
                                    for r in range(self.table.rowCount()):
                                        if self.table.item(r, 0) and self.table.item(r, 0).text() == schedule_id:
                                            # Found row, get the switch widget
                                            container = self.table.cellWidget(r, 6)
                                            if container:
                                                sw = container.findChild(ToggleSwitch)
                                                if sw:
                                                    sw.blockSignals(True)
                                                    sw.setChecked(False)
                                                    sw.blockSignals(False)
                                            break
                                return
                
                # Update the object before API call
                if isinstance(s, dict):
                    s["schedule_enabled"] = checked
                    s["enabled"] = checked
                else:
                    s.schedule_enabled = checked
                    s.enabled = checked
                
                # API Call to persist
                try:
                    if hasattr(self, "_api"):
                        QCoreApplication.processEvents()
                        self._api.upsert_schedule(s)
                except Exception as e:
                    print(f"Error syncing toggle: {e}")
                finally:
                    # No easy way to find the specific switch again here easily without state,
                    # but since it's a fast call we just let it be.
                    pass
                break
        self.update_status_card()
        print(f"Schedule {schedule_id} toggled to {checked}")

    def load_demo(self) -> None:
        demo_groups = [("g1", "Nhóm A"), ("g2", "Nhóm B")]
        self.set_group_options(demo_groups)
        demo_schedules = [
            {"id": "s1", "scope": "all_groups", "target_group_id": "", "start_time": "09:00", "end_time": "10:00", "schedule_enabled": True, "days_of_week": "1,2,3,4,5", "last_updated": "1680000000"},
            {"id": "s2", "scope": "specific_group", "target_group_id": "g1", "start_time": "14:00", "end_time": "15:00", "schedule_enabled": False, "days_of_week": "6,7", "last_updated": "1680001000"},
        ]
        self.set_rows(demo_schedules)

    def _on_add_clicked(self):
        if not hasattr(self, "_api") or not self._api: return
        
        dlg = ScheduleDialog(self._group_map_list, parent=self)
        if dlg.exec() == QDialog.Accepted:
            vals = dlg.get_values()
            try:
                # Fix module import path
                import sys
                import os
                sys.path.append(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
                from models import ScheduleDto
                
                new_s = ScheduleDto(
                    room_code=self._room_code,
                    start_time=vals["start_time"],
                    end_time=vals["end_time"],
                    scope=vals["scope"],
                    target_group_id=vals["target_group_id"],
                    days_of_week=vals["days_of_week"],
                    schedule_enabled=True,
                    enabled=True
                )
                
                # Overlap check
                for other in self._schedules_cache:
                    if str(self._get_value(other, "schedule_enabled")).lower() == "true":
                        if self._check_overlap(new_s, other):
                            QMessageBox.warning(self, "Trùng lịch", "Lịch mới giao thoa thời gian với một lịch khác đang hoạt động!")
                            return

                self.add_btn.setEnabled(False)
                self.add_btn.setText(" Đang lưu...")
                QCoreApplication.processEvents()
                try:
                    self._api.upsert_schedule(new_s)
                    self.load_from_supabase(self._api, self._room_code)
                    QMessageBox.information(self, "Thành công", "Đã thêm lịch mới.")
                finally:
                    self.add_btn.setEnabled(True)
                    self.add_btn.setText(" Tạo lịch gọi")
            except Exception as e:
                QMessageBox.warning(self, "Lỗi", f"Không thể thêm lịch: {e}")
    def _on_edit_clicked(self, schedule_data: Any):
        if not hasattr(self, "_api") or not self._api: return
        
        dlg = ScheduleDialog(self._group_map_list, schedule_data=schedule_data, parent=self)
        if dlg.exec() == QDialog.Accepted:
            vals = dlg.get_values()
            
            # Check overlap before saving IF CURRENTLY ENABLED
            if str(self._get_value(schedule_data, "schedule_enabled")).lower() == "true":
                for other in self._schedules_cache:
                    if self._get_value(other, "id") != self._get_value(schedule_data, "id") and \
                       str(self._get_value(other, "schedule_enabled")).lower() == "true":
                        if self._check_overlap(vals, other): # vals is a dict, other is from cache
                            QMessageBox.warning(self, "Trùng lịch", "Cấu hình mới giao thoa thời gian với một lịch khác đang hoạt động!")
                            return

            # Update object
            if isinstance(schedule_data, dict):
                schedule_data.update(vals)
            else:
                for k, v in vals.items():
                    setattr(schedule_data, k, v)
            
            QCoreApplication.processEvents()
            try:
                # We need to ensure upsert_schedule handles update if ID is present
                self._api.upsert_schedule(schedule_data)
                self.load_from_supabase(self._api, self._room_code)
                QMessageBox.information(self, "Thành công", "Đã cập nhật lịch.")
            except Exception as e:
                QMessageBox.warning(self, "Lỗi", f"Không thể cập nhật lịch: {e}")

    def _delete_schedule_by_id(self, sid: str):
        reply = QMessageBox.question(self, "Xác nhận", f"Bạn có chắc muốn xóa lịch {sid}?", QMessageBox.Yes | QMessageBox.No)
        if reply == QMessageBox.Yes:
            QCoreApplication.processEvents()
            try:
                if self._api.delete_schedule(sid):
                    self.load_from_supabase(self._api, self._room_code)
                    QMessageBox.information(self, "Thành công", "Đã xóa lịch.")
                else:
                    QMessageBox.warning(self, "Lỗi", "Không thể xóa lịch.")
            except Exception as e:
                QMessageBox.warning(self, "Lỗi", f"Lỗi khi xóa: {e}")

    def load_from_supabase(self, api, room_code: str) -> None:
        self._api = api
        self._room_code = room_code
        try:
            print(f"DEBUG: Loading schedules for {room_code}...")
            s_raw = api.get_schedules(room_code)
            schedules = s_raw if s_raw is not None else []
            self._schedules_cache = schedules # Store cache early
            
            # Fetch groups to populate mapping and dialog options
            g_raw = api.get_groups(room_code)
            groups = g_raw if g_raw is not None else []
            self.set_group_options([(str(getattr(g, "id", "")), str(getattr(g, "name", ""))) for g in groups])
            
            self.set_rows(schedules)
            print(f"DEBUG: Loaded {len(schedules)} schedules.")
        except Exception as exc:
            print("Supabase error loading schedules:", exc)
            self._schedules_cache = []
            self.set_rows([])

    def _check_overlap(self, s1: Any, s2: Any) -> bool:
        """Check if two schedules overlap in day, time and target scope."""
        def get(obj, key):
            if obj is None: return ""
            if isinstance(obj, dict): return str(obj.get(key, ""))
            return str(getattr(obj, key, ""))

        # 1. Target intersection
        sc1, tid1 = get(s1, "scope"), get(s1, "target_group_id")
        sc2, tid2 = get(s2, "scope"), get(s2, "target_group_id")
        
        # If both are specific groups but different IDs, they don't overlap
        if sc1 == "specific_group" and sc2 == "specific_group" and tid1 != tid2:
            return False
            
        # 2. Day intersection
        d1 = set(get(s1, "days_of_week").split(",")) if get(s1, "days_of_week") else set()
        d2 = set(get(s2, "days_of_week").split(",")) if get(s2, "days_of_week") else set()
        if not (d1 & d2): return False
        
        # 3. Time intersection
        st1, et1 = get(s1, "start_time"), get(s1, "end_time")
        st2, et2 = get(s2, "start_time"), get(s2, "end_time")
        
        # Standardize for range matching (handle potential end < start wrap if needed)
        def get_ranges(s, e):
            if e >= s: return [(s, e)]
            return [(s, "23:59"), ("00:00", e)]

        r1 = get_ranges(st1, et1)
        r2 = get_ranges(st2, et2)
        
        for sub1 in r1:
            for sub2 in r2:
                if max(sub1[0], sub2[0]) < min(sub1[1], sub2[1]):
                    return True
        return False
