"""PySide6 Settings widget for Admin demo.

Compliance with 05-CAI-DAT-MAC-DINH.md:
- Room code display
- Default delay settings
- Random timing toggle & max values
- Apply to all users checkbox
- Test mode toggle (instant save)
- Save button logic
"""
from __future__ import annotations
from typing import Optional

from PySide6.QtWidgets import (
    QFormLayout,
    QLabel,
    QSpinBox,
    QVBoxLayout,
    QWidget,
    QCheckBox,
    QPushButton,
    QMessageBox,
    QHBoxLayout,
    QStyle
)
from PySide6.QtCore import Qt
from .icon_utils import load_icon

class SettingsWidget(QWidget):
    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.api = None
        self.room_code = ""
        self.old_cfg = None
        # Color tokens (Android-like palette)
        from PySide6.QtGui import QColor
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
        root.setContentsMargins(24, 24, 24, 24)

        title = QLabel("CÀI ĐẶT MẶC ĐỊNH")
        title.setStyleSheet("font-weight:bold; font-size:18px;")
        root.addWidget(title)
        
        root.addSpacing(10)

        form = QFormLayout()
        
        self.room_code_lbl = QLabel("...")
        self.room_code_lbl.setStyleSheet(f"font-family: monospace; font-size: 16px; color: {self.COLOR_BALANCE_ZERO.name()};")
        form.addRow("Mã phòng:", self.room_code_lbl)

        self.hangup_spin = QSpinBox()
        self.hangup_spin.setRange(10, 3600)
        form.addRow("Thời gian gác máy (giây):", self.hangup_spin)

        self.recall_spin = QSpinBox()
        self.recall_spin.setRange(7, 3600)
        form.addRow("Thời gian gọi lại (giây):", self.recall_spin)

        self.random_cb = QCheckBox("Bật thời gian ngẫu nhiên")
        self.random_cb.toggled.connect(self._on_random_toggled)
        form.addRow("", self.random_cb)

        self.max_hangup_spin = QSpinBox()
        self.max_hangup_spin.setRange(0, 3600)
        self.max_recall_spin = QSpinBox()
        self.max_recall_spin.setRange(0, 3600)
        
        self.max_hangup_lbl = QLabel("Max thời gian gác máy:")
        self.max_recall_lbl = QLabel("Max thời gian gọi lại:")
        
        form.addRow(self.max_hangup_lbl, self.max_hangup_spin)
        form.addRow(self.max_recall_lbl, self.max_recall_spin)
        
        self.max_hangup_lbl.setVisible(False)
        self.max_hangup_spin.setVisible(False)
        self.max_recall_lbl.setVisible(False)
        self.max_recall_spin.setVisible(False)

        self.apply_all_cb = QCheckBox("Áp dụng cho tất cả người dùng hiện tại")
        form.addRow("", self.apply_all_cb)

        self.test_mode_cb = QCheckBox("Chế độ kiểm thử (Test Mode)")
        self.test_mode_cb.setStyleSheet(f"color: {self.COLOR_WARNING.name()}; font-weight: bold;")
        self.test_mode_cb.clicked.connect(self._on_test_mode_clicked) # use clicked to catch user action
        form.addRow("", self.test_mode_cb)

        root.addLayout(form)
        root.addSpacing(20)

        self.save_btn = QPushButton("LƯU CÀI ĐẶT")
        self.save_btn.setIcon(load_icon("save.svg"))
        self.save_btn.setStyleSheet(f"background-color: {self.COLOR_STATUS.get('calling').name()}; color: white; font-weight: bold; padding: 10px 20px;")
        self.save_btn.clicked.connect(self._save_settings)
        
        btn_layout = QHBoxLayout()
        btn_layout.addStretch()
        btn_layout.addWidget(self.save_btn)
        
        root.addLayout(btn_layout)
        root.addStretch()

    def _on_random_toggled(self, checked: bool):
        self.max_hangup_lbl.setVisible(checked)
        self.max_hangup_spin.setVisible(checked)
        self.max_recall_lbl.setVisible(checked)
        self.max_recall_spin.setVisible(checked)

    def load_from_supabase(self, api, room_code: str) -> None:
        self.api = api
        self.room_code = room_code
        self.room_code_lbl.setText(room_code)
        
        try:
            cfg = api.get_global_config(room_code)
            self.old_cfg = cfg
            if cfg:
                h = int(getattr(cfg, "default_hangup_delay_sec", 10) or 10)
                r = int(getattr(cfg, "default_recall_delay_sec", 7) or 7)
                mh = int(getattr(cfg, "default_max_hangup_delay_sec", 0) or 0)
                mr = int(getattr(cfg, "default_max_recall_delay_sec", 0) or 0)
                
                self.hangup_spin.setValue(max(10, h))
                self.recall_spin.setValue(max(7, r))
                
                if mh > 0 or mr > 0:
                    self.random_cb.setChecked(True)
                    self.max_hangup_spin.setValue(mh)
                    self.max_recall_spin.setValue(mr)
                else:
                    self.random_cb.setChecked(False)
                    self.max_hangup_spin.setValue(0)
                    self.max_recall_spin.setValue(0)

            # Test mode is in auto_pairing or global_config depending on implementation
            tm = api.get_test_mode_enabled(room_code)
            # block signals temporarily so it doesn't trigger the clicked event
            self.test_mode_cb.blockSignals(True)
            self.test_mode_cb.setChecked(tm)
            self.test_mode_cb.blockSignals(False)
        except Exception as exc:
            pass

    def _on_test_mode_clicked(self):
        if not self.api: return
        checked = self.test_mode_cb.isChecked()
        try:
            self.api.set_test_mode_enabled(self.room_code, checked)
            QMessageBox.information(self, "Test Mode", f"Chế độ kiểm thử đã {'BẬT' if checked else 'TẮT'}.")
        except Exception as e:
            QMessageBox.warning(self, "Lỗi", str(e))
            self.test_mode_cb.setChecked(not checked) # revert

    def _save_settings(self):
        if not self.api: return
        
        h = self.hangup_spin.value()
        r = self.recall_spin.value()
        
        is_random = self.random_cb.isChecked()
        mh = self.max_hangup_spin.value() if is_random else 0
        mr = self.max_recall_spin.value() if is_random else 0
        
        # Validation
        if is_random:
            if mh > 0 and mh <= h:
                QMessageBox.warning(self, "Lỗi", "Max gác máy phải lớn hơn Thời gian gác máy.")
                return
            if mr > 0 and mr <= r:
                QMessageBox.warning(self, "Lỗi", "Max gọi lại phải lớn hơn Thời gian gọi lại.")
                return
                
        try:
            # 1. Update global config
            self.api.update_global_defaults(self.room_code, h, r, mh, mr)
            
            # 2. Update users
            apply_all = self.apply_all_cb.isChecked()
            users = self.api.get_users(self.room_code)
            count = 0
            
            old_h = int(getattr(self.old_cfg, "default_hangup_delay_sec", 10) or 10) if self.old_cfg else 10
            old_r = int(getattr(self.old_cfg, "default_recall_delay_sec", 7) or 7) if self.old_cfg else 7
            old_mh = int(getattr(self.old_cfg, "default_max_hangup_delay_sec", 0) or 0) if self.old_cfg else 0
            old_mr = int(getattr(self.old_cfg, "default_max_recall_delay_sec", 0) or 0) if self.old_cfg else 0

            for u in users:
                if getattr(u, "role", "") != "user": continue
                
                needs_update = False
                if apply_all:
                    needs_update = True
                else:
                    # Update if user was using old defaults
                    uh = int(getattr(u, "hangup_delay_sec", 10) or 10)
                    ur = int(getattr(u, "recall_delay_sec", 7) or 7)
                    umh = int(getattr(u, "max_hangup_delay_sec", 0) or 0)
                    umr = int(getattr(u, "max_recall_delay_sec", 0) or 0)
                    
                    if uh == old_h and ur == old_r and umh == old_mh and umr == old_mr:
                        needs_update = True
                
                if needs_update:
                    # preserve specific field
                    ap_zero = bool(getattr(u, "always_pair_zero_balance", False))
                    self.api.update_user_settings(
                        str(getattr(u, "phone", "")),
                        h, r, mh, mr, ap_zero
                    )
                    count += 1
                    
            QMessageBox.information(self, "Thành công", f"Đã lưu cài đặt và áp dụng cho {count} người dùng.")
            self.load_from_supabase(self.api, self.room_code) # refresh
        except Exception as e:
            QMessageBox.warning(self, "Lỗi khi lưu", str(e))
