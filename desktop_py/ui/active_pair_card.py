import time
from PySide6.QtWidgets import QFrame, QLabel, QHBoxLayout, QVBoxLayout
from .icon_utils import create_icon_button

# Nhãn hiển thị cho từng trạng thái (theo 13-LOGIC-TU-DONG-GOI-DAY-DU.md)
_STATUS_LABEL = {
    "calling": "Đang gọi",
    "receiving": "Đang nhận cuộc gọi",
    "waiting_recall": "Đang chuẩn bị gọi lại",
    "idle": "Rảnh",
    "disconnected": "Mất kết nối",
}

_STATUS_COLOR = {
    "calling": "#1565C0",      # Blue đậm
    "receiving": "#6A1B9A",    # Tím
    "waiting_recall": "#E65100", # Cam
    "idle": "#2E7D32",         # Green
    "disconnected": "#9E9E9E",
}


def _get_status_text_at_create(u) -> str:
    """Trạng thái ban đầu khi card được tạo. 
    Sẽ được cập nhật liên tục qua _update_status_ui trong UsersTab.
    Quy tắc (per 13-LOGIC-TU-DONG-GOI-DAY-DU.md):
      - calling / receiving   → Đếm LÊN từ pair_timestamp
      - waiting_recall        → Đếm XUỐNG recall_delay giây 
      - idle                  → Tên thuần
    """
    now_ms = int(time.time() * 1000)
    raw = str(getattr(u, "status", "")).lower()
    label = _STATUS_LABEL.get(raw, raw)

    if raw in ("calling", "receiving"):
        p_ts = 0
        try: p_ts = int(getattr(u, "pair_timestamp", 0) or 0)
        except: pass
        if p_ts > 0:
            elapsed = max(0, (now_ms - p_ts) // 1000)
            m, s = divmod(elapsed, 60)
            return f"{label} ({m:02d}:{s:02d})"

    if raw == "waiting_recall":
        recall = 0
        max_recall = 0
        recall_ts = 0
        try: recall = int(getattr(u, "recall_delay_sec", 0) or 0)
        except: pass
        try: max_recall = int(getattr(u, "max_recall_delay_sec", 0) or 0)
        except: pass
        try: recall_ts = int(getattr(u, "recall_timestamp", 0) or 0)
        except: pass
        if recall_ts > 0 and recall > 0:
            wait_sec = max_recall if max_recall > 0 else recall
            end_ts = recall_ts + wait_sec * 1000
            remaining = max(0, (end_ts - now_ms) // 1000)
            return f"Đếm ngược gọi lại: {remaining}s"

    return label


def create_pair_card(caller, receiver, on_edit, on_delete) -> QFrame:
    """
    Creates a UI card representing an active call pair (caller <-> receiver).
    Trạng thái hiển thị theo đúng 13-LOGIC-TU-DONG-GOI-DAY-DU.md:
    - Đang gọi / Đang nhận: đếm lên
    - Đang chuẩn bị gọi lại: đếm xuống
    """
    card = QFrame()
    card.setStyleSheet("""
        QFrame {
            background-color: #E3F2FD;
            border: 1px solid #BBDEFB;
            border-radius: 8px;
        }
        QLabel { border: none; background: transparent; }
    """)
    layout = QVBoxLayout(card)
    layout.setContentsMargins(10, 8, 10, 8)
    layout.setSpacing(4)

    # ── Caller row ──────────────────────────────────────────────────────────
    caller_row = QHBoxLayout()
    caller_row.addWidget(QLabel(f"📞 {caller.phone}"))

    raw_c = str(getattr(caller, "status", "")).lower()
    c_lbl = QLabel(f"({_get_status_text_at_create(caller)})")
    c_lbl.setObjectName(f"pair_caller_{caller.phone}")
    c_lbl.setStyleSheet(f"color: {_STATUS_COLOR.get(raw_c, '#1976D2')}; font-weight: bold;")
    caller_row.addWidget(c_lbl)
    caller_row.addStretch()

    if on_edit:
        c_edit = create_icon_button("save.svg", tooltip="Sửa", icon_size=16, btn_size=28)
        c_edit.clicked.connect(lambda: on_edit(caller.phone))
        caller_row.addWidget(c_edit)
    if on_delete:
        c_del = create_icon_button("trash.svg", tooltip="Xóa", icon_size=16, btn_size=28)
        c_del.clicked.connect(lambda: on_delete(caller.phone))
        caller_row.addWidget(c_del)
    layout.addLayout(caller_row)

    # ── Arrow ────────────────────────────────────────────────────────────────
    arrow_row = QHBoxLayout()
    arrow_lbl = QLabel("↕")
    arrow_lbl.setStyleSheet("font-size: 18px; color: #1976D2; font-weight: bold;")
    arrow_row.addStretch()
    arrow_row.addWidget(arrow_lbl)
    arrow_row.addStretch()
    layout.addLayout(arrow_row)

    # ── Receiver row ─────────────────────────────────────────────────────────
    recv_row = QHBoxLayout()
    recv_row.addWidget(QLabel(f"🎧 {receiver.phone}"))

    raw_r = str(getattr(receiver, "status", "")).lower()
    r_lbl = QLabel(f"({_get_status_text_at_create(receiver)})")
    r_lbl.setObjectName(f"pair_receiver_{receiver.phone}")
    r_lbl.setStyleSheet(f"color: {_STATUS_COLOR.get(raw_r, '#2E7D32')}; font-weight: bold;")
    recv_row.addWidget(r_lbl)
    recv_row.addStretch()

    if on_edit:
        r_edit = create_icon_button("save.svg", tooltip="Sửa", icon_size=16, btn_size=28)
        r_edit.clicked.connect(lambda: on_edit(receiver.phone))
        recv_row.addWidget(r_edit)
    if on_delete:
        r_del = create_icon_button("trash.svg", tooltip="Xóa", icon_size=16, btn_size=28)
        r_del.clicked.connect(lambda: on_delete(receiver.phone))
        recv_row.addWidget(r_del)
    layout.addLayout(recv_row)

    return card
