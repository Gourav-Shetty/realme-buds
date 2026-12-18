"""Minimal Realme Buds T200x PC controller - Nothing-style UI.

Connection, game mode, noise cancelling / transparency / normal, and battery
for both earbuds and the case. Uses t200x_core.py for all protocol work.

Run: python t200x_min.py
"""

import ctypes
import os
import queue
import sys
import threading
import tkinter as tk

from t200x_config import config_path, load_config, save_config
from t200x_core import (
    ANC_MODES,
    BudsController,
    format_port_label,
    get_available_ports,
    pick_default_port,
)

# Nothing-style tokens: pure black, white type, red accent, one gray.
BG = "#000000"
FG = "#FFFFFF"
MUTED = "#8A8A8A"
LINE = "#2A2A2A"
RED = "#D71921"

ANC_BUTTONS = [
    ("Noise cancelling", "noise_cancelling"),
    ("Transparency", "transparency"),
    ("Normal", "normal"),
]


def bundle_dir() -> str:
    """Directory holding bundled data (works for both script and PyInstaller exe)."""
    return getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))


def load_dot_font() -> str:
    """Register Doto privately for this process; fall back to a monospace face."""
    path = os.path.join(bundle_dir(), "fonts", "Doto.ttf")
    try:
        if os.path.exists(path):
            ctypes.windll.gdi32.AddFontResourceExW(path, 0x10, 0)  # FR_PRIVATE
            return "Doto"
    except Exception:
        pass
    return "Consolas"


DOT = None  # font family, set in App.__init__ after Tk exists


