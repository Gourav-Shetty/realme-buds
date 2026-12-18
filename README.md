# realme Buds Controller

A lean, cross-platform controller for **realme Buds** earbuds: a portable Windows app and a native Android app. Connect over Bluetooth, switch noise modes, toggle Game Mode, and read live battery levels for both earbuds and the charging case.

![Platform](https://img.shields.io/badge/platform-Windows%20%7C%20Android-2563EB?style=flat-square)
![Protocol](https://img.shields.io/badge/protocol-OPPOv1%20RFCOMM-10B981?style=flat-square)
![Python](https://img.shields.io/badge/Windows-Python%20%2B%20tkinter-3776AB?style=flat-square&logo=python&logoColor=white)
![Kotlin](https://img.shields.io/badge/Android-Kotlin%20%2B%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)

---

## Downloads

Pre-built standalone releases live in this repository:

| Platform | File | Size | Notes |
| :--- | :--- | :---: | :--- |
| **Windows** | [`Realme_Buds_T200x.exe`](Realme_Buds_T200x.exe) | ~30 MB | Standalone portable `.exe` — no Python needed. Windows 10 & 11 (64-bit). |
| **Android** | [`Realme_Buds_Controller_min.apk`](Realme_Buds_Controller_min.apk) | ~8 MB | Native Kotlin + Jetpack Compose. Android 7.0 (API 24) through Android 16 (targetSdk 36). |

---

## Features

Both apps are deliberately small and share the same feature set:

- **Connect** to your earbuds over Bluetooth SPP/RFCOMM (the Windows app lists the Bluetooth COM ports with descriptions; the Android app lists paired devices).
- **Remembered device** - the last port/device is pre-selected on launch, with a bounded auto-reconnect (60 s, 5 s → 30 s backoff) retrying it while the buds come back.
- **Noise control** with three modes:
  - **Noise cancelling** — blocks ambient background noise
  - **Transparency** — passes surrounding voices and sound through
  - **Normal** — standard playback, no active filtering
- **Game Mode** toggle for low-latency audio. It reflects the *confirmed* device state: if the buds don't acknowledge the command, the switch snaps back.
- **Battery levels** for Left earbud, Right earbud, and the charging case, refreshed automatically every 8 seconds while connected (plus a manual refresh), with a charging indicator per device. A partial report never blanks the other devices.
- **Activity log / protocol monitor** - color-coded `TX`/`RX` traffic with timestamps, capped at 200 lines.
- **Low-battery notification** - one alert per device below 20%, re-armed at 25% (foreground only).
- **Tray icon** (Windows only) - Show / Reconnect / Quit, with optional close-to-tray.
- **Busy states** - every control disables while a command is in flight, and while disconnected.

ANC and Game Mode show no confirmed state until you set them: the buds don't report their current mode, so the apps never guess.

The UI takes its visual language from Nothing's design: pure black, white type, a single red accent, and the OFL-licensed [Doto](https://fonts.google.com/specimen/Doto) dot-matrix font.

---

## Supported Devices

Uses the universal **Realme Link / OPPOv1** Bluetooth RFCOMM protocol:

| Device | Game Mode | ANC | Transparency |
| :--- | :---: | :---: | :---: |
| **realme Buds T200x** | ✅ | ✅ | ✅ |
| **realme Buds T300** | ✅ | ✅ | ✅ |
| **realme Buds T100 / T110** | ✅ | ❌ *(no ANC hardware)* | ❌ *(no ANC hardware)* |
| **realme Buds Air series (Air 3, Air 5, Air 6, …)** | ✅ | ✅ | ✅ |
| **Compatible OPPO / OnePlus Buds** | ✅ | ✅ | ✅ |

---

## Quick Start

```mermaid
flowchart LR
    W["Windows app<br/>Python + tkinter"] -->|RFCOMM SPP| B[("realme Buds")]
    A["Android app<br/>Kotlin + Compose"] -->|RFCOMM SPP| B
```

### Windows

1. Pair the buds with your PC: **Settings → Bluetooth & devices → Add device** (put the buds in pairing mode by holding the case button until the LED blinks).
2. Download and double-click [`Realme_Buds_T200x.exe`](Realme_Buds_T200x.exe) — nothing to install.
3. Pick your Bluetooth COM port from the dropdown and press **CONNECT**.
4. Use the noise buttons, toggle **Game mode**, and read the battery numbers; expand **Activity log** for raw traffic.
5. A tray icon (Show / Reconnect / Quit) is always available. Set `"close_to_tray": true` or `"auto_connect": true` in `config.json` next to the exe to keep the app running when the window closes, or to reconnect on launch.

### Android

1. Pair the buds in your phone's **Bluetooth settings**.
2. Install [`Realme_Buds_Controller_min.apk`](Realme_Buds_Controller_min.apk) (allow *"Install from unknown sources"* if prompted).
3. Open the app and grant the Bluetooth permission (Android 13+ also asks for notifications, for the low-battery alert).
4. Tap your earbuds in the device list and press **CONNECT**.
5. The last connected device is remembered and retried automatically on the next launch, while the app is open.

> If the APK won't install over an older build, uninstall the old app first — a different signing key is the usual cause.

---

## Building from Source

### Windows

Requires Python 3.10+ (64-bit).

```bat
python -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt
python t200x_min.py
```

To produce the standalone executable:

```bat
python -m PyInstaller --noconfirm --clean Realme_Buds_T200x_min.spec
```

The build lands in `dist\Realme_Buds_T200x_min.exe`. Tests:

```bat
python -m pytest tests/ -v
```

### Android

Requires **JDK 17** and the **Android SDK** (`sdk.dir` in `android-app/local.properties`).

```bat
cd android-app
.\gradlew.bat assembleRelease
```

The APK lands in `android-app/app/build/outputs/apk/release/app-release.apk`. It is **sideload-ready**: it uses your own key if you create `android-app/keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword` — gitignored), otherwise it falls back to the debug keystore so the APK always installs and upgrades in place.

On low-RAM machines the Gradle/Kotlin daemons can be killed mid-build; a single-worker run with a bounded heap works:

```bat
.\gradlew.bat assembleRelease --no-daemon --max-workers=1 ^
  "-Dorg.gradle.jvmargs=-Xmx1024m" "-Dkotlin.compiler.execution.strategy=in-process"
```

---

## Repository Layout

```text
realme-buds/
├─ t200x_min.py                  # Windows app (tkinter, Nothing-style)
├─ t200x_core.py                 # Protocol, serial I/O, worker thread
├─ t200x_config.py               # config.json persistence
├─ t200x_reconnect.py            # Bounded auto-reconnect backoff
├─ t200x_tray.py                 # System tray icon + balloon notifications
├─ t200x_controller.py           # CLI menu alternative (+ ANC Alternate 0x04)
├─ run_t200x_controller.bat      # Double-click launcher for the CLI
├─ Realme_Buds_T200x_min.spec    # PyInstaller spec (Windows app)
├─ Realme_Buds_T200x.exe         # Pre-built Windows app (tracked)
├─ Realme_Buds_Controller_min.apk # Pre-built Android app (tracked)
├─ fonts/Doto.ttf, fonts/OFL.txt # Dot-matrix UI font + license
├─ config.json                   # Saved settings (port, log, auto-connect, close-to-tray)
├─ requirements.txt              # pyserial, Pillow, pystray, pyinstaller, pytest
├─ tests/                        # pytest protocol/config/reconnect tests
├─ README.txt / INSTRUCTIONS.md  # Plain-text notes and the step-by-step walkthrough
└─ android-app/                  # Kotlin + Jetpack Compose app
   ├─ gradlew / gradlew.bat
   ├─ build.gradle.kts, settings.gradle.kts
   └─ app/src/main/java/com/example/realmebuds/
      ├─ MainActivity.kt, Navigation.kt
      ├─ bluetooth/BluetoothController.kt   # RFCOMM socket + serialised I/O
      ├─ bluetooth/ReconnectPolicy.kt       # Bounded auto-reconnect backoff
      ├─ bluetooth/NotificationHelper.kt    # Low-battery notification
      ├─ protocol/RealmeProtocol.kt        # OPPOv1 / Realme TL codec
      └─ ui/main/                          # Compose screen + view model
```

---

## How It Works (Protocol)

Everything runs over Bluetooth RFCOMM (Serial Port Profile, UUID `00001101-0000-1000-8000-00805F9B34FB`) — no proprietary SDK involved. The details below were cross-checked against the official realme Link app.

**Transport layer** — OPPOv1 wrapper with a 7-bit varint length:

```text
[0xAA] [varint length] [flags] [0x00] [optional FSN] [inner payload]
```

The encoded length counts the flag/reserved/FSN bytes plus the payload. Multi-frame messages set flags bits 0–1 to first/middle/last and carry a frame sequence number.

**Inner Realme TL packet:**

```text
[command u16 LE] [transfer ID u8] [payload length u16 LE] [payload]
```

Command bit 15 marks a response (`0x8106` answers `0x0106`). The transfer ID is a per-device rolling 0–255 counter, incremented after every write attempt.

**Commands:**

| Command | Purpose | Payload |
| :--- | :--- | :--- |
| `0x0403` | Feature switch | `[0x06, 0x01]` Game Mode **ON**, `[0x06, 0x00]` **OFF** |
| `0x0404` | Noise reduction | `[0x01, 0x01, value]` — `0x08` ANC, `0x02` Transparency, `0x01` Normal |
| `0x0106` | Battery query | Empty payload; wire form `AA 07 00 00 06 01 [seq] 00 00` |

**Battery report layout** (verified against the official app's `CommandUtil` / `BatteryInfo`):

```text
payload: [status] [count] [deviceType, levelByte] × count
```

- `status` must be `0`.
- `deviceType`: `1` = left earbud, `2` = right earbud, `3` = charging case.
- `levelByte`: **bit 7 = charging flag, low 7 bits = percent** (`0xD5` → charging at 85%). This is why a charging case can otherwise look like a bogus value.

---

## Troubleshooting

| Problem | What to try |
| :--- | :--- |
| **COM port not listed (Windows)** | The buds must be paired *and* connected in Windows Bluetooth settings. Toggle Bluetooth, re-open the app, and check **Device Manager → Ports (COM & LPT)**. |
| **"No response received"** | The buds may be asleep in the case, claimed by another program, or you're on the wrong COM port. Take them out of the case and retry. |
| **Android 12+ permission denied** | **Settings → Apps → RealmeBuds → Permissions → Bluetooth → Allow**. The app cannot re-prompt once denied. |
| **Earbuds in use by Realme Link** | Only one app can hold the RFCOMM session. Force-close or disconnect Realme Link first. |
| **Battery shows `--`** | That device hasn't reported since you connected; each device keeps its last good value. The case only reports while it has something to share. |
| **No low-battery alert** | Windows: check notifications / Focus assist. Android 13+: allow notifications for the app. The alert only fires while the app is running. |

---

## Limitations & Disclaimer

- This project is **not affiliated with, endorsed by, or sponsored by realme or OPPO**.
- **Intentionally out of scope:** EQ presets, sound effects, and multi-point connection.
- The undocumented `0x04` "ANC Alternate" value is only exposed by the Windows CLI (`t200x_controller.py`).

---

## License & Contributing

Created for **personal and community use**. Bug reports, protocol discoveries, and pull requests are welcome on [GitHub](https://github.com/Gourav-Shetty/realme-buds).
