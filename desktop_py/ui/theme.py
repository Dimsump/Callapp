from __future__ import annotations

import tkinter as tk
from tkinter import ttk

"""
Material-3-inspired palette (light) — simplified tokens for tkinter.
This aims to give a modern elevated surface, prominent primary color,
and subtle on-surface accents consistent with Material 3.
"""

PALETTE = {
    "bg": "#F7F7FC",            # background (surface 0)
    "surface": "#FFFFFF",       # main surface / cards
    "surface_variant": "#F2F3F7",# slightly elevated surface
    "elevated": "#FFFFFF",      # elevated cards
    "primary": "#6750A4",       # Material 3 primary
    "on_primary": "#FFFFFF",    # text on primary
    "primary_container": "#EADDFF",
    "on_primary_container": "#21005D",
    "secondary": "#625B71",
    "tertiary": "#7D5260",
    "outline": "#E7E0EC",
    "inverse_on_surface": "#F6EDFF",
    "error": "#B3261E",
    "success": "#1E7E34",
    "surface_border": "#E9E5EF",
    # elevation hint (subtle shadow color for elevated surfaces)
    "elevation": "#00000010",
    "muted": "#6B6B76",
    "selected": "#F4EDFF",
}

# Backwards-compatible aliases for older code that used different token names
PALETTE.update({
    "card": PALETTE["surface"],
    "panel": PALETTE["surface_variant"],
    "header": PALETTE["surface"],
    "sidebar": PALETTE["surface_variant"],
    "text": "#111827",
    "text_secondary": PALETTE["muted"],
    "accent": PALETTE["primary"],
    "accent2": "#5E3EA8",
    "accent_hover": "#4B2F86",
    "card_hover": PALETTE["selected"],
    "border": PALETTE["surface_border"],
    "border_color": PALETTE["surface_border"],
    # Common semantic aliases used across older UI modules
    "danger": PALETTE["error"],
    "warning": "#D97706",
    "row_alt": PALETTE["surface_variant"],
})

FONTS = {
    "title": ("Segoe UI Variable", 18, "bold"),
    "subtitle": ("Segoe UI", 12),
    "heading": ("Segoe UI Semibold", 13),
    "body": ("Segoe UI", 11),
    "body_bold": ("Segoe UI Semibold", 11),
    "caption": ("Segoe UI", 10),
    "nav": ("Segoe UI Semibold", 12),
    "stat": ("Segoe UI Light", 28),
}


