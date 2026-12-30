from __future__ import annotations

import json
import os
import sys
from pathlib import Path
from typing import Any


from dotenv import load_dotenv

# Load environment variables from env.local if it exists
env_path = Path(__file__).resolve().parent / "env.local"
if env_path.exists():
    load_dotenv(dotenv_path=env_path)

APP_NAME = "Call Admin Desktop (Python)"
# Supabase configuration is now loaded from env.local
# Or environment variables SUPABASE_URL/SUPABASE_KEY
DEFAULT_SUPABASE_URL = ""
DEFAULT_SUPABASE_KEY = ""


def _resolve_settings_path() -> Path:
    # PyInstaller one-file: __file__ is temporary, keep settings near exe.
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent / "settings.json"
    return Path(__file__).resolve().parent / "settings.json"


SETTINGS_PATH = _resolve_settings_path()


def load_settings() -> dict[str, Any]:
    if not SETTINGS_PATH.exists():
        return {}
    try:
        return json.loads(SETTINGS_PATH.read_text(encoding="utf-8"))
    except Exception:
        return {}


def save_settings(data: dict[str, Any]) -> None:
    SETTINGS_PATH.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")


def get_supabase_credentials() -> tuple[str, str]:
    """
    Load Supabase connection from environment first, then settings file.
    These values are app config, not user login inputs.
    """
    saved = load_settings()
    # Backward compatible keys:
    # - new: supabase_url / supabase_key
    # - old: url / key
    url = os.getenv(
        "SUPABASE_URL",
        saved.get("supabase_url", saved.get("url", DEFAULT_SUPABASE_URL)),
    ).strip()
    key = os.getenv(
        "SUPABASE_KEY",
        saved.get("supabase_key", saved.get("key", DEFAULT_SUPABASE_KEY)),
    ).strip()
    return url, key
