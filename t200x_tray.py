"""System tray icon and balloon notifications for the Windows app."""

import logging
import os
import sys
from typing import Callable, Optional

import pystray
from PIL import Image

logger = logging.getLogger(__name__)


def asset_path(name: str) -> str:
    """Bundled asset path (works for both script and PyInstaller exe).

    Same rule as ``t200x_min.bundle_dir()``; kept local so this module never
    imports the app that imports it.
    """
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, name)


class TrayIcon:
    """pystray icon running detached, with app-owned menu callbacks.

    pystray invokes the callbacks on its own thread, so the app must marshal
    them back onto the Tk thread (it posts them to its event queue).
    """

    def __init__(
        self,
        on_show: Callable[[], None],
        on_reconnect: Callable[[], None],
        on_quit: Callable[[], None],
    ) -> None:
        self._on_show = on_show
        self._on_reconnect = on_reconnect
        self._on_quit = on_quit
        self._icon: Optional[pystray.Icon] = None

    def start(self) -> None:
        menu = pystray.Menu(
            pystray.MenuItem("Show", self._menu_show, default=True),
            pystray.MenuItem("Reconnect", self._menu_reconnect),
            pystray.MenuItem("Quit", self._menu_quit),
        )
        try:
            with Image.open(asset_path("app_icon.png")) as source:
                image = source.resize((32, 32), Image.LANCZOS)
            self._icon = pystray.Icon("realme buds", image, "realme buds", menu)
            self._icon.run_detached()
        except Exception:
            logger.warning("Tray icon could not start; running without it", exc_info=True)
            self._icon = None  # no tray is better than a broken app

    @property
    def is_active(self) -> bool:
        """True once the tray icon actually started."""
        return self._icon is not None

    def stop(self) -> None:
        if self._icon is not None:
            try:
                self._icon.stop()
            except Exception:
                pass
            self._icon = None

    def notify(self, title: str, message: str) -> None:
        """Show a Windows balloon tip; never let a missing tray raise."""
        if self._icon is None:
            return
        try:
            self._icon.notify(message, title)
        except Exception:
            pass

    # pystray calls menu actions with (icon, item); both are unused here.
    def _menu_show(self, _icon, _item) -> None:
        self._on_show()

    def _menu_reconnect(self, _icon, _item) -> None:
        self._on_reconnect()

    def _menu_quit(self, _icon, _item) -> None:
        self._on_quit()
