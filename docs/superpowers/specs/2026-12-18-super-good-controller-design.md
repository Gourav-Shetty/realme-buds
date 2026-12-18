# "Super Good" realme Buds Controller - Design

Date: 2026-12-18
Status: draft, pending human approval
Size: project

## Intent and why

The controller works, but it should feel *good*: fast, polished, and consistent
between the Windows app (Python/tkinter) and the Android app (Kotlin/Compose).
The owner uses the app with real buds and a real phone, wants the UI improved
without losing the Nothing-style identity, wants the Windows app to stop
carrying a dead legacy GUI, and wants a few quality-of-life features that both
apps share.

"Sync" means one shared contract: the same feature set, the same design
language, and the same protocol behavior, each app built idiomatically.

## Goals

- Every user-visible feature exists on both platforms with the same behavior.
- Measured performance work, not guessing: profile, set budgets, fix the hot spots.
- UI polish inside the existing identity (pure black, white type, red accent,
  Doto dot-matrix), improving hierarchy, states, spacing, accessibility, and
  removing the Android theme conflict.
- Four QoL features: remember last device, auto-reconnect, tray (Windows only),
  low-battery notification (foreground on Android).
- Protocol correctness: responses are matched to requests; a stale battery frame
  can never "confirm" a game-mode or ANC command.
- Automated protocol tests on both sides (Android already has 20 JVM tests; the
  Windows side gets a pytest suite for the first time).
- Ship 1.4.0: rebuilt exe + APK, updated README/INSTRUCTIONS, committed.

## Non-goals

- No Android background/foreground service; QoL is foreground-only.
- No EQ presets, multipoint, widgets, or other new device features.
- No pixel-identical UIs; each platform stays idiomatic.
- No rewrite of the protocol layer; it is already correct and shared in spirit.
- `ANC Alternate (0x04)` stays CLI-only, as documented.

## Anti-goals (failure even if it "works")

- A battery tick that visibly re-renders the whole screen or flickers values.
- A UI that claims a state the buds never confirmed.
- New dependencies beyond a small tray library on Windows.
- Regressing battery accuracy or Bluetooth reliability for speed.

## Constraints

- Windows 10/11 64-bit, portable exe via PyInstaller; Python 3.10+.
- Android minSdk 24 (Android 7) through targetSdk 36; JDK 17 toolchain;
  builds on this machine with the low-RAM Gradle settings already in the repo.
- The buds are available on this PC and an Android phone is available, so every
  change is verified on real hardware.

## Approaches

A. **One contract, surgical pass** *(chosen)* - shared contract doc, measured
   performance work, polish within the identity, the agreed QoL list, tests,
   full release.
B. Big-bang rewrite - rejected: contradicts keeping the lean tkinter app and
   the identity; throws away working protocol code; max risk for no visible gain.
C. Performance-only pass - rejected: UI polish and QoL were explicitly asked for.

## Decisions made together

- Sync = feature parity + one design language + shared protocol behavior.
- Measure first, then optimize the hot spots.
- Keep the identity, polish everything.
- Lean + four QoL features (tray is Windows-only; Android QoL is foreground-only).
- Keep the lean tkinter app + CLI; delete the legacy customtkinter GUI,
  `build_exe.py`, `Realme_Buds_T200x.spec`, and the `customtkinter` requirement.
- Full release at the end: version 1.4.0, rebuilt artifacts, docs, commit.
- Auto-reconnect retries with backoff for up to 60 s at launch (Windows re-scans
  ports each retry, since the COM port only exists while the buds are connected),
  then stops; Android behaves the same while the app is open.
- ANC and game mode show unknown/neutral after connecting until you set them;
  no new query command is discovered in this project.
- Battery: 0% is a real value (charging bit surfaced); `--` only when a device
  never reported this session; each device keeps its last good value and an
  implausible value is ignored for that device only.

## The design

### Shared contract

Feature surface, identical on both apps:

1. Connect / disconnect to a remembered device, auto-reconnect on launch when enabled.
2. Noise modes: Noise cancelling, Transparency, Normal - with confirmed active state.
3. Game mode toggle with confirmed state (switch snaps back when unacknowledged).
4. Battery for L / R / Case, including a charging indication, refresh every 8 s,
   manual refresh, and no flicker to `--` when a partial frame arrives.