def apply_theme(root: tk.Tk) -> None:
    style = ttk.Style(root)
    try:
        style.theme_use("clam")
    except Exception:
        pass

    root.configure(bg=PALETTE["bg"])

    # ── Base ──────────────────────────────────────────
    style.configure(
        ".",
        background=PALETTE["bg"],
        foreground=PALETTE["muted"],
        fieldbackground=PALETTE["surface"],
        bordercolor=PALETTE["surface_border"],
        font=FONTS["body"],
        relief="flat",
        borderwidth=0,
    )

    # ── Frames ────────────────────────────────────────
    style.configure("App.TFrame", background=PALETTE["bg"])
    style.configure("Panel.TFrame", background=PALETTE["surface_variant"])
    # Card styling: padding and subtle border to emulate Material cards
    style.configure("Card.TFrame", background=PALETTE["surface"], padding=(12, 12), borderwidth=1, relief="flat")
    style.configure("Sidebar.TFrame", background=PALETTE["surface_variant"])
    style.configure("Header.TFrame", background=PALETTE["surface"])
    style.configure("Sep.TFrame", background=PALETTE["surface_border"])

    # ── Labels ────────────────────────────────────────
    style.configure("Title.TLabel",
                    background=PALETTE["bg"],
                    foreground=PALETTE["primary"],
                    font=FONTS["title"])
    style.configure("Subtitle.TLabel",
                    background=PALETTE["surface"],
                    foreground=PALETTE["muted"],
                    font=FONTS["subtitle"])
    style.configure("Heading.TLabel",
                    background=PALETTE["card"],
                    foreground=PALETTE["text"],
                    font=FONTS["heading"])
    style.configure("App.TLabel",
                    background=PALETTE["card"],
                    foreground=PALETTE["text"],
                    font=FONTS["body"])
    style.configure("Muted.TLabel",
                    background=PALETTE["panel"],
                    foreground=PALETTE["muted"],
                    font=FONTS["caption"])
    style.configure("Status.TLabel",
                    background=PALETTE["header"],
                    foreground=PALETTE["success"],
                    font=FONTS["body_bold"])
    style.configure("Accent.TLabel",
                    background=PALETTE["surface"],
                    foreground=PALETTE["primary"],
                    font=FONTS["body_bold"])
    style.configure("Caption.TLabel",
                    background=PALETTE["card"],
                    foreground=PALETTE["text_secondary"],
                    font=FONTS["caption"])
    style.configure("Nav.TLabel",
                    background=PALETTE["sidebar"],
                    foreground=PALETTE["text_secondary"],
                    font=FONTS["nav"])
    style.configure("NavActive.TLabel",
                    background=PALETTE["sidebar"],
                    foreground=PALETTE["accent"],
                    font=FONTS["nav"])
    style.configure("StatNum.TLabel",
                    background=PALETTE["card"],
                    foreground=PALETTE["accent"],
                    font=FONTS["stat"])
    style.configure("Panel.TLabel",
                    background=PALETTE["panel"],
                    foreground=PALETTE["text"])
    style.configure("Header.TLabel",
                    background=PALETTE["header"],
                    foreground=PALETTE["text"],
                    font=FONTS["heading"])
    style.configure("Sidebar.TLabel",
                    background=PALETTE["sidebar"],
                    foreground=PALETTE["text_secondary"],
                    font=FONTS["body"])

    # ── Buttons ───────────────────────────────────────
    # Buttons: larger touch targets, rounded appearance via padding
    style.configure(
        "Accent.TButton",
        background=PALETTE["primary"],
        foreground=PALETTE["on_primary"],
        borderwidth=0,
        focusthickness=0,
        focuscolor=PALETTE["primary_container"],
        padding=(14, 10),
        font=FONTS["body_bold"],
        relief="flat",
    )
    style.map(
        "Accent.TButton",
        background=[("active", PALETTE["primary_container"])],
        foreground=[("disabled", PALETTE["muted"])],
    )
    style.configure(
        "Ghost.TButton",
        background=PALETTE["surface"],
        foreground=PALETTE["muted"],
        borderwidth=1,
        focusthickness=0,
        padding=(10, 8),
        font=FONTS["body"],
        relief="flat",
    )
    style.map(
        "Ghost.TButton",
        background=[("active", PALETTE["card_hover"])],
        foreground=[("active", PALETTE["accent"])],
    )
    style.configure(
        "Danger.TButton",
        background=PALETTE["error"],
        foreground=PALETTE["on_primary"],
        borderwidth=0,
        focusthickness=0,
        padding=(10, 8),
        font=FONTS["body"],
    )
    style.map("Danger.TButton", background=[("active", "#D46A5E")])

    style.configure(
        "Small.TButton",
        background=PALETTE["accent2"],
        foreground="white",
        borderwidth=0,
        focusthickness=0,
        padding=(8, 6),
        font=FONTS["caption"],
    )
    style.map("Small.TButton", background=[("active", PALETTE["accent_hover"])])

    # ── Notebook stays but hidden (we use custom nav) ─
    style.configure("TNotebook", background=PALETTE["surface_variant"], borderwidth=0)
    style.configure("TNotebook.Tab", background=PALETTE["surface_variant"], foreground=PALETTE["muted"], padding=(6, 6))
    style.map("TNotebook.Tab",
              background=[("selected", PALETTE["panel"])],
              foreground=[("selected", PALETTE["panel"])])

    # ── Treeview ──────────────────────────────────────
    style.configure(
        "Treeview",
        background=PALETTE["surface"],
        foreground=PALETTE["muted"],
        fieldbackground=PALETTE["surface"],
        bordercolor=PALETTE["surface_border"],
        rowheight=34,
        font=FONTS["body"],
    )
    style.map("Treeview",
              background=[("selected", PALETTE["primary_container"])],
              foreground=[("selected", PALETTE["on_primary_container"])])
    style.configure(
        "Treeview.Heading",
        background=PALETTE["surface_variant"],
        foreground=PALETTE["muted"],
        relief="flat",
        font=FONTS["body_bold"],
        padding=(8, 10),
    )
    style.map("Treeview.Heading", background=[("active", PALETTE["surface_variant"])])

    # ── Inputs ────────────────────────────────────────
    # Inputs: larger target, subtle border
    style.configure("TEntry",
                    fieldbackground=PALETTE["surface"],
                    foreground=PALETTE["muted"],
                    insertcolor=PALETTE["primary"],
                    padding=10,
                    relief="flat",
                    borderwidth=1,
                    bordercolor=PALETTE["surface_border"])
    style.configure("TCombobox",
                    fieldbackground=PALETTE["surface"],
                    foreground=PALETTE["muted"],
                    selectbackground=PALETTE["primary_container"],
                    padding=8)
    style.configure("TSpinbox",
                    fieldbackground=PALETTE["bg"],
                    foreground=PALETTE["text"],
                    insertcolor=PALETTE["accent"],
                    padding=6,
                    arrowcolor=PALETTE["accent"])
    style.configure("TCheckbutton",
                    background=PALETTE["surface_variant"],
                    foreground=PALETTE["muted"],
                    indicatorcolor=PALETTE["primary"],
                    focuscolor=PALETTE["surface_variant"])
    style.map("TCheckbutton",
              background=[("active", PALETTE["surface_variant"])],
              indicatorcolor=[("selected", PALETTE["primary"])])

    # ── Scrollbars ────────────────────────────────────
    style.configure("TScrollbar",
                    background=PALETTE["surface_variant"],
                    troughcolor=PALETTE["surface"],
                    arrowcolor=PALETTE["muted"],
                    bordercolor=PALETTE["surface_variant"],
                    relief="flat",
                    width=8)
    style.map("TScrollbar",
              background=[("active", PALETTE["primary_container"])],
              arrowcolor=[("active", PALETTE["primary"])])

    # Separator
    style.configure("TSeparator", background=PALETTE["surface_border"])
