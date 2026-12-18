# Super Good realme Buds Controller Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make both apps fast, polished, and feature-synced: shared feature contract, measured performance work, polished Nothing-style UI, four QoL features, protocol tests on both sides, and a full 1.4.0 release.

**Architecture:** Windows is a tkinter app (`t200x_min.py`) over a worker-thread protocol core (`t200x_core.py`); Android is Kotlin/Compose over an RFCOMM controller (`BluetoothController.kt`) with a shared protocol codec (`RealmeProtocol.kt`). Both speak the same OPPOv1/Realme TL wire protocol; changes are mirrored conceptually in each codebase.

**Tech Stack:** Python 3.10+ (tkinter, pyserial, pystray, pytest), Kotlin 2.3 + Jetpack Compose (Material3, coroutines), Gradle 9.1, JDK 17.

**Spec:** `docs/superpowers/specs/2026-12-18-super-good-controller-design.md`

## Global Constraints

- Version 1.4.0 in both apps; release artifacts rebuilt and committed at the end.
- One design language: `#000000` bg, `#FFFFFF` type, `#D71921` red, `#8A8A8A` muted, `#2A2A2A` lines; Doto where legible.
- Wire protocol must not change: same commands, payloads, and transfer-id rule (current id sent, `(id+1) & 0xFF` after every write attempt).
- ANC Alternate (0x04) stays CLI-only.
- Windows: portable exe, Windows 10/11, no new runtime deps beyond `pystray` and `pytest` (tests).
- Android: minSdk 24, targetSdk 36, JDK 17 toolchain, no background service - QoL is foreground-only.
- Battery poll cadence ~8 s, deferred behind user commands.
- Read files before editing; keep the repo's existing style and comment density.
- All shell commands are PowerShell, run from `C:\Realme T200x` unless stated otherwise.

## Review Focus

Inputs or conditions the spec implies but that are easy to get wrong; each is pinned by a test or verification step in the owning task:

1. Buds asleep / COM port or RFCOMM link vanishing mid-command - the app must return to disconnected with a message, never hang or crash (Tasks 2, 9).
2. Transfer id wrapping 255 -> 0 - response matching must still find the right frame (Tasks 2, 8).
3. Two frames in one read (battery notification arriving with a command ack) - the matcher picks the ack and the battery still parses (Tasks 2, 8).
4. Partial battery frame (one device only) - other devices keep their last good values, charging flags never leak between devices (Tasks 3, 8).
5. Corrupt `config.json` / permission revoked at runtime - defaults load, an error surfaces with a settings path, no crash (Tasks 1, 11).

---

# Phase A - Windows app

### Task 1: Config persistence

**Files:**
- Create: `t200x_config.py`, `tests/test_config.py`
- Modify: `t200x_min.py`, `requirements.txt`

**Interfaces:**
- Produces: `DEFAULT_CONFIG: dict` = `{"last_port": "", "auto_connect": False, "show_logs": False, "close_to_tray": False}`; `config_path() -> str` (next to the exe/script, not `_MEIPASS`); `load_config(path: str) -> dict`; `save_config(path: str, config: dict) -> None` (atomic write).

- [ ] **Step 1: Write the failing tests** in `tests/test_config.py`

```python
import json
from t200x_config import DEFAULT_CONFIG, load_config, save_config


def test_load_missing_file_returns_defaults(tmp_path):
    assert load_config(str(tmp_path / "config.json")) == DEFAULT_CONFIG


def test_round_trip(tmp_path):
    path = str(tmp_path / "config.json")
    save_config(path, {**DEFAULT_CONFIG, "last_port": "COM4", "auto_connect": True})
    cfg = load_config(path)
    assert cfg["last_port"] == "COM4"
    assert cfg["auto_connect"] is True


def test_corrupt_file_returns_defaults(tmp_path):
    path = tmp_path / "config.json"
    path.write_text("{not json")
    assert load_config(str(path)) == DEFAULT_CONFIG


def test_partial_file_fills_defaults_and_keeps_unknown_keys(tmp_path):
    path = tmp_path / "config.json"
    path.write_text(json.dumps({"last_port": "COM7", "future_key": 1}))
    cfg = load_config(str(path))
    assert cfg["last_port"] == "COM7"
    assert cfg["future_key"] == 1
    assert cfg["auto_connect"] == DEFAULT_CONFIG["auto_connect"]
```

- [ ] **Step 2: Run to verify it fails**

Run: `python -m pytest tests/test_config.py -v`
Expected: FAIL - `ModuleNotFoundError: No module named 't200x_config'`
(If pytest is missing: `pip install pytest` - it is added to `requirements.txt` under a `# Tests` comment in Step 6.)

- [ ] **Step 3: Implement `t200x_config.py`**

`config_path()` returns `config.json` beside `sys.executable` when frozen, else beside the script. `load_config` = `dict(DEFAULT_CONFIG)` updated with parsed JSON on success, defaults on any exception. `save_config` writes to a temp file in the same directory then `os.replace`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `python -m pytest tests/test_config.py -v` - Expected: 4 passed

