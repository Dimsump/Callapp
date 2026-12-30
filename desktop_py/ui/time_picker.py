import math
from PySide6.QtWidgets import QDialog, QVBoxLayout, QHBoxLayout, QPushButton, QLabel, QWidget, QStackedWidget
from PySide6.QtCore import Qt, QPointF, Signal, QRectF, QTime
from PySide6.QtGui import QPainter, QColor, QPen, QFont

class ClockFace(QWidget):
    time_updated = Signal(int)
    time_selected = Signal(int)

    def __init__(self, is_hour=True, parent=None):
        super().__init__(parent)
        self.is_hour = is_hour
        self.current_value = 12 if is_hour else 0
        self.setMinimumSize(250, 250)
        self._is_dragging = False

    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        rect = self.rect()
        center = rect.center()
        radius = min(rect.width(), rect.height()) / 2.0 - 15
        
        # Background disk
        p.setPen(Qt.NoPen)
        p.setBrush(QColor("#F0F0F0"))
        p.drawEllipse(center, radius, radius)

        def get_pos(v, is_inner=False):
            r = radius * 0.6 if is_inner else radius * 0.85
            if self.is_hour:
                angle = math.pi / 2 - ((v % 12) * math.pi / 6)
            else:
                angle = math.pi / 2 - (v * math.pi / 30)
            cx = center.x() + r * math.cos(angle)
            cy = center.y() - r * math.sin(angle)
            return cx, cy

        is_cur_inner = self.is_hour and (self.current_value == 0 or self.current_value > 12)
        hx, hy = get_pos(self.current_value, is_cur_inner)
        
        # Dial hand
        p.setPen(QPen(QColor("#1976D2"), 2))
        p.drawLine(center.x(), center.y(), hx, hy)
        p.setBrush(QColor("#1976D2"))
        p.setPen(Qt.NoPen)
        p.drawEllipse(center, 4, 4)
        p.drawEllipse(QPointF(hx, hy), 15, 15)

        # Numbers
        font = QFont("Arial", 11)
        p.setFont(font)
        
        if self.is_hour:
            values = list(range(1, 13)) + [0] + list(range(13, 24))
            for v in values:
                is_inner = v == 0 or v > 12
                cx, cy = get_pos(v, is_inner)
                if v == self.current_value:
                    p.setPen(QPen(Qt.white))
                else:
                    p.setPen(QPen(Qt.black))
                text = str(v) if v != 0 else "00"
                p.drawText(QRectF(cx - 15, cy - 15, 30, 30), Qt.AlignCenter, text)
        else:
            values = range(0, 60, 5)
            for v in values:
                cx, cy = get_pos(v, False)
                if v == self.current_value:
                    p.setPen(QPen(Qt.white))
                else:
                    p.setPen(QPen(Qt.black))
                p.drawText(QRectF(cx - 15, cy - 15, 30, 30), Qt.AlignCenter, str(v).zfill(2))
                
    def mousePressEvent(self, event):
        self._is_dragging = True
        self.handle_mouse(event.pos())

    def mouseMoveEvent(self, event):
        if self._is_dragging:
            self.handle_mouse(event.pos())

    def handle_mouse(self, pos):
        rect = self.rect()
        center = rect.center()
        radius = min(rect.width(), rect.height()) / 2.0 - 15
        dx = pos.x() - center.x()
        dy = center.y() - pos.y()
        dist = math.hypot(dx, dy)
        if dist == 0:
            return
            
        angle = math.atan2(dy, dx)
        if angle < 0:
            angle += 2 * math.pi
            
        if self.is_hour:
            val = round((math.pi/2 - angle) / (math.pi/6)) % 12
            if val == 0: val = 12
            is_inner = dist < radius * 0.75
            if is_inner:
                if val == 12: self.current_value = 0
                else: self.current_value = val + 12
            else:
                self.current_value = val
        else:
            val = round((math.pi/2 - angle) / (math.pi/30)) % 60
            self.current_value = val
            
        self.time_updated.emit(self.current_value)
        self.update()

    def mouseReleaseEvent(self, event):
        self._is_dragging = False
        self.time_selected.emit(self.current_value)

