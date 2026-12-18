"""Persistent settings for the Windows app, stored as JSON next to the app.

The file is user-editable and shared across versions: unknown keys are kept,
and any unreadable or corrupt file falls back to defaults instead of crashing.
"""

import json
import os
import sys

DEFAULT_CONFIG = {
    "last_port": "",
    "auto_connect": False,
    "show_logs": False,
    "close_to_tray": False,
}


def config_path() -> str:
    """config.json beside the exe when frozen, else beside this script.

    Deliberately not ``_MEIPASS``: bundled data is read-only and temporary,
    while the config must persist between runs.
    """
    if getattr(sys, "frozen", False):
        base = os.path.dirname(sys.executable)
    else:
        base = os.path.dirname(os.path.abspath(__file__))
    return os.path.join(base, "config.json")


def load_config(path: str) -> dict:
    """Load the config, filling in defaults and keeping unknown keys.

    Any error (missing file, bad JSON, wrong shape, permissions) returns the
    defaults rather than raising.
    """
    config = dict(DEFAULT_CONFIG)
    try:
        with open(path, "r", encoding="utf-8") as handle:
            parsed = json.load(handle)
        if isinstance(parsed, dict):
            config.update(parsed)
    except Exception:
        pass
    return config


def save_config(path: str, config: dict) -> None:
    """Write the config atomically: temp file in the same directory, then replace."""
    directory = os.path.dirname(os.path.abspath(path))
    os.makedirs(directory, exist_ok=True)
    temp = path + ".tmp"
    with open(temp, "w", encoding="utf-8") as handle:
        json.dump(config, handle, indent=2)
        handle.write("\n")
    os.replace(temp, path)
