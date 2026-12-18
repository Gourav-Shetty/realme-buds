"""Minimal Realme Buds T200x PC controller - Nothing-style UI.

Connection, game mode, noise cancelling / transparency / normal, and battery
for both earbuds and the case. Uses t200x_core.py for all protocol work.

Run: python t200x_min.py
"""

import collections
import ctypes
import os
import queue
import sys
import threading
import time
import tkinter as tk
from datetime import datetime

from t200x_config import config_path, load_config, save_config
from t200x_core import (
    ANC_MODES,
    APP_VERSION,
    BudsController,
    format_port_label,
    get_available_ports,
    pick_default_port,
)
from t200x_reconnect import retry_delays
from t200x_tray import TrayIcon

# Nothing-style tokens: pure black, white type, red accent, one gray.
BG = "#000000"
FG = "#FFFFFF"
MUTED = "#8A8A8A"
LINE = "#2A2A2A"
RED = "#D71921"

# Only these log levels get their own colour; INFO/WARN stay plain white.
LOG_TAGS = ("TX", "RX", "ERROR", "SUCCESS")
LOG_FONT = ("Consolas", 8)

ANC_BUTTONS = [
    ("Noise cancelling", "noise_cancelling"),
    ("Transparency", "transparency"),
    ("Normal", "normal"),
]

# Balloon wording for the low-battery alert, one name per battery label.
BATTERY_NAMES = {"left": "Left earbud", "right": "Right earbud", "case": "Case"}

# Auto-reconnect gives up once the buds have had this long to show up.
RECONNECT_BUDGET = 60.0