class App(tk.Tk):
    def __init__(self) -> None:
        super().__init__()
        global DOT
        self.title("realme buds")
        self.configure(bg=BG)
        self.resizable(False, False)
        DOT = load_dot_font()

        self.core = BudsController()
        self.events: queue.Queue = queue.Queue()
        self.ports: list[dict] = []
        self._ports_initial = False
        self.connected = False
        self.game_on = False
        self.config = load_config(config_path())

        self.core.on_connection_change = lambda c, p, e: self.events.put(("conn", c, p, e))
        self.core.on_state_change = lambda g, a: self.events.put(("state", g, a))
        self.core.on_battery_change = lambda l, r, c, cl, cr, cc: self.events.put(("battery", l, r, c, cl, cr, cc))
        self.core.on_command_result = lambda a, ok, d: self.events.put(("result", a, ok, d))

        self._build()
        self._refresh_ports(initial=True)
        self.after(100, self._poll_events)
        self.protocol("WM_DELETE_WINDOW", self._on_close)

    # ---------------------------------------------------------------- widgets
    def _caption(self, parent: tk.Widget, text: str) -> tk.Label:
        return tk.Label(parent, text=text.upper(), bg=BG, fg=MUTED, font=("Segoe UI", 8))

    def _divider(self) -> None:
        tk.Frame(self.root_frame, bg=LINE, height=1).grid(sticky="ew", pady=(14, 0))

    def _build(self) -> None:
        self.root_frame = tk.Frame(self, bg=BG, padx=24, pady=20)
        self.root_frame.grid()

        # ---------------------------------------------------------- header row
        header = tk.Frame(self.root_frame, bg=BG)
        header.grid(row=0, column=0, sticky="ew")
        tk.Label(header, text="realme", bg=BG, fg=FG, font=(DOT, 22)).grid(row=0, column=0)
        tk.Label(header, text="●", bg=BG, fg=RED, font=("Segoe UI", 12)).grid(row=0, column=1, padx=2)
        tk.Label(header, text="buds", bg=BG, fg=FG, font=(DOT, 22)).grid(row=0, column=2)

        self.port_var = tk.StringVar(value="")
        self.port_menu = tk.OptionMenu(header, self.port_var, "")
        self.port_menu.configure(
            bg=BG, fg=MUTED, activebackground=BG, activeforeground=FG,
            highlightthickness=0, bd=0, font=("Segoe UI", 9),
        )
        self.port_menu["menu"].configure(bg=BG, fg=FG, activebackground=LINE, activeforeground=FG)
        self.port_menu.grid(row=0, column=3, padx=(24, 6), sticky="e")
        header.grid_columnconfigure(3, weight=1)

        self.connect_btn = tk.Button(
            header, text="CONNECT", command=self._toggle_connection,
            bg=FG, fg=BG, activebackground=MUTED, activeforeground=BG, bd=0,
            padx=14, pady=4, font=("Segoe UI", 9, "bold"),
        )
        self.connect_btn.grid(row=0, column=4)

        self._divider()

        # ------------------------------------------------------------- battery
        self.battery_labels: dict[str, tk.Label] = {}
        self.battery_dots: dict[str, tk.Label] = {}
        self.charging = {"left": False, "right": False, "case": False}
        battery = tk.Frame(self.root_frame, bg=BG)
        battery.grid(row=2, column=0, sticky="w", pady=(14, 0))
        for i, (key, caption) in enumerate([("left", "Left"), ("right", "Right"), ("case", "Case")]):
            label = tk.Label(battery, text="--", bg=BG, fg=FG, font=(DOT, 34))
            label.grid(row=0, column=i * 2, padx=(0 if i == 0 else 26, 0))
            self.battery_labels[key] = label
            # Caption plus a red charging dot in the caption's Segoe UI font
            # (Doto may lack the glyph).
            caption_row = tk.Frame(battery, bg=BG)
            caption_row.grid(row=1, column=i * 2, sticky="w")
            self._caption(caption_row, caption).grid(row=0, column=0)
            dot = tk.Label(caption_row, text="", bg=BG, fg=RED, font=("Segoe UI", 8))
            dot.grid(row=0, column=1, padx=(4, 0))
            self.battery_dots[key] = dot
        tk.Button(
            battery, text="↻", command=self.core.query_battery,
            bg=BG, fg=MUTED, activebackground=BG, activeforeground=FG, bd=0,
            font=("Segoe UI", 12), padx=8,
        ).grid(row=0, column=7, padx=(18, 0))

        self._divider()

        # -------------------------------------------------------- noise control
        self._caption(self.root_frame, "Noise control").grid(row=4, column=0, sticky="w", pady=(14, 6))
        noise = tk.Frame(self.root_frame, bg=BG)
        noise.grid(row=5, column=0, sticky="w")
        self.anc_buttons: dict[str, tk.Button] = {}
        for i, (label, key) in enumerate(ANC_BUTTONS):
            button = tk.Button(
                noise, text=label.upper(), command=lambda k=key: self.core.set_anc(k),
                bg=BG, fg=FG, activebackground=LINE, activeforeground=FG, bd=1,
                relief="solid", highlightthickness=0, padx=12, pady=6,
                font=("Segoe UI", 8, "bold"),
            )
            button.configure(highlightbackground=LINE)
            button.grid(row=0, column=i, padx=(0 if i == 0 else 8, 0))
            self.anc_buttons[key] = button

        self._divider()

        # ------------------------------------------------------------ game mode
        game = tk.Frame(self.root_frame, bg=BG)
        game.grid(row=7, column=0, sticky="ew", pady=(14, 0))
        self._caption(game, "Game mode").grid(row=0, column=0, sticky="w")
        self.game_btn = tk.Button(
            game, text="OFF", command=self._toggle_game,
            bg=BG, fg=MUTED, activebackground=LINE, activeforeground=FG, bd=1,
            relief="solid", highlightthickness=0, padx=16, pady=4,
            font=("Segoe UI", 8, "bold"),
        )
        self.game_btn.configure(highlightbackground=LINE)
        self.game_btn.grid(row=0, column=1, sticky="e")
        game.grid_columnconfigure(1, weight=1)

        # ---------------------------------------------------------------- hint
        self.hint = tk.Label(self.root_frame, text=" ", bg=BG, fg=RED, font=("Segoe UI", 8))
        self.hint.grid(row=8, column=0, sticky="w", pady=(14, 0))

    # ---------------------------------------------------------------- helpers
    def _refresh_ports(self, initial: bool = False) -> None:
        """Scan for COM ports on a background thread; the UI never waits for it."""
        self._ports_initial = initial

        def _scan() -> None:
            self.events.put(("ports", get_available_ports()))

        threading.Thread(target=_scan, daemon=True).start()

    def _apply_ports(self, ports: list[dict], initial: bool = False) -> None:
        self.ports = ports
        labels = [format_port_label(p) for p in self.ports] or ["no ports"]
        menu = self.port_menu["menu"]
        menu.delete(0, "end")
        for label in labels:
            menu.add_command(label=label, command=lambda l=label: self.port_var.set(l))
        preferred = pick_default_port(self.ports, self.config.get("last_port", ""))
        chosen = next((format_port_label(p) for p in self.ports if p["device"] == preferred), labels[0])
        self.port_var.set(chosen)
        if initial and not self.ports:
            self.hint["text"] = "No COM ports found - pair the buds first."

    def _selected_port(self) -> str:
        label = self.port_var.get()
        for port in self.ports:
            if format_port_label(port) == label:
                return port["device"]
        return ""

    def _toggle_connection(self) -> None:
        if self.connected:
            self.core.disconnect()
        else:
            port = self._selected_port()
            if port:
                self.hint["text"] = " "
                self.core.connect(port)

    def _toggle_game(self) -> None:
        self.core.set_game_mode(not self.game_on)

    def _poll_events(self) -> None:
        try:
            while True:
                self._handle(*self.events.get_nowait())
        except queue.Empty:
            pass
        self.after(100, self._poll_events)

    def _handle(self, kind: str, *data) -> None:
        if kind == "conn":
            connected, port, error = data
            self.connected = connected
            self.connect_btn["text"] = "DISCONNECT" if connected else "CONNECT"
            self.hint["text"] = f"Connection failed: {error}" if error else " "
            if connected:
                self.config["last_port"] = port
                save_config(config_path(), self.config)
        elif kind == "state":
            game, anc = data
            if game is not None:
                self._paint_game(game)
            if anc:
                self._paint_anc(anc)
        elif kind == "battery":
            left, right, case, charging_left, charging_right, charging_case = data
            for key, value in zip(("left", "right", "case"), (left, right, case)):
                self.battery_labels[key]["text"] = "--" if value is None else str(value)
            for key, charging in zip(
                ("left", "right", "case"), (charging_left, charging_right, charging_case)
            ):
                self.charging[key] = charging
                self.battery_dots[key]["text"] = "•" if charging else ""
        elif kind == "ports":
            (ports,) = data
            self._apply_ports(ports, self._ports_initial)
        elif kind == "result":
            action, ok, detail = data
            if not ok:
                self.hint["text"] = f"{detail} not confirmed"
                if action == "GAME_MODE":
                    self._paint_game(not self.game_on)
            else:
                self.hint["text"] = " "

    def _paint_game(self, enabled: bool) -> None:
        self.game_on = enabled
        self.game_btn.configure(
            text="ON" if enabled else "OFF",
            fg=FG if enabled else MUTED,
            bg=RED if enabled else BG,
        )

    def _paint_anc(self, active_key: str) -> None:
        for key, button in self.anc_buttons.items():
            if key == active_key:
                button.configure(bg=FG, fg=BG)
            else:
                button.configure(bg=BG, fg=FG)

    def _on_close(self) -> None:
        save_config(config_path(), self.config)
        self.core.close()
        self.destroy()


if __name__ == "__main__":
    App().mainloop()
