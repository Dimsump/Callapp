"""PySide6 Stats widget for Admin demo.

Mirrors `StatsTab`: header with export/refresh buttons and a table of stats.
Provides `set_rows(stats)` and `load_from_supabase(api, room_code)` helpers.
"""
from __future__ import annotations

from typing import List, Optional, Any
from datetime import datetime, timedelta, time

from PySide6.QtWidgets import (
    QHBoxLayout,
    QLabel,
    QPushButton,
    QTableWidget,
    QTableWidgetItem,
    QVBoxLayout,
    QWidget,
    QHeaderView,
    QFileDialog,
    QMessageBox,
    QMenu,
    QComboBox,
    QDialog,
    QFormLayout,
    QDateTimeEdit,
    QDialogButtonBox
)
from PySide6.QtGui import QColor, QBrush, Qt
from PySide6.QtCore import QDate, QDateTime
from .icon_utils import load_icon

class CustomDateDialog(QDialog):
    def __init__(self, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Chọn khoảng thời gian")
        self.setFixedWidth(300)
        layout = QFormLayout(self)
        
        self.start_date = QDateTimeEdit()
        self.start_date.setCalendarPopup(True)
        self.start_date.setDateTime(QDateTime.currentDateTime().addDays(-7))
        self.start_date.setDisplayFormat("HH:mm dd/MM/yyyy")
        self.start_date.setMinimumHeight(32)
        
        self.end_date = QDateTimeEdit()
        self.end_date.setCalendarPopup(True)
        self.end_date.setDateTime(QDateTime.currentDateTime())
        self.end_date.setDisplayFormat("HH:mm dd/MM/yyyy")
        self.end_date.setMinimumHeight(32)
        
        layout.addRow("Từ thời điểm:", self.start_date)
        layout.addRow("Đến thời điểm:", self.end_date)
        
        btn_box = QDialogButtonBox(QDialogButtonBox.Ok | QDialogButtonBox.Cancel)
        btn_box.accepted.connect(self.validate_and_accept)
        btn_box.rejected.connect(self.reject)
        layout.addRow(btn_box)

    def validate_and_accept(self):
        s = self.start_date.dateTime()
        e = self.end_date.dateTime()
        if s > e:
            QMessageBox.warning(self, "Lỗi", "Thời điểm bắt đầu phải nhỏ hơn hoặc bằng kết thúc.")
            return
        if s.daysTo(e) > 365:
            QMessageBox.warning(self, "Lỗi", "Khoảng thời gian không được vượt quá 1 năm.")
            return
        self.accept()
        
    def get_dates(self):
        return self.start_date.dateTime().toPython(), self.end_date.dateTime().toPython()


class StatsWidget(QWidget):
    COLUMNS = ["from_phone", "to_phone", "start_ts", "end_ts"]

    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)

        # Color tokens (Android-like palette)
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

        root = QVBoxLayout(self)
        root.setContentsMargins(12, 12, 12, 12)

        header_row = QHBoxLayout()
        title = QLabel("Thống kê cuộc gọi")
        title.setStyleSheet("font-weight:600; font-size:16px")
        header_row.addWidget(title)
        
        header_row.addSpacing(20)
        
        self.filter_combo = QComboBox()
        self.filter_combo.addItems(["Hôm nay", "Tuần này", "Tháng này", "Năm nay", "Tùy chọn..."])
        self.filter_combo.setMinimumHeight(32)
        self.filter_combo.activated.connect(self._on_filter_changed)
        header_row.addWidget(self.filter_combo)

        self._prev_filter_idx = 0

        header_row.addStretch()
        self.export_btn = QPushButton(" Xuất dữ liệu")
        self.export_btn.setIcon(load_icon("file.svg"))
        self.export_btn.setMinimumHeight(32)
        
        # Setup Export Menu
        self.export_menu = QMenu(self)
        export_csv_action = self.export_menu.addAction("Xuất CSV (.csv)")
        export_xlsx_action = self.export_menu.addAction("Xuất Excel (.xlsx)")
        export_csv_action.triggered.connect(lambda: self._handle_export("csv"))
        export_xlsx_action.triggered.connect(lambda: self._handle_export("xlsx"))
        self.export_btn.setMenu(self.export_menu)

        self.refresh_btn = QPushButton(" Làm mới")
        self.refresh_btn.setIcon(load_icon("play.svg")) 
        self.refresh_btn.setMinimumHeight(32)
        self.refresh_btn.clicked.connect(self._on_refresh_clicked)
        
        header_row.addWidget(self.export_btn)
        header_row.addWidget(self.refresh_btn)
        root.addLayout(header_row)

        self.table = QTableWidget(0, len(self.COLUMNS))
        self.table.setHorizontalHeaderLabels([
            "Từ",
            "Đến",
            "Bắt đầu",
            "Kết thúc",
        ])
        
        # Equalize widths for start and end time columns
        header = self.table.horizontalHeader()
        header.setSectionResizeMode(QHeaderView.Interactive)
        header.setSectionResizeMode(2, QHeaderView.Stretch) # Bắt đầu
        header.setSectionResizeMode(3, QHeaderView.Stretch) # Kết thúc
        
        root.addWidget(self.table)

    def _get_value(self, obj: Any, key: str) -> str:
        if obj is None:
            return ""
        if isinstance(obj, dict):
            return str(obj.get(key, ""))
        return str(getattr(obj, key, ""))

    def _parse_time(self, timestamp_or_iso: Any) -> Optional[datetime]:
        if not timestamp_or_iso: return None
        try:
            val = str(timestamp_or_iso)
            if val.replace('.','',1).isdigit():
                fval = float(val)
                if fval > 1e11: fval /= 1000
                return datetime.fromtimestamp(fval)
            else:
                return datetime.fromisoformat(val.replace('Z', '+00:00'))
        except:
            return None

    def _format_time(self, timestamp_or_iso: Any) -> str:
        dt = self._parse_time(timestamp_or_iso)
        if dt:
            return dt.strftime("%H:%M:%S %d/%m/%Y")
        return str(timestamp_or_iso or "")

    def _on_filter_changed(self, idx: int):
        if idx == 4: # Tùy chọn
            dlg = CustomDateDialog(self)
            
            # Hồi phục lại giá trị cũ nếu đã từng chọn Tùy chọn trước đó
            if hasattr(self, "custom_start_date") and self.custom_start_date:
                dlg.start_date.setDateTime(self.custom_start_date)
            if hasattr(self, "custom_end_date") and self.custom_end_date:
                dlg.end_date.setDateTime(self.custom_end_date)
                
            if dlg.exec() == QDialog.Accepted:
                s, e = dlg.get_dates()
                self.custom_start_date = s
                self.custom_end_date = e
            else:
                self.filter_combo.blockSignals(True)
                self.filter_combo.setCurrentIndex(getattr(self, "_prev_filter_idx", 0))
                self.filter_combo.blockSignals(False)
                return
        self._prev_filter_idx = self.filter_combo.currentIndex()
        self._apply_filter_and_render()

    def _apply_filter_and_render(self, auto_fallback=False):
        if not hasattr(self, "_cached_stats_raw"): return
        
        max_idx = 3 # Can fallback up to "Năm nay"
        
        while True:
            idx = self.filter_combo.currentIndex()
            now = datetime.now()
            today = now.date()
            
            start_dt = None
            end_dt = None
            
            if idx == 0: # Hôm nay
                start_dt = datetime.combine(today, time.min)
                end_dt = datetime.combine(today, time.max)
            elif idx == 1: # Tuần này
                start_dt = datetime.combine(today - timedelta(days=today.weekday()), time.min)
                end_dt = datetime.combine(today, time.max)
            elif idx == 2: # Tháng này
                start_dt = datetime.combine(today.replace(day=1), time.min)
                end_dt = datetime.combine(today, time.max)
            elif idx == 3: # Năm nay
                start_dt = datetime.combine(today.replace(month=1, day=1), time.min)
                end_dt = datetime.combine(today, time.max)
            elif idx == 4: # Tùy chọn
                start_dt = getattr(self, "custom_start_date", None)
                end_dt = getattr(self, "custom_end_date", None)
                if not start_dt or not end_dt:
                    start_dt = datetime.min
                    end_dt = datetime.max

            filtered = []
            for s in self._cached_stats_raw:
                ts_val = self._get_value(s, "start_ts")
                dt = self._parse_time(ts_val)
                if dt:
                    # remove timezone info for comparison
                    dt = dt.replace(tzinfo=None)
                    if start_dt <= dt <= end_dt:
                        filtered.append(s)
                else:
                    pass
                    
            if auto_fallback and len(filtered) == 0 and idx < max_idx:
                # auto advance combo box and retry
                self.filter_combo.blockSignals(True)
                self.filter_combo.setCurrentIndex(idx + 1)
                self.filter_combo.blockSignals(False)
                self._prev_filter_idx = idx + 1
            else:
                self.set_rows(filtered)
                break

    def set_rows(self, stats: List[Any]) -> None:
        self.table.setSortingEnabled(False) # Disable sorting during update for speed
        self.table.setRowCount(len(stats))
        for r, s in enumerate(stats):
            for c, key in enumerate(self.COLUMNS):
                v = self._get_value(s, key)
                
                # Format time columns
                if key in ["start_ts", "end_ts"]:
                    v = self._format_time(v)
                
                item = QTableWidgetItem(v)
                item.setTextAlignment(Qt.AlignCenter)
                self.table.setItem(r, c, item)
        self.table.setSortingEnabled(True)

    def load_demo(self) -> None:
        demo = [
            {"id": "1", "from_phone": "0346000001", "to_phone": "0384000000", "start_ts": "1680000000", "end_ts": "1680000300", "room_code": "room1"},
            {"id": "2", "from_phone": "0346000002", "to_phone": "0384000001", "start_ts": "1680001000", "end_ts": "1680001300", "room_code": "room1"},
        ]
        self.set_rows(demo)

    def load_from_supabase(self, api, room_code: str) -> None:
        self._api = api
        self._room_code = room_code
        self.refresh_btn.setEnabled(False)
        self.refresh_btn.setText(" Đang tải...")
        
        # Note: In a production app, this should be moved to a QThread
        # For now, we optimize the rendering part.
        try:
            print(f"DEBUG: Loading stats for {room_code}...")
            s_raw = api.get_stats(room_code)
            stats = s_raw if s_raw is not None else []
            self._cached_stats_raw = stats
            
            # Khởi tạo mặc định nếu là tải lần đầu, kích hoạt Auto Fallback để dò Data
            self._apply_filter_and_render(auto_fallback=True)
            print(f"DEBUG: Loaded {len(stats)} stats.")
        except Exception as exc:
            print("Supabase error loading stats:", exc)
        finally:
            self.refresh_btn.setEnabled(True)
            self.refresh_btn.setText(" Làm mới")

    def _on_refresh_clicked(self):
        if hasattr(self, "_api") and hasattr(self, "_room_code"):
            self.load_from_supabase(self._api, self._room_code)

    def _handle_export(self, fmt: str):
        if self.table.rowCount() == 0:
            QMessageBox.warning(self, "Thông báo", "Không có dữ liệu để xuất!")
            return

        filename, _ = QFileDialog.getSaveFileName(
            self, "Lưu file", "", 
            "CSV Files (*.csv)" if fmt == "csv" else "Excel Files (*.xlsx)"
        )
        if not filename: return

        # Collector data
        data = []
        headers = []
        for c in range(self.table.columnCount()):
            headers.append(self.table.horizontalHeaderItem(c).text())
        
        for r in range(self.table.rowCount()):
            row_data = []
            for c in range(self.table.columnCount()):
                item = self.table.item(r, c)
                row_data.append(item.text() if item else "")
            data.append(row_data)

        try:
            if fmt == "csv":
                import csv
                with open(filename, 'w', newline='', encoding='utf-8-sig') as f:
                    writer = csv.writer(f)
                    writer.writerow(headers)
                    writer.writerows(data)
            else:
                # Require pandas and openpyxl
                try:
                    import pandas as pd
                    df = pd.DataFrame(data, columns=headers)
                    df.to_excel(filename, index=False)
                except ImportError:
                    QMessageBox.critical(self, "Lỗi", "Vui lòng cài đặt thư viện 'pandas' và 'openpyxl' để xuất Excel!\nLệnh: pip install pandas openpyxl")
                    return

            QMessageBox.information(self, "Thành công", f"Đã xuất dữ liệu ra file:\n{filename}")
        except Exception as e:
            QMessageBox.critical(self, "Lỗi", f"Không thể xuất file: {e}")