# A command that never reports back must not leave the controls disabled.
BUSY_TIMEOUT_MS = 6000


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

        icon = os.path.join(bundle_dir(), "app_icon.ico")
        if os.path.exists(icon):
            try:
                self.iconbitmap(icon)
            except Exception:
                pass

        self.core = BudsController()
        self.events: queue.Queue = queue.Queue()
        self.ports: list[dict] = []
        self._ports_initial = False
        self.connected = False
        self.busy = False
        self.game_on = False
        self.config = load_config(config_path())
        self.log_expanded = bool(self.config.get("show_logs"))
        self.log_lines: collections.deque = collections.deque(maxlen=200)
        # Auto-reconnect and low-battery alert state, owned by the UI thread.
        self._reconnecting = False
        self._reconnect_after_id: str | None = None
        self._reconnect_start = 0.0
        self._reconnect_delays = retry_delays()
        self._low_battery_armed = {"left": True, "right": True, "case": True}
        self._quitting = False
        self._busy_watchdog_id: str | None = None

        self.core.on_connection_change = lambda c, p, e: self.events.put(("conn", c, p, e))
        self.core.on_state_change = lambda g, a: self.events.put(("state", g, a))
        self.core.on_battery_change = lambda l, r, c, cl, cr, cc: self.events.put(("battery", l, r, c, cl, cr, cc))
        self.core.on_command_result = lambda a, ok, d: self.events.put(("result", a, ok, d))
        self.core.on_packet_log = lambda level, msg, raw: self.events.put(("log", level, msg))

        self.tray = TrayIcon(
            on_show=lambda: self.events.put(("tray", "show")),
            on_reconnect=lambda: self.events.put(("tray", "reconnect")),
            on_quit=lambda: self.events.put(("tray", "quit")),
        )
        self.tray.start()

        self._build()
        self._refresh_ports(initial=True)
        self.after(100, self._poll_events)
        self.protocol("WM_DELETE_WINDOW", self._on_close)
        if self.config.get("auto_connect"):
            self._start_reconnect()

    # ---------------------------------------------------------------- widgets
    def _caption(self, parent: tk.Widget, text: str) -> tk.Label:
        return tk.Label(parent, text=text.upper(), bg=BG, fg=MUTED, font=("Segoe UI", 9))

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
            bg=FG, fg=BG, activebackground=LINE, activeforeground=FG, bd=0,
            padx=14, pady=4, font=("Segoe UI", 9, "bold"),
            disabledforeground=MUTED,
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
            dot = tk.Label(caption_row, text="", bg=BG, fg=RED, font=("Segoe UI", 9))
            dot.grid(row=0, column=1, padx=(4, 0))
            self.battery_dots[key] = dot
        self.battery_btn = tk.Button(
            battery, text="↻", command=self._refresh_battery,
            bg=BG, fg=MUTED, activebackground=LINE, activeforeground=FG, bd=0,
            font=("Segoe UI", 12), padx=8, disabledforeground=MUTED,
        )
        self.battery_btn.grid(row=0, column=7, padx=(18, 0))

        self._divider()

        # -------------------------------------------------------- noise control
        self._caption(self.root_frame, "Noise control").grid(row=4, column=0, sticky="w", pady=(14, 6))
        noise = tk.Frame(self.root_frame, bg=BG)
        noise.grid(row=5, column=0, sticky="w")
        self.anc_buttons: dict[str, tk.Button] = {}
        for i, (label, key) in enumerate(ANC_BUTTONS):
            button = tk.Button(
                noise, text=label.upper(), command=lambda k=key: self._send_anc(k),
                bg=BG, fg=FG, activebackground=LINE, activeforeground=FG, bd=1,
                relief="solid", highlightthickness=0, padx=14, pady=7,
                font=("Segoe UI", 9, "bold"), disabledforeground=MUTED,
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
            font=("Segoe UI", 9, "bold"), disabledforeground=MUTED,
        )
        self.game_btn.configure(highlightbackground=LINE)
        self.game_btn.grid(row=0, column=1, sticky="e")
        game.grid_columnconfigure(1, weight=1)

        # ------------------------------------------------- status + activity log
        status_row = tk.Frame(self.root_frame, bg=BG)
        status_row.grid(row=8, column=0, sticky="ew", pady=(14, 0))
        status_row.grid_columnconfigure(0, weight=1)
        self.status = tk.Label(
            status_row, text="Ready", bg=BG, fg=MUTED, anchor="w",
            font=("Segoe UI", 9),
        )
        self.status.grid(row=0, column=0, sticky="w")
        tk.Label(
            status_row, text=f"v{APP_VERSION}", bg=BG, fg=MUTED,
            font=("Segoe UI", 9),
        ).grid(row=0, column=1, sticky="e")

        self.log_toggle = tk.Button(
            self.root_frame, text="ACTIVITY LOG ▾", command=self._toggle_log,
            bg=BG, fg=MUTED, activebackground=LINE, activeforeground=FG, bd=0,
            font=("Segoe UI", 9), padx=0, pady=0, anchor="w",
        )
        self.log_toggle.grid(row=9, column=0, sticky="w", pady=(14, 0))

        self.log_frame = tk.Frame(self.root_frame, bg=BG)
        self.log_frame.grid(row=10, column=0, sticky="ew", pady=(8, 0))
        self.log_frame.grid_columnconfigure(0, weight=1)

        self.log_text = tk.Text(
            self.log_frame, height=8, width=1, bg=BG, fg=FG, bd=0,
            highlightthickness=0, font=LOG_FONT, state="disabled",
            padx=0, pady=0,
        )
        self.log_text.grid(row=0, column=0, sticky="ew")
        self.log_text.tag_configure("TX", foreground=MUTED)
        self.log_text.tag_configure("RX", foreground=FG)
        self.log_text.tag_configure("ERROR", foreground=RED)
        self.log_text.tag_configure("SUCCESS", foreground=FG, font=("Consolas", 8, "bold"))

        self.log_clear = tk.Button(
            self.log_frame, text="CLEAR", command=self._clear_log,
            bg=BG, fg=MUTED, activebackground=LINE, activeforeground=FG, bd=0,
            font=("Segoe UI", 9), padx=0, pady=0,
        )
        self.log_clear.grid(row=1, column=0, sticky="e", pady=(8, 0))

        self._apply_log_visibility()
        self._sync_controls()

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
            self._set_last_action("No COM ports found - pair the buds first.", ok=False)

    def _selected_port(self) -> str:
        label = self.port_var.get()
        for port in self.ports:
            if format_port_label(port) == label:
                return port["device"]
        return ""

    def _set_busy(self, busy: bool) -> None:
        """Flag a command in flight so every device control is disabled.

        A watchdog re-enables the controls if the worker never reports back
        (for example when it swallows an unexpected exception).
        """
        self.busy = busy
        if self._busy_watchdog_id is not None:
            self.after_cancel(self._busy_watchdog_id)
            self._busy_watchdog_id = None
        if busy:
            self._busy_watchdog_id = self.after(BUSY_TIMEOUT_MS, self._busy_timeout)
        self._sync_controls()

    def _busy_timeout(self) -> None:
        """No result arrived in time: drop busy instead of locking the UI."""
        self._busy_watchdog_id = None
        if not self.busy:
            return
        self.busy = False
        self._sync_controls()
        self._set_last_action("No response from the buds - controls re-enabled", ok=False)

    def _sync_controls(self) -> None:
        """Device controls are live only while connected and idle; connect stays usable."""
        live = self.connected and not self.busy
        for button in (*self.anc_buttons.values(), self.game_btn, self.battery_btn):
            button.configure(state="normal" if live else "disabled")
        self.connect_btn.configure(state="disabled" if self.busy else "normal")
        for label in self.battery_labels.values():
            label.configure(fg=FG if self.connected else MUTED)

    def _set_last_action(self, text: str, ok: bool = True) -> None:
        """Show the last action under the controls, stamped and coloured by outcome."""
        stamp = datetime.now().strftime("%H:%M:%S")
        self.status.configure(text=f"{stamp}  {text}", fg=MUTED if ok else RED)

    def _save_config(self) -> None:
        """Persist settings; a failure is surfaced but never breaks the caller."""
        path = config_path()
        try:
            save_config(path, self.config)
        except Exception as exc:
            self._set_last_action(f"Could not save settings to {path}: {exc}", ok=False)

    def _append_log(self, level: str, message: str) -> None:
        """Append one core log line and keep the widget at the deque's 200-line cap."""
        self.log_lines.append((level, message))
        self.log_text.configure(state="normal")
        self.log_text.insert("end", message + "\n", *((level,) if level in LOG_TAGS else ()))
        line_count = int(self.log_text.index("end-1c").split(".")[0])
        if line_count - 1 > self.log_lines.maxlen:
            self.log_text.delete("1.0", f"{line_count - self.log_lines.maxlen}.0")
        self.log_text.configure(state="disabled")
        self.log_text.see("end")

    def _clear_log(self) -> None:
        self.log_lines.clear()
        self.log_text.configure(state="normal")
        self.log_text.delete("1.0", "end")
        self.log_text.configure(state="disabled")

    def _toggle_log(self) -> None:
        self.log_expanded = not self.log_expanded
        self._apply_log_visibility()
        self.config["show_logs"] = self.log_expanded
        self._save_config()

    def _apply_log_visibility(self) -> None:
        if self.log_expanded:
            self.log_frame.grid()
            self.log_toggle.configure(text="ACTIVITY LOG ▴")
        else:
            self.log_frame.grid_remove()
            self.log_toggle.configure(text="ACTIVITY LOG ▾")

    def _toggle_connection(self) -> None:
        if self.busy:
            return
        self._stop_reconnect()  # a manual connect/disconnect wins over auto-retry
        if self.connected:
            self._set_busy(True)
            self.core.disconnect()
        else:
            port = self._selected_port()
            if port:
                self._set_busy(True)
                self._set_last_action(f"Connecting to {port}...")
                self.core.connect(port)
            else:
                self._set_last_action("Select a COM port first.", ok=False)

    # --------------------------------------------------------------- reconnect
    def _start_reconnect(self) -> None:
        """Retry the connection for up to 60 s with a 5 s -> 30 s backoff."""
        if self.connected or self._reconnecting:
            return
        self._reconnecting = True
        self._reconnect_start = time.time()
        self._reconnect_delays = retry_delays()
        self._set_last_action("Waiting for the buds...")
        self._schedule_reconnect()

    def _schedule_reconnect(self) -> None:
        delay = next(self._reconnect_delays)
        self._reconnect_after_id = self.after(int(delay * 1000), self._reconnect_tick)

    def _stop_reconnect(self) -> None:
        self._reconnecting = False
        if self._reconnect_after_id is not None:
            self.after_cancel(self._reconnect_after_id)
            self._reconnect_after_id = None

    def _reconnect_tick(self) -> None:
        """One retry: rescan, connect if a port is there, give up after 60 s."""
        self._reconnect_after_id = None
        if not self._reconnecting or self.connected:
            return
        # Scan synchronously so the attempt sees the list just read; this runs
        # at most a handful of times during one bounded reconnect.
        self._apply_ports(get_available_ports())
        port = self._selected_port()
        if port and not self.busy:
            self._set_busy(True)
            self._set_last_action(f"Reconnecting to {port}...")
            self.core.connect(port)
            return  # the connection event decides what happens next
        self._reconnect_after_attempt()

    def _reconnect_after_attempt(self) -> None:
        """Give up once the budget is spent (checked after the attempt), else retry."""
        if time.time() - self._reconnect_start > RECONNECT_BUDGET:
            self._stop_reconnect()
            self._set_last_action("Could not reconnect - is the buds case open?", ok=False)
            self.tray.notify("realme buds", "Could not reconnect - is the buds case open?")
            return
        self._schedule_reconnect()

    def _send_anc(self, key: str) -> None:
        if self.busy or not self.connected:
            return
        self._set_busy(True)
        self.core.set_anc(key)

    def _toggle_game(self) -> None:
        if self.busy or not self.connected:
            return
        enabled = not self.game_on
        self._set_busy(True)
        self.core.set_game_mode(enabled)
        self._paint_game(enabled)  # optimistic; the result event reverts on failure

    def _refresh_battery(self) -> None:
        if self.busy or not self.connected:
            return
        self.core.query_battery()
        self._set_last_action("Battery refresh requested")

    def _poll_events(self) -> None:
        try:
            while not self._quitting:
                try:
                    item = self.events.get_nowait()
                except queue.Empty:
                    break
                try:
                    self._handle(*item)
                except Exception as exc:
                    # One bad event must not stop every later one.
                    self._set_last_action(f"UI error: {exc}", ok=False)
        finally:
            if not self._quitting:
                self.after(100, self._poll_events)

    def _handle(self, kind: str, *data) -> None:
        if kind == "conn":
            connected, port, error = data
            self.connected = connected
            self._set_busy(False)
            self.connect_btn["text"] = "DISCONNECT" if connected else "CONNECT"
            if error:
                self._set_last_action(f"Connection failed: {error}", ok=False)
                if self._reconnecting:
                    self._reconnect_after_attempt()
            elif connected:
                self._set_last_action(f"Connected to {port}")
                self.config["last_port"] = port
                self._save_config()
                if self._reconnecting:
                    self._stop_reconnect()
                    self.tray.notify("realme buds", "Reconnected")
            else:
                self._set_last_action(f"Disconnected from {port}")
            if not connected:
                # Unknown again: nothing is confirmed until the buds say so.
                self._reset_state_visuals()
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
                self._check_low_battery(key, value)
            for key, charging in zip(
                ("left", "right", "case"), (charging_left, charging_right, charging_case)
            ):
                self.charging[key] = charging
                self.battery_dots[key]["text"] = "•" if charging else ""
        elif kind == "tray":
            (action,) = data
            if action == "show":
                self._show_window()
            elif action == "reconnect":
                self._start_reconnect()
            elif action == "quit":
                self._quit()
        elif kind == "ports":
            (ports,) = data
            self._apply_ports(ports, self._ports_initial)
        elif kind == "log":
            level, message = data
            self._append_log(level, message)
        elif kind == "result":
            action, ok, detail = data
            self._set_busy(False)
            if ok:
                self._set_last_action(detail)
            else:
                self._set_last_action(f"{detail} not confirmed", ok=False)
                if action == "GAME_MODE":
                    self._paint_game(not self.game_on)  # undo the optimistic flip

    def _paint_game(self, enabled: bool) -> None:
        self.game_on = enabled
        self.game_btn.configure(
            text="ON" if enabled else "OFF",
            fg=FG if enabled else MUTED,
            bg=RED if enabled else BG,
        )

    def _check_low_battery(self, key: str, value: int | None) -> None:
        """One balloon per device on crossing below 20%; re-arm at 25%."""
        if value is None:
            return
        if value < 20 and self._low_battery_armed[key]:
            self._low_battery_armed[key] = False
            self.tray.notify("realme buds", f"{BATTERY_NAMES[key]} at {value}%")
        elif value >= 25:
            self._low_battery_armed[key] = True

    def _paint_anc(self, active_key: str) -> None:
        for key, button in self.anc_buttons.items():
            if key == active_key:
                button.configure(bg=FG, fg=BG)
            else:
                button.configure(bg=BG, fg=FG)

    def _reset_state_visuals(self) -> None:
        """Back to neutral/unknown: no ANC highlight, game mode off and muted."""
        self._paint_game(False)
        for button in self.anc_buttons.values():
            button.configure(bg=BG, fg=FG)

    def _show_window(self) -> None:
        self.deiconify()
        self.lift()

    def _on_close(self) -> None:
        # Withdrawing is only safe when the tray icon exists to bring us back.
        if self.config.get("close_to_tray") and self.tray.is_active:
            self.withdraw()
            return
        self._quit()

    def _quit(self) -> None:
        self._quitting = True
        self._stop_reconnect()
        if self._busy_watchdog_id is not None:
            self.after_cancel(self._busy_watchdog_id)
            self._busy_watchdog_id = None
        self._save_config()
        self.tray.stop()
        self.core.close()
        self.destroy()


if __name__ == "__main__":
    App().mainloop()