class CustomTimePickerDialog(QDialog):
    def __init__(self, current_time=None, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Chọn thời gian")
        self.setFixedSize(300, 420)
        self.setStyleSheet("QDialog { background: white; }")
        
        self.hour = 0
        self.minute = 0
        if current_time:
            self.hour = current_time.hour()
            self.minute = current_time.minute()
            
        layout = QVBoxLayout(self)
        
        header = QHBoxLayout()
        self.btn_hour = QPushButton(f"{self.hour:02d}")
        lbl_colon = QLabel(":")
        lbl_colon.setFont(QFont("Arial", 36, QFont.Bold))
        lbl_colon.setStyleSheet("color: #9E9E9E;")
        self.btn_minute = QPushButton(f"{self.minute:02d}")
        
        for btn in (self.btn_hour, self.btn_minute):
            btn.setFont(QFont("Arial", 36, QFont.Bold))
            btn.setFlat(True)
            btn.setCursor(Qt.PointingHandCursor)
            
        self.btn_hour.setStyleSheet("color: #1976D2;")
        self.btn_minute.setStyleSheet("color: #9E9E9E;")
        
        self.btn_hour.clicked.connect(lambda: self.switch_mode('hour'))
        self.btn_minute.clicked.connect(lambda: self.switch_mode('minute'))
        
        header.addStretch()
        header.addWidget(self.btn_hour)
        header.addWidget(lbl_colon)
        header.addWidget(self.btn_minute)
        header.addStretch()
        layout.addLayout(header)
        
        self.stack = QStackedWidget()
        self.clock_h = ClockFace(is_hour=True)
        self.clock_h.current_value = self.hour
        self.clock_m = ClockFace(is_hour=False)
        self.clock_m.current_value = self.minute
        
        self.clock_h.time_updated.connect(self.update_h)
        self.clock_h.time_selected.connect(self.on_hour_selected)
        self.clock_m.time_updated.connect(self.update_m)
        
        self.stack.addWidget(self.clock_h)
        self.stack.addWidget(self.clock_m)
        layout.addWidget(self.stack)
        
        btns = QHBoxLayout()
        btns.addStretch()
        cancel_btn = QPushButton("HỦY")
        cancel_btn.setFlat(True)
        cancel_btn.setStyleSheet("color: #1976D2; font-weight: bold; font-size: 14px;")
        cancel_btn.setCursor(Qt.PointingHandCursor)
        cancel_btn.clicked.connect(self.reject)
        
        ok_btn = QPushButton("OK")
        ok_btn.setFlat(True)
        ok_btn.setStyleSheet("color: #1976D2; font-weight: bold; font-size: 14px;")
        ok_btn.setCursor(Qt.PointingHandCursor)
        ok_btn.clicked.connect(self.accept)
        
        btns.addWidget(cancel_btn)
        btns.addWidget(ok_btn)
        layout.addLayout(btns)
        
    def update_h(self, val):
        self.hour = val
        self.btn_hour.setText(f"{val:02d}")
        
    def update_m(self, val):
        self.minute = val
        self.btn_minute.setText(f"{val:02d}")
        
    def switch_mode(self, mode):
        if mode == 'hour':
            self.btn_hour.setStyleSheet("color: #1976D2;")
            self.btn_minute.setStyleSheet("color: #9E9E9E;")
            self.stack.setCurrentIndex(0)
        else:
            self.btn_hour.setStyleSheet("color: #9E9E9E;")
            self.btn_minute.setStyleSheet("color: #1976D2;")
            self.stack.setCurrentIndex(1)
            
    def on_hour_selected(self, val):
        self.update_h(val)
        self.switch_mode('minute')
        
    def get_time(self):
        return QTime(self.hour, self.minute)

class TimePickerWrapper(QPushButton):
    def __init__(self, current_time=None, parent=None):
        super().__init__(parent)
        self._time = current_time or QTime(0, 0)
        self.setText(self._time.toString("HH:mm"))
        self.setStyleSheet("QPushButton { text-align: left; padding: 5px 10px; background-color: #fff; border: 1px solid #ccc; border-radius: 4px; } QPushButton:hover { border-color: #1976D2; }")
        self.clicked.connect(self.show_picker)
        
    def setTime(self, t):
        self._time = t
        self.setText(self._time.toString("HH:mm"))
        
    def time(self):
        return self._time
        
    def show_picker(self):
        dlg = CustomTimePickerDialog(self._time, self)
        if dlg.exec() == QDialog.Accepted:
            self.setTime(dlg.get_time())
