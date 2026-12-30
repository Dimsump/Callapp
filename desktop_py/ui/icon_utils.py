from __future__ import annotations

from pathlib import Path
from PySide6.QtGui import QIcon
from PySide6.QtWidgets import QPushButton
from PySide6.QtCore import QSize

_ICONS_DIR = Path(__file__).resolve().parent / "icons"
_ICON_CACHE = {}

def load_icon(name: str) -> QIcon:
    if name in _ICON_CACHE:
        return _ICON_CACHE[name]
    p = _ICONS_DIR / name
    if p.exists():
        icon = QIcon(str(p))
        _ICON_CACHE[name] = icon
        return icon
    return QIcon()


def create_icon_button(name: str, tooltip: str | None = None, icon_size: int = 16, btn_size: int = 30) -> QPushButton:
    """Create a compact icon-only QPushButton with consistent sizing and styling.

    - name: filename under `icons/` (e.g. 'trash.svg')
    - tooltip: optional tooltip text
    - icon_size: icon pixmap size in px
    - btn_size: total button size in px (width and height)
    """
    btn = QPushButton()
    btn.setIcon(load_icon(name))
    btn.setIconSize(QSize(icon_size, icon_size))
    btn.setFixedSize(btn_size, btn_size)
    btn.setToolTip(tooltip or "")
    btn.setFlat(True)
    # Center icon and remove extra padding that can crop the icon
    btn.setStyleSheet(
        "QPushButton { background: transparent; border: none; padding: 0px; margin: 0px; }"
        "QPushButton:hover { background-color: rgba(0,0,0,0.04); border-radius: %dpx; }" % (btn_size // 2)
    )
    return btn
