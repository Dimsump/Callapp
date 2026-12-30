from __future__ import annotations
import os
from typing import Optional

from PySide6.QtWidgets import (
    QHBoxLayout,
    QLineEdit,
    QLabel,
    QPushButton,
    QVBoxLayout,
    QWidget,
    QMessageBox
)
from PySide6.QtCore import Qt, QTimer, QThread, Signal, QSize
from PySide6.QtGui import QIcon, QPixmap, QPainter, QPen, QColor

try:
    from desktop_py.config import load_settings, save_settings, get_supabase_credentials
except Exception:
    from config import load_settings, save_settings, get_supabase_credentials

try:
    from desktop_py.supabase_api import SupabaseAdminApi
except Exception:
    from supabase_api import SupabaseAdminApi

class LoginWorker(QThread):
    finished = Signal(object, str, object) # api, room_code, user
    failed = Signal(str)

    def __init__(self, phone, room_code):
        super().__init__()
        self.phone = phone
        self.room_code = room_code

    def run(self):
        try:
            url, key = get_supabase_credentials()
            api = SupabaseAdminApi(url, key)
            user = api.login_admin_by_phone(self.phone, self.room_code)
            if user:
                self.finished.emit(api, self.room_code, user)
            else:
                self.failed.emit("Không tìm thấy admin với mã phòng này!")
        except Exception as e:
            self.failed.emit(str(e))

class LoginWidget(QWidget):
    def __init__(self, parent: Optional[QWidget] = None, on_success: Optional[callable] = None) -> None:
        super().__init__(parent)
        self.on_success = on_success

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        
        self.container = QWidget()
        self.container.setFixedWidth(400)
        form_layout = QVBoxLayout(self.container)
        form_layout.setSpacing(10)
        form_layout.setContentsMargins(24, 24, 24, 24)

        title = QLabel("ĐĂNG NHẬP")
        title.setAlignment(Qt.AlignCenter)
        title.setStyleSheet("font-weight:bold; font-size:20px; color:#1e88e5;")
        form_layout.addWidget(title)
        
        form_layout.addSpacing(10)

        self.phone_input = QLineEdit()
        self.phone_input.setPlaceholderText("Số điện thoại")
        self.phone_input.setMinimumHeight(40)
        self.phone_input.setStyleSheet("padding-left: 10px; border-radius: 4px; border: 1px solid #ccc;")
        form_layout.addWidget(QLabel("Số điện thoại:"))
        form_layout.addWidget(self.phone_input)

        self.room_input = QLineEdit()
        self.room_input.setPlaceholderText("4 ký tự (VD: 1234)")
        self.room_input.setMaxLength(4)
        self.room_input.setMinimumHeight(40)
        self.room_input.setStyleSheet("padding-left: 10px; border-radius: 4px; border: 1px solid #ccc;")
        form_layout.addWidget(QLabel("Mã phòng:"))
        form_layout.addWidget(self.room_input)

        # Enter Key Navigation
        self.phone_input.returnPressed.connect(self.room_input.setFocus)
        self.room_input.returnPressed.connect(self._handle_login)

        form_layout.addSpacing(15)

        self.login_btn = QPushButton("ĐĂNG NHẬP")
        self.login_btn.setMinimumHeight(48)
        self.login_btn.setStyleSheet("""
            QPushButton { 
                background-color:#1e88e5; color:white; font-weight:bold; font-size: 14px; 
                border-radius: 4px;
            }
            QPushButton:hover { background-color: #1976d2; }
            QPushButton:disabled { background-color: #bbdefb; }
        """)
        self.login_btn.clicked.connect(self._handle_login)
        form_layout.addWidget(self.login_btn)
        
        # Spinner state
        self.spinner_timer = QTimer(self)
        self.spinner_timer.timeout.connect(self._update_spinner)
        self.spinner_angle = 0
        self.login_worker = None
        
        root.addWidget(self.container, alignment=Qt.AlignCenter)

        self._load_saved_credentials()

    def _load_saved_credentials(self) -> None:
        saved = load_settings()
        self.phone_input.setText(saved.get("admin_phone", ""))
        self.room_input.setText(saved.get("room_code", ""))

    def _handle_login(self) -> None:
        if self.login_worker and self.login_worker.isRunning():
            return

        phone = self.phone_input.text().strip()
        room_code = self.room_input.text().strip().upper()
        
        if not phone or not room_code:
            QMessageBox.warning(self, "Lỗi", "Vui lòng nhập số điện thoại và mã phòng.")
            return
            
        # Start Loading UI
        self.login_btn.setText("") # Clear text to show only spinner
        self.login_btn.setEnabled(False)
        self.spinner_timer.start(50) # Update every 50ms
        
        # Start Worker Thread
        self.login_worker = LoginWorker(phone, room_code)
        self.login_worker.finished.connect(self._on_login_finished)
        self.login_worker.failed.connect(self._on_login_failed)
        self.login_worker.start()

    def _update_spinner(self):
        self.spinner_angle = (self.spinner_angle + 30) % 360
        pixmap = QPixmap(32, 32)
        pixmap.fill(Qt.transparent)
        
        painter = QPainter(pixmap)
        painter.setRenderHint(QPainter.Antialiasing)
        painter.translate(16, 16)
        painter.rotate(self.spinner_angle)
        
        pen = QPen(QColor("white"), 3)
        painter.setPen(pen)
        painter.drawArc(-8, -8, 16, 16, 0, 270 * 16)
        painter.end()
        
        self.login_btn.setIcon(QIcon(pixmap))
        self.login_btn.setIconSize(QSize(24, 24))

    def _stop_loading(self):
        self.spinner_timer.stop()
        self.login_btn.setIcon(QIcon())
        self.login_btn.setText("ĐĂNG NHẬP")
        self.login_btn.setEnabled(True)

    def _on_login_finished(self, api, room_code, user):
        # Save credentials on success
        saved = load_settings()
        saved["admin_phone"] = self.phone_input.text().strip()
        saved["room_code"] = room_code
        save_settings(saved)
        
        if self.on_success:
            self.on_success(api, room_code, user)

    def _on_login_failed(self, error_msg):
        self._stop_loading()
        QMessageBox.warning(self, "Lỗi đăng nhập", error_msg)