- [ ] **Step 5: Wire into `t200x_min.py`**

In `App.__init__`: `self.config = load_config(config_path())`. In `_refresh_ports`: `preferred = pick_default_port(self.ports, self.config.get("last_port", ""))`. After a successful connect (in the `conn` handler when connected): set `self.config["last_port"] = port` and `save_config(...)`. In `_on_close`: `save_config(config_path(), self.config)` before `destroy()`.
Manual check: run `python t200x_min.py`, connect, close, confirm `config.json` keeps the port.

- [ ] **Step 6: Add pytest to `requirements.txt` and commit**

Add under a `# Tests` comment: `pytest`.

```bash
git add t200x_config.py tests/test_config.py t200x_min.py requirements.txt
git commit -m "add persistent config for the Windows app"
```

### Task 2: Response matching in the Windows core

**Files:**
- Modify: `t200x_core.py`
- Test: `tests/test_protocol.py`

**Interfaces:**
- Consumes: `encode_length`, `wrap_oppo_v1`, `make_packet` (existing).
- Produces: `parse_tl_frames(data: bytes) -> List[Tuple[int, int, bytes]]` (command, transfer_id, payload); `find_response(data: bytes, command: int, transfer_id: int) -> Optional[bytes]` (payload of the matching frame).

- [ ] **Step 1: Write the failing tests** in `tests/test_protocol.py`

```python
from t200x_core import find_response, make_packet, parse_tl_frames


def test_parses_single_frame():
    pkt = make_packet(0x8106, 7, b"\x00\x01\x08")
    assert parse_tl_frames(pkt) == [(0x8106, 7, b"\x00\x01\x08")]


def test_matches_command_and_transfer_id():
    pkt = make_packet(0x8106, 7, b"\x00")
    assert find_response(pkt, 0x8106, 7) == b"\x00"
    assert find_response(pkt, 0x8106, 8) is None
    assert find_response(pkt, 0x0106, 7) is None


def test_finds_frame_after_noise_and_before_another_frame():
    other = make_packet(0x8103, 5, b"\x01")
    wanted = make_packet(0x8106, 7, b"\x00")
    assert find_response(other + wanted, 0x8106, 7) == b"\x00"


def test_transfer_id_wraps_around():
    pkt = make_packet(0x8106, 0, b"\x02")  # id after 255 wraps to 0
    assert find_response(pkt, 0x8106, 0) == b"\x02"


def test_truncated_frame_is_ignored():
    pkt = make_packet(0x8106, 7, b"\x00")[:-1]
    assert parse_tl_frames(pkt) == []
```

- [ ] **Step 2: Run to verify it fails**

Run: `python -m pytest tests/test_protocol.py -v` - Expected: FAIL, `ImportError` for `find_response`.

- [ ] **Step 3: Implement in `t200x_core.py`**

`parse_tl_frames`: scan for `0xAA`, decode the varint length, require flags byte `0x00`, inner starts at `i + 1 + len(varint) + 2`, bounds-check the 5-byte TL header and payload length, append `(command LE, transfer_id, payload)`. `find_response`: first frame whose command and transfer id match.

- [ ] **Step 4: Run tests to verify they pass**

Run: `python -m pytest tests/test_protocol.py -v` - Expected: 5 passed

- [ ] **Step 5: Use it in `_send_tl_command`**

Replace the blind read with a bounded loop: `expected = command | 0x8000`, `tid = self._transfer_id` captured before the write, and keep reading (reusing `_read_response` with the remaining time) until `find_response(data, expected, tid)` is not None or the 1.5 s deadline expires. Any battery frame seen along the way is still parsed via `_parse_battery_packet`. Same expected-id check for the battery query (`0x8106`, the seq actually sent). Log `WARN [desc] response did not match request` on timeout.

- [ ] **Step 6: Verify on hardware**

With the buds connected: `python t200x_min.py`, toggle game mode and each noise mode; each must report confirmed. Run the full suite: `python -m pytest tests/ -v`.

- [ ] **Step 7: Commit**

```bash
git add t200x_core.py tests/test_protocol.py
git commit -m "match protocol responses to their requests"
```

### Task 3: Battery semantics

**Files:**
- Modify: `t200x_core.py`, `t200x_min.py`
- Test: `tests/test_protocol.py` (append)

**Interfaces:**
- Consumes: `parse_tl_frames` (Task 2).
- Produces: `@dataclass class BatteryStatus: left: Optional[int]; right: Optional[int]; case: Optional[int]; charging_left: bool = False; charging_right: bool = False; charging_case: bool = False`; `parse_battery(data: bytes) -> Optional[BatteryStatus]`; `merge_battery(current: Optional[BatteryStatus], update: BatteryStatus) -> BatteryStatus`.

- [ ] **Step 1: Write the failing tests** (append to `tests/test_protocol.py`)