5. Protocol monitor (collapsible log on Windows, dialog on Android), color-coded
   TX/RX with timestamps and a capped ring buffer.
6. Busy/in-flight states: every control disables while a command is pending and
   while disconnected; connecting shows a spinner.
7. Low-battery notification (threshold 20%) while the app is running.

### Protocol correctness (both apps, same rules)

- Every response is matched to its request by command byte and transfer id.
  Non-matching frames are treated as asynchronous battery updates only.
- A matched response confirms the command unless it carries a nonzero status
  byte (the same status convention the battery frame uses). Real RX frames are
  captured on hardware during implementation; if a rejection status shows up,
  the matcher decodes it and the tests cover it.
- The transfer-id rule stays: send with the current id, increment after every
  write attempt.
- Battery updates are per-device: a frame reporting only the case must not
  null the earbud values. Charging bit is surfaced, not discarded silently.
- Polling runs on a fixed ~8 s cadence and is deferred while user commands are
  queued (the Windows core already does this; Android gets it).

### Windows app (`t200x_min.py` + `t200x_core.py`)

- Port enumeration moves off the Tk main thread (it currently blocks startup).
- Worker wakeup gets faster (queue timeout and connect-drain are replaced by
  poll-based drain with a shorter settle).
- Config persistence (new): `config.json` next to the exe holding last port,
  auto-connect, log-expanded, close-to-tray.
- Tray: `pystray` (small, pure Python) - minimize/close to tray, tray menu with
  reconnect/quit; low-battery balloon notification.
- UI polish: consistent 8-pt spacing scale, larger small-text sizes (8 -> 9/10),
  hover/focus states, disabled states, active-tile affordances, collapsible
  activity log, status line with timestamps, window icon.
- CLI (`t200x_controller.py`) keeps working with the core changes.
- Delete: `t200x_gui.py`, `build_exe.py`, `Realme_Buds_T200x.spec`,
  `customtkinter` from `requirements.txt`; keep `config.json` as the new app's config.

### Android app (`android-app/`)

Correctness/perf fixes from recon, in order of severity:

- Response matching; write timeout on the RFCOMM output stream; socket access
  under `ioMutex`; `SupervisorJob` + scope cancellation in `onCleared`.
- Battery flows merged per device (no null-out), poll at fixed cadence deferred
  behind commands, poll delay counted from query start.
- Blocking read with socket `soTimeout` instead of `available()` + `Thread.sleep(20)`.
- Log ring buffer instead of copying a 200-entry list per line.
- Recomposition: battery block and header collect their own flows; device list
  becomes `LazyColumn` with keys; no per-recomposition list allocations.
- UX: connecting spinner + disabled connect button; permission rationale,
  "open settings" path, and re-check on resume; protocol monitor dialog actually
  rendered; device-name lookup wrapped per item.
- Theme: one Nothing-style theme (black, white, red, Doto where legible);
  delete the unused light Realme Link scheme and dead type/color entries;
  edge-to-edge system bars stay legible.
- QoL: last device + auto-reconnect via SharedPreferences; low-battery local
  notification (POST_NOTIFICATIONS on Android 13+).

### Performance budgets (my call, correct at approval)

- Windows: cold start to interactive < 1 s (logged); port scan never blocks the UI.
- Android: cold start < 1.5 s on the test phone; a battery tick does not
  recompose the whole screen (verified in debug recomposition counts).
- Both: steady 8 s battery cadence (+/- 0.5 s), no UI freeze or ANR, command
  acknowledgement latency not worse than today.

### Tests

- Python: new `tests/test_protocol.py` (pytest) covering varint framing, packet
  building, battery parsing (partial frames, charging bit, nonsense values),
  response matching.
- Kotlin: extend `RealmeProtocolTest.kt` with the same battery edge cases and
  response-matching cases.

### Release

- Version 1.4.0 in both apps; rebuild `Realme_Buds_T200x.exe` (PyInstaller) and
  the APK (single-worker, bounded heap as documented); refresh README and
  INSTRUCTIONS to match the shipped apps; commit everything.

## What's left to the builder

Exact spacing values and typography ramp; the precise list of polish items;
final perf numbers after profiling; tray menu wording; test coverage details;
commit granularity.