```python
from t200x_core import BatteryStatus, merge_battery, parse_battery


def _battery_frame(entries, status=0):
    payload = bytes([status, len(entries)]) + b"".join(bytes([d, p]) for d, p in entries)
    inner = (0x0106).to_bytes(2, "little") + b"\x05" + len(payload).to_bytes(2, "little") + payload
    return bytes([0xAA, len(inner) + 2, 0x00, 0x00]) + inner


def test_parse_charging_bit_and_zero_percent():
    st = parse_battery(_battery_frame([(1, 0xD5), (2, 10), (3, 0)]))
    assert (st.left, st.charging_left) == (85, True)
    assert (st.right, st.charging_right) == (10, False)
    assert (st.case, st.charging_case) == (0, False)  # 0% is a real value


def test_parse_ignores_implausible_device():
    st = parse_battery(_battery_frame([(1, 0xFF), (2, 42)]))  # 0x7F == 127 > 100
    assert st.left is None and st.right == 42


def test_merge_keeps_last_good_values_and_flags():
    old = BatteryStatus(80, 70, 50, False, False, True)
    new = merge_battery(old, BatteryStatus(None, 65, None, False, False, False))
    assert (new.left, new.right, new.case) == (80, 65, 50)
    assert new.charging_case is True  # not reported -> flag kept


def test_merge_from_empty():
    new = merge_battery(None, BatteryStatus(None, None, 33, False, False, False))
    assert (new.left, new.right, new.case) == (None, None, 33)
```

- [ ] **Step 2: Run to verify it fails**

Run: `python -m pytest tests/test_protocol.py -v` - Expected: FAIL, `ImportError` for `BatteryStatus`.

- [ ] **Step 3: Implement in `t200x_core.py`**

`parse_battery`: same scan as today, but return per-device values with `pct <= 100` kept and the charging bit (`raw & 0x80`) recorded per device. `merge_battery`: for each device, take the update's value/flag when present, else keep the current one. `_parse_battery_packet` becomes: parse, merge into `self._battery_status`, store the three legacy `_battery_*` fields for the properties, emit `on_battery_change` with the merged values.

- [ ] **Step 4: Run tests to verify they pass**

Run: `python -m pytest tests/test_protocol.py -v` - Expected: all passed

- [ ] **Step 5: Surface charging in the UI**

In `t200x_min.py`, keep the battery fields in `self.charging = {"left": False, "right": False, "case": False}` from the `battery` event (extend the event tuple to carry the three flags). Caption text becomes `"LEFT •"` with the dot in red when charging (the dot renders in the caption's Segoe UI font; Doto may lack the glyph).

- [ ] **Step 6: Verify on hardware and commit**

Run `python t200x_min.py` with the buds connected; the case usually reports while charging - its caption shows the red dot, values do not flicker to `--` when a partial frame arrives.

```bash
git add t200x_core.py t200x_min.py tests/test_protocol.py
git commit -m "per-device battery merge with charging flags"
```

### Task 4: Startup and latency

**Files:**
- Modify: `t200x_min.py`, `t200x_core.py`
- Create: `docs/superpowers/measurements.md`

**Interfaces:**
- Consumes: existing core worker.
- Produces: `_refresh_ports` posts a `("ports", ports)` event; `_handle` gains a `"ports"` branch; core `_do_connect` drains with a quiet-window loop.

- [ ] **Step 1: Record the baseline**

Run (PowerShell), from `C:\Realme T200x`:

```powershell
python -c "import time; from t200x_core import get_available_ports; t=time.time(); get_available_ports(); print(f'port scan: {(time.time()-t)*1000:.0f} ms')"
```

Create `docs/superpowers/measurements.md` with a `## Baseline (2026-12-18)` section and paste the port-scan number: it runs on the Tk main thread today, so it is the startup cost that matters.

- [ ] **Step 2: Move port enumeration off the UI thread**

In `t200x_min.py`: `_refresh_ports` spawns `threading.Thread(target=_scan, daemon=True)` where `_scan` calls `get_available_ports()` and puts `("ports", ports)` on `self.events`. The `"ports"` branch of `_handle` rebuilds the option menu exactly as `_refresh_ports` does today (move that code into `_apply_ports(self, ports, initial)`), using the preferred port from config.

- [ ] **Step 3: Shorten the connect drain in `t200x_core.py`**

Replace `time.sleep(0.6)` + drain in `_do_connect` with a quiet-window loop, max 0.8 s total:

```python
deadline = time.time() + 0.8
last_data = time.time()
while time.time() < deadline:
    chunk = ser.read(4096)
    now = time.time()
    if chunk:
        last_data = now
    elif now - last_data >= 0.15:
        break
```

- [ ] **Step 4: Measure again**

Re-run the port-scan command (the app no longer blocks on it) and time connect-to-confirmed with the buds. Append an `## After (2026-12-18)` section to `measurements.md`.

- [ ] **Step 5: Manual verification**

Launch the app: the window appears immediately even with many COM ports; connect still works.

- [ ] **Step 6: Commit**

```bash
git add t200x_min.py t200x_core.py docs/superpowers/measurements.md
git commit -m "non-blocking port scan and faster connect drain"
```

### Task 5: UI polish and activity log (Windows)

**Files:**
- Modify: `t200x_min.py`

**Interfaces:**
- Consumes: `BudsController.on_packet_log`; config `show_logs` (Task 1).
- Produces: `_set_busy(self, busy: bool) -> None`; `_append_log(self, level: str, message: str) -> None` with `self.log_lines: collections.deque = collections.deque(maxlen=200)`; `_set_last_action(self, text: str, ok: bool = True) -> None`.

- [ ] **Step 1: Wire the packet log**

`self.core.on_packet_log = lambda level, msg, raw: self.events.put(("log", level, msg))`. In `_handle`, `"log"` appends to the Text widget (tags by level: TX muted, RX white, ERROR red, SUCCESS white bold) and trims to 200 lines.

- [ ] **Step 2: Build the collapsible log panel**

A `ACTIVITY LOG ▾` toggle button under the hint line; a disabled `tk.Text` (height 8, bg BG, fg FG, no border) shown/hidden by `self.log_expanded` (persisted as `show_logs`). `CLEAR` button empties it.

- [ ] **Step 3: Busy and disabled states**

`_set_busy(True)` disables all ANC buttons, the game button, battery refresh and connect button while a command is in flight; the `result` event calls `_set_busy(False)`. While disconnected, ANC/game/battery controls render muted and disabled (except connect). Status line under the controls shows the last action with `datetime.now().strftime("%H:%M:%S")`.

- [ ] **Step 4: Spacing, type and affordances**

Captions 9pt; ANC buttons `padx=14, pady=7`; consistent 8/14/20 vertical rhythm; hover color on every button (`activebackground=LINE`); `self.iconbitmap` with `app_icon.ico` guarded by `os.path.exists`.

- [ ] **Step 5: Manual verification**

Launch with the buds: every control shows correct enabled/disabled state, log fills with TX/RX while toggling modes, timestamps update, no layout jumping.

- [ ] **Step 6: Commit**

```bash
git add t200x_min.py
git commit -m "polish Windows UI: busy states, activity log, status line"
```

### Task 6: Tray, notifications, and auto-reconnect (Windows)

**Files:**
- Create: `t200x_tray.py`, `t200x_reconnect.py`, `tests/test_reconnect.py`
- Modify: `t200x_min.py`, `requirements.txt`

**Interfaces:**
- Produces: `class TrayIcon: __init__(self, on_show: Callable[[], None], on_reconnect: Callable[[], None], on_quit: Callable[[], None]); start(self) -> None; stop(self) -> None; notify(self, title: str, message: str) -> None`
- Produces: `retry_delays() -> Iterator[float]` yielding `5, 10, 20, 30, 30, ...`; consumers stop after 60 s elapsed.

- [ ] **Step 1: Write the failing test** in `tests/test_reconnect.py`

```python
from itertools import islice
from t200x_reconnect import retry_delays


def test_backoff_doubles_from_5s_and_caps_at_30s():
    assert list(islice(retry_delays(), 5)) == [5, 10, 20, 30, 30]
```

- [ ] **Step 2: Run to verify it fails**

Run: `python -m pytest tests/test_reconnect.py -v` - Expected: FAIL, `ModuleNotFoundError`.

- [ ] **Step 3: Implement `t200x_reconnect.py`**

Generator: `delay = 5.0; while True: yield delay; delay = min(delay * 2, 30.0)`.

- [ ] **Step 4: Run test to verify it passes**

Run: `python -m pytest tests/test_reconnect.py -v` - Expected: 1 passed

- [ ] **Step 5: Implement `t200x_tray.py` with pystray**

Add `pystray` to `requirements.txt`. `TrayIcon` runs the pystray icon on its own thread (`icon.run_detached()`), menu items Show / Reconnect / Quit, image from `app_icon.png` (32x32 via Pillow), `notify` uses the icon's `notify` (Windows balloon) guarded by try/except.

- [ ] **Step 6: Auto-reconnect state machine in `t200x_min.py`**

`_start_reconnect()`: record `self._reconnect_start = time.time()`; consume `retry_delays()` on a timer: each tick calls `_refresh_ports()` and attempts connect when a port is available; stop when connected, when `time.time() - start > 60`, or on manual connect/disconnect. On success `tray.notify("realme buds", "Reconnected")`; on give-up `tray.notify("realme buds", "Could not reconnect - is the buds case open?")`.
On launch: if `config["auto_connect"]`, call `_start_reconnect()`.

- [ ] **Step 7: Tray behavior and low-battery notification**

`WM_DELETE_WINDOW` hides to tray when `config["close_to_tray"]` else closes. Tray Quit stops the icon then closes. In the battery handler, notify once per device crossing below 20% (`"Left earbud at 15%"`), re-arm when the device reports >= 25%.

- [ ] **Step 8: Manual verification and commit**

With the buds: launch with auto-connect on and buds off - it retries with increasing delays and gives up after 60 s with a balloon. Open the case - it connects. Close to tray works; tray menu reconnects.

```bash
git add t200x_tray.py t200x_reconnect.py tests/test_reconnect.py t200x_min.py requirements.txt
git commit -m "tray icon, notifications and bounded auto-reconnect"
```

### Task 7: Retire the legacy GUI

**Files:**
- Delete: `t200x_gui.py`, `build_exe.py`, `Realme_Buds_T200x.spec`
- Modify: `requirements.txt`, `.gitignore`

- [ ] **Step 1: Delete the files**

```powershell
git rm t200x_gui.py build_exe.py Realme_Buds_T200x.spec
```

- [ ] **Step 2: Drop `customtkinter` from `requirements.txt` and fix the `.gitignore` PyInstaller comment**

The comment references `build_exe.py`; rewrite it to mention the tracked root exe only.

- [ ] **Step 3: Verify nothing else imports the deleted modules**

Run: `grep -rn "customtkinter\|build_exe\|t200x_gui" --include=*.py .`
Expected: no matches.
Run: `python -c "import t200x_min, t200x_core, t200x_controller, t200x_config, t200x_tray, t200x_reconnect"` and `python -m pytest tests/ -v` - all pass.

- [ ] **Step 4: Commit**

```bash
git add -A
git commit -m "retire the legacy customtkinter GUI"
```

# Phase B - Android app

All Android commands run from `C:\Realme T200x\android-app`:

```powershell
.\gradlew.bat testDebugUnitTest --no-daemon --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx1024m" "-Dkotlin.compiler.execution.strategy=in-process"
```

### Task 8: Controller lifecycle, response matching, battery merge

**Files:**
- Modify: `app/src/main/java/com/example/realmebuds/bluetooth/BluetoothController.kt`
- Modify: `app/src/main/java/com/example/realmebuds/protocol/RealmeProtocol.kt`
- Modify: `app/src/main/java/com/example/realmebuds/ui/main/MainScreenViewModel.kt`
- Test: `app/src/test/java/com/example/realmebuds/protocol/RealmeProtocolTest.kt` (append)

**Interfaces:**
- Produces: `RealmeProtocol.findResponse(data: ByteArray, command: Int, transferId: Int): ByteArray?`; `RealmeProtocol.BatteryState(left: Int?, right: Int?, case: Int?, chargingLeft: Boolean, chargingRight: Boolean, chargingCase: Boolean)` with `fun mergedWith(update: RealmeProtocol.BatteryStatus): BatteryState`; `BluetoothController.shutdown()`; `fun connect(address: String): Job`; charging flows `batteryChargingLeft/Right/Case: StateFlow<Boolean>`.

- [ ] **Step 1: Write the failing tests** (append to `RealmeProtocolTest.kt`)

```kotlin
@Test
fun findResponse_matchesCommandAndTransferId() {
    val pkt = RealmeProtocol.makePacket(0x8106, 7, byteArrayOf(0))
    assertArrayEquals(byteArrayOf(0), RealmeProtocol.findResponse(pkt, 0x8106, 7))
    assertNull(RealmeProtocol.findResponse(pkt, 0x8106, 8))
    assertNull(RealmeProtocol.findResponse(pkt, 0x0106, 7))
}

@Test
fun findResponse_findsFrameAfterNoiseAndWrapsId() {
    val other = RealmeProtocol.makePacket(0x8103, 5, byteArrayOf(1))
    val pkt = RealmeProtocol.makePacket(0x8106, 0, byteArrayOf(2))
    assertArrayEquals(byteArrayOf(2), RealmeProtocol.findResponse(other + pkt, 0x8106, 0))
}

@Test
fun batteryState_mergesPerDevice() {
    val old = RealmeProtocol.BatteryState(80, 70, 50, false, false, true)
    val new = old.mergedWith(RealmeProtocol.BatteryStatus(null, 65, null))
    assertEquals(80, new.left)
    assertEquals(65, new.right)
    assertEquals(50, new.case)
    assertEquals(true, new.chargingCase)
}
```

- [ ] **Step 2: Run to verify it fails**

Run: `.\gradlew.bat testDebugUnitTest` (command above) - Expected: FAIL to compile, `findResponse` unresolved.

- [ ] **Step 3: Implement in `RealmeProtocol.kt`**

`findResponse`: scan frames exactly like the Python `parse_tl_frames` (AA, varint length, `0x00` flags, TL header), return the payload of the frame with matching command and transfer id. `BatteryState.mergedWith`: per device, take the update's value when non-null else keep; take the charging flag only for devices present in the update.

- [ ] **Step 4: Run tests to verify they pass**

Expected: all tests pass (existing 20 + new 3).

- [ ] **Step 5: Wire the controller**

- `private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())`; `fun shutdown() { batteryPollJob?.cancel(); closeQuietly(socket); scope.cancel() }`; `MainScreenViewModel.onCleared` calls `bluetoothController.shutdown()`.
- `connect(address: String): Job = scope.launch { ... }` (return the job so callers can await it).
- `executeTransaction`: capture `val id = transferId`, build with `id`, pass `id` and `expected = command | 0x8000` to `sendPacketInternal`.
- `sendPacketInternal(packet, expectedCommand, expectedId)`: read until `findResponse(resp, expectedCommand, expectedId) != null` or timeout; every non-empty response is still offered to `parseBatteryResponse`; update battery flows through `BatteryState.mergedWith` (never null out unreported devices) and set the charging flows.
- The socket field is only read/written under `ioMutex`.

- [ ] **Step 6: Verify on the phone and commit**

Install the debug APK, connect to the buds, toggle game mode and ANC; each confirms. Then:

```bash
git add app/src/main/java/com/example/realmebuds app/src/test/java/com/example/realmebuds
git commit -m "match responses, merge battery state, own controller lifecycle"
```

### Task 9: Poll cadence, read strategy, disconnect safety

**Files:**
- Modify: `app/src/main/java/com/example/realmebuds/bluetooth/BluetoothController.kt`

**Interfaces:**
- Consumes: `executeTransaction` (Task 8).
- Produces: `private val pendingUserCommands = AtomicInteger(0)`; `readResponse` uses socket `soTimeout`; `disconnect()` closes the socket immediately.

- [ ] **Step 1: Set the socket read timeout**

After streams are published: `newSocket.soTimeout = 50`. `readResponse` drops `available()` polling: call `stream.read(buffer)` in a loop, catch `SocketTimeoutException` to check the idle/deadline conditions, keep the same timeout/idle semantics.

- [ ] **Step 2: Fixed poll cadence, deferred behind user commands**

`startBatteryPolling` loop: if `pendingUserCommands.get() > 0` -> `delay(250); continue`; else record `t0 = SystemClock.elapsedRealtime()`, query, then `delay((8_000 - (SystemClock.elapsedRealtime() - t0)).coerceAtLeast(0))`.
`setGameMode`/`setAncMode`: `pendingUserCommands.incrementAndGet()` before `scope.launch`, `finally { pendingUserCommands.decrementAndGet() }` inside the coroutine.

- [ ] **Step 3: Unblockable disconnect**

`fun disconnect()`: `closeQuietly(socket)` first (unblocks any wedged write/read), then `scope.launch { ioMutex.withLock { disconnectInternal(silent = false) } }`.

- [ ] **Step 4: Shorter connect drain**

Replace `delay(400)` + `drainStartupTraffic()` with a soTimeout-based drain: read until 100 ms quiet or 500 ms total, still under `ioMutex`.

- [ ] **Step 5: Verify on the phone and commit**

With the buds: rapid ANC taps keep the poll from delaying commands; disconnect during a command still returns to Disconnected.

```bash
git add app/src/main/java/com/example/realmebuds/bluetooth/BluetoothController.kt
git commit -m "poll cadence, socket read timeout, immediate disconnect"
```

### Task 10: Recomposition split and lazy lists

**Files:**
- Modify: `app/src/main/java/com/example/realmebuds/ui/main/MainScreen.kt`

**Interfaces:**
- Consumes: `batteryLeft/Right/Case`, `connectionState` flows.
- Produces: `@Composable private fun Header(viewModel: MainScreenViewModel)`; `@Composable private fun BatteryRow(viewModel: MainScreenViewModel)`; `@Composable private fun DeviceList(viewModel: MainScreenViewModel)` - each collects its own flows; `MainScreen` no longer collects battery flows.

- [ ] **Step 1: Hoist flow collection into the smallest composables**

Move the `collectAsStateWithLifecycle()` calls for battery into `BatteryRow` and for `connectionState` device name into `Header`. `MainScreen` keeps only `connectionState` (for enablement), `lastError`, `selectedDevice`.

- [ ] **Step 2: Log updates without a full copy per line**

Replace `@Synchronized fun log(...)` with `_logEntries.update { (it + entry).takeLast(200) }` (import `kotlinx.coroutines.flow.update`); drop the `@Synchronized` annotation.

- [ ] **Step 3: Stop per-recomposition allocations**

`private val AncModes = listOf(NOISE_CANCELLING, TRANSPARENCY, NORMAL)` as a top-level val; device rows get `key(device.address) { ... }`.

- [ ] **Step 4: Show charging on Android**

`BatteryRow` also collects `batteryChargingLeft/Right/Case` (produced in Task 8) and `BatteryBlock(label, level, charging)` appends a red `•` to the caption when charging (`"LEFT •"`), matching the Windows app.

- [ ] **Step 5: Verify recomposition scope**

With the app connected on the phone and Layout Inspector (or a debug recomposition counter log), a battery tick must only recompose `BatteryRow`, not the whole screen. Record the observation in `docs/superpowers/measurements.md`.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/realmebuds/ui/main/MainScreen.kt docs/superpowers/measurements.md
git commit -m "narrow recomposition scope and key the device list"
```

### Task 11: UX states, permissions, protocol monitor

**Files:**
- Modify: `app/src/main/java/com/example/realmebuds/ui/main/MainScreen.kt`
- Modify: `app/src/main/java/com/example/realmebuds/ui/main/MainScreenViewModel.kt`

**Interfaces:**
- Consumes: `showProtocolMonitor`, `logEntries`, `isCommandInFlight` (existing).
- Produces: `MainScreenViewModel.dismissError()` (existing), `clearLogs()` (existing) rendered in UI; permission state re-checked on resume.

- [ ] **Step 1: Connection button states**

`Connecting` -> button reads `CANCEL`, disabled spinner row shown (`CircularProgressIndicator`, 16.dp); `Connected` -> `DISCONNECT`; else `CONNECT` (enabled only with a selected device).

- [ ] **Step 2: Permission handling**

Extract `fun hasBluetoothPermissions(context): Boolean`. Re-check on resume via `LifecycleResumeEffect(Unit) { permissionsGranted = hasBluetoothPermissions(context); onPauseOrDispose {} }`. When denied: explanatory text + `OPEN SETTINGS` button launching `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` with `Uri.parse("package:${context.packageName}")`.

- [ ] **Step 3: Render the protocol monitor**

`if (showProtocolMonitor)`: `AlertDialog` with a `LazyColumn` of `logEntries` (TX/RX colored, capped 200) and `CLEAR` / `CLOSE` actions; a small `MONITOR` TextButton opens it.

- [ ] **Step 4: Fix the in-flight flag**

ViewModel tracks `pendingCommand: MutableStateFlow<PendingCommand?>` set *before* calling the controller (`markCommandInFlight(cmd)`), and the `combine(activeAncMode, isGameModeOn)` collector clears it only when the matching state arrives (ANC(mode) when anc == mode; GAME instead of the blind 2.5 s timer; keep the timer only as a fallback).

- [ ] **Step 5: Per-item device name safety**

Wrap `device.name` in its own try/catch inside the map so one SecurityException cannot blank the whole list.

- [ ] **Step 6: Verify on the phone and commit**

Revoke the Bluetooth permission while the app is open - the rationale UI appears on resume; monitor shows traffic.

```bash
git add app/src/main/java/com/example/realmebuds/ui/main
git commit -m "connecting state, permission recovery, protocol monitor"
```

### Task 12: Theme unification

**Files:**
- Modify: `app/src/main/java/com/example/realmebuds/theme/Theme.kt`
- Modify: `app/src/main/java/com/example/realmebuds/theme/Color.kt`
- Modify: `app/src/main/java/com/example/realmebuds/theme/Type.kt`
- Modify: `app/src/main/java/com/example/realmebuds/ui/main/MainScreen.kt`
- Modify: `app/src/main/java/com/example/realmebuds/MainActivity.kt`

**Interfaces:**
- Produces: single source of tokens in `Color.kt` (`NothingBlack/White/Red/Gray/Line`); `RealmeBudsTheme` = dark Nothing scheme; `MainScreen` reads `MaterialTheme.colorScheme`.

- [ ] **Step 1: Rewrite the palette**

`Color.kt` keeps only the five Nothing tokens. `Theme.kt`: `darkColorScheme(primary = NothingWhite, onPrimary = NothingBlack, secondary = NothingRed, background = NothingBlack, onBackground = NothingWhite, surface = NothingBlack, onSurface = NothingWhite, outline = NothingLine, surfaceVariant = NothingGray)`. Delete the Realme Link colors.

- [ ] **Step 2: Type**

`Type.kt`: `Typography` with `displayLarge/Medium` and `headlineSmall` in Doto (font already bundled at `res/font/doto.ttf`), body/label in the default sans; delete the unused mappings.

- [ ] **Step 3: MainScreen reads the theme**

Replace the local `NothingBlack`... vals with `MaterialTheme.colorScheme` reads; keep `CaptionSize = 10.sp` local.

- [ ] **Step 4: Legible system bars**

`enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))`.

- [ ] **Step 5: Verify on the phone and commit**

The screen looks identical or better, and status-bar icons are visible on the black background.

```bash
git add app/src/main/java/com/example/realmebuds
git commit -m "one Nothing theme, no dead design system"
```

### Task 13: QoL - last device, auto-reconnect, low-battery notification

**Files:**
- Create: `app/src/main/java/com/example/realmebuds/bluetooth/ReconnectPolicy.kt`
- Create: `app/src/test/java/com/example/realmebuds/bluetooth/ReconnectPolicyTest.kt`
- Create: `app/src/main/java/com/example/realmebuds/bluetooth/NotificationHelper.kt`
- Modify: `app/src/main/java/com/example/realmebuds/ui/main/MainScreenViewModel.kt`
- Modify: `app/src/main/java/com/example/realmebuds/ui/main/MainScreen.kt`
- Modify: `app/src/main/AndroidManifest.xml`

**Interfaces:**
- Produces: `object ReconnectPolicy { fun nextRetryDelay(elapsedMs: Long, lastDelayMs: Long): Long? }` (null = give up); `class NotificationHelper(context: Context) { fun showLowBattery(device: String, pct: Int) }`; ViewModel `fun startAutoReconnect(address: String)`.

- [ ] **Step 1: Write the failing test** in `ReconnectPolicyTest.kt`

```kotlin
@Test
fun backoff_doubles_caps_and_gives_up_at_60s() {
    assertEquals(5_000L, ReconnectPolicy.nextRetryDelay(0, 0))
    assertEquals(10_000L, ReconnectPolicy.nextRetryDelay(5_000, 5_000))
    assertEquals(20_000L, ReconnectPolicy.nextRetryDelay(15_000, 10_000))
    assertEquals(30_000L, ReconnectPolicy.nextRetryDelay(35_000, 20_000))
    assertEquals(30_000L, ReconnectPolicy.nextRetryDelay(55_000, 30_000))
    assertNull(ReconnectPolicy.nextRetryDelay(60_000, 30_000))
}
```

- [ ] **Step 2: Run to verify it fails**

Expected: FAIL to compile, `ReconnectPolicy` unresolved.

- [ ] **Step 3: Implement `ReconnectPolicy`**

`if (elapsedMs >= 60_000) null else if (lastDelayMs == 0L) 5_000 else minOf(lastDelayMs * 2, 30_000)`.

- [ ] **Step 4: Run tests to verify they pass**

- [ ] **Step 5: Wire last device + auto-reconnect**

In `MainScreenViewModel`: `private val prefs = application.getSharedPreferences("settings", Context.MODE_PRIVATE)`. In `connectTo` (and the selected-device path of `toggleConnection`), store the target before connecting: `prefs.edit().putString("last_address", device.address).apply()`. `init`: if `last_address` exists and is bonded, `startAutoReconnect(address)`:

```kotlin
var lastDelay = 0L
val start = SystemClock.elapsedRealtime()
while (true) {
    val job = bluetoothController.connect(address)
    job.join()
    if (connectionState.value is ConnectionState.Connected) return@launch
    val d = ReconnectPolicy.nextRetryDelay(SystemClock.elapsedRealtime() - start, lastDelay) ?: return@launch
    lastDelay = d
    delay(d)
}
```

Cancel the reconnect job on any manual connect/disconnect.

- [ ] **Step 6: Low-battery notification**

Manifest: `<uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>`. `NotificationHelper` creates channel `"battery"` once and posts a notification (id = device hash). In the controller's merged battery update, notify when a device crosses below 20%, re-armed above 25%, at most once per crossing. Request POST_NOTIFICATIONS in MainScreen on API 33+ alongside Bluetooth permissions.

- [ ] **Step 7: Verify on the phone and commit**

Kill/relaunch the app with buds off, then open the case within 60 s - it reconnects. Let a bud drop below 20% (or temporarily raise the threshold) - a notification appears.

```bash
git add app/src/main app/src/test
git commit -m "last-device memory, bounded auto-reconnect, low-battery notification"
```

# Phase C - Release

### Task 14: Version 1.4.0, docs, rebuild, final verification

**Files:**
- Modify: `android-app/app/build.gradle.kts`, `t200x_core.py`, `t200x_min.py`, `README.md`, `INSTRUCTIONS.md`

- [ ] **Step 1: Bump versions**

`build.gradle.kts`: `versionCode = 3`, `versionName = "1.4.0"`. `t200x_core.py`: `APP_VERSION = "1.4.0"`; `t200x_min.py` shows `v1.4.0` in the status line.

- [ ] **Step 2: Run both suites**

`python -m pytest tests/ -v` and the Gradle test command from Phase B. Expected: all green.

- [ ] **Step 3: Update the docs**

`README.md`: remove the legacy GUI rows from features/layout, document tray, auto-reconnect, activity log, notifications, remembered device, the "unknown until set" state note, and battery charging indicator. `INSTRUCTIONS.md`: same updates for Windows and Android sections. Keep both lean.

- [ ] **Step 4: Rebuild the Windows exe**

```powershell
python -m PyInstaller --noconfirm --clean Realme_Buds_T200x_min.spec
Copy-Item 'dist\Realme_Buds_T200x_min.exe' '.\Realme_Buds_T200x.exe' -Force
```

- [ ] **Step 5: Rebuild the APK**

```powershell
cd android-app
.\gradlew.bat assembleRelease --no-daemon --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx1024m" "-Dkotlin.compiler.execution.strategy=in-process"
Copy-Item 'app\build\outputs\apk\release\app-release.apk' '..\Realme_Buds_Controller_min.apk' -Force
cd ..
```

- [ ] **Step 6: Final smoke test**

Run the exe with the buds connected (connect, ANC, game mode, battery, log). Install the APK on the phone and repeat.

- [ ] **Step 7: Final commit**

```bash
git add -A
git commit -m "release 1.4.0: synced lean apps, polished UI, QoL features"
git log --oneline -5
```
