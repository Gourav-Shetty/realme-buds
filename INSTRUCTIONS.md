# 📖 Instructions for realme Buds Controller 1.4.0 (Windows & Android)

Step-by-step instructions for running the realme Buds Controller on **Windows** and **Android**.

---

## 🪟 Windows Instructions

### Prerequisites
- **OS**: Windows 10 or Windows 11 (64-bit)
- **Bluetooth**: A PC with Bluetooth turned on
- **File**: `Realme_Buds_T200x.exe` (standalone — no Python needed)

### 1. Pair Your Earbuds
1. Open Windows **Settings → Bluetooth & devices → Add device**.
2. Put your earbuds in pairing mode (hold the case button until the LED blinks).
3. Select your realme Buds and pair them.

> The buds must be paired **and connected** in Windows before the Bluetooth COM port appears. Windows only creates the outgoing serial port for a live device.

### 2. Run the Application
1. Double-click **`Realme_Buds_T200x.exe`**.
2. The app scans for Bluetooth serial ports in the background and shows each port with its description in the dropdown, so you can tell the buds' port apart from other COM ports.
3. The last port you used is pre-selected (saved in `config.json`).

### 3. Connect
1. Pick your port and click **CONNECT** (it reads **DISCONNECT** while connected).
2. The status line at the bottom reports each step with a timestamp; errors show in red.

### 4. Noise Control
Click **NOISE CANCELLING**, **TRANSPARENCY** or **NORMAL**:

| Button | What it does |
| :--- | :--- |
| **NOISE CANCELLING** | ANC on — blocks ambient background noise. |
| **TRANSPARENCY** | Passes surrounding voices and ambient sound through. |
| **NORMAL** | Standard playback, no active filtering. |

The active mode is highlighted in white. Controls are disabled while disconnected and while a command is in flight, so a double-click can't send twice.

> There is no "ANC Alternate" button — the app offers exactly these three modes. The undocumented 4th value (`0x04`) is only available in the optional CLI (see below).

### 5. Game Mode
Click **GAME MODE OFF/ON**; it turns red when ON. The button shows the **confirmed** device state: if the buds don't acknowledge the command, it snaps back rather than lying to you.

> The buds don't report their current ANC or game-mode state, so both controls stay neutral after connecting until you set them.

### 6. Battery
Three large numbers with **LEFT**, **RIGHT** and **CASE** captions:

- `--` means that device hasn't reported since you connected (the case only reports while it has something to share).
- A red dot next to a caption means that device is **charging**.
- Battery is polled automatically every ~8 seconds while connected; click **↻** to request a fresh reading.
- A partial report only updates the devices it mentions — the others keep their last good value.

### 7. Activity Log
- Click **ACTIVITY LOG ▾** to expand the protocol monitor: raw `TX` and `RX` hex traffic with timestamps, colour-coded by direction/type.
- The log is capped at 200 lines; **CLEAR** empties it.
- Click **ACTIVITY LOG ▴** to collapse it again; the state is remembered.

### 8. Tray, Notifications & Auto-Reconnect
- The app keeps a tray icon with **Show**, **Reconnect** and **Quit**.
- A balloon notification appears when a device drops below **20%** (once per device, re-armed after it recovers to 25%).
- **Reconnect** retries for up to 60 s with a 5 → 30 s backoff, then gives up with a notification.
- The window's close button quits the app unless `close_to_tray` is enabled (see below).

### 9. `config.json`
Settings live in `config.json` next to the exe:

| Key | Effect |
| :--- | :--- |
| `last_port` | Last used COM port (written by the app). |
| `show_logs` | Activity log expanded (written by the app). |
| `auto_connect` | Reconnect to the remembered port on launch. |
| `close_to_tray` | The close button hides to the tray instead of quitting. |

Edit it while the app is closed. A missing or corrupt file falls back to defaults, and unknown keys are kept.

### 10. Optional: Command-Line Controller
For scripting or protocol debugging there's a plain-text menu version:

1. Double-click **`run_t200x_controller.bat`** (or run `python t200x_controller.py`).
2. It opens the configured COM port and shows a numbered menu: Game Mode ON/OFF, Transparency, Noise Cancelling, Normal Mode — plus a 4th **"ANC Alternate"** option the app does not expose.
3. Each action prints the exact `TX` and `RX` bytes.
4. Press `0` to exit.

> The CLI uses the COM port configured at the top of `t200x_controller.py` — edit it if your buds aren't on that port.

---

## 🤖 Android Instructions

### Prerequisites
- **OS**: Android 7.0 (Nougat, API 24) up to Android 16 (targetSdk 36)
- **Bluetooth**: Turned on, with your earbuds paired
- **File**: `Realme_Buds_Controller_min.apk`
- **App name**: **RealmeBuds**

### 1. Transfer & Install
1. Copy **`Realme_Buds_Controller_min.apk`** to your phone (download it directly, or send it via USB/cloud).
2. Tap the APK in your file manager and tap **Install**.
3. If prompted, allow installation from **unknown sources** for your file manager/browser.

### 2. Grant Permissions
The app asks for its permissions on first launch — the prompt differs by Android version:

| Android version | What's requested | Why |
| :--- | :--- | :--- |
| **Android 12+** (API 31+) | **Bluetooth** (`Nearby devices`) — `BLUETOOTH_CONNECT` + `BLUETOOTH_SCAN` | The modern runtime Bluetooth permissions. |
| **Android 7–11** (API 24–30) | **Location** + legacy Bluetooth (`BLUETOOTH`, `BLUETOOTH_ADMIN`) | Older Android requires location access for Bluetooth scanning, even though the app never uses your location. |
| **Android 13+** | also **Notifications** | Low-battery alerts; declining only disables the notification. |

Tap **Allow**. If you tapped *Don't allow*, enable it later under **Settings → Apps → RealmeBuds → Permissions**. A missing Bluetooth permission shows an explanation with an **OPEN SETTINGS** button, and the app re-checks when you come back.

### 3. Pair Your Earbuds
1. Open your phone's **Bluetooth settings**.
2. Put the buds in pairing mode and pair them as usual.

### 4. Open the App & Choose Your Device
1. Launch **RealmeBuds** from your app drawer.
2. Your paired earbuds are listed under the device heading (**CHOOSE A DEVICE**, or **PAIRED DEVICES** while connected) — tap one to select it (● marks the selection).
3. If a device is missing, pair it in system settings first, then reopen the app.

### 5. Connect
- Tap **CONNECT**. While the socket is negotiating the app shows a spinner and the button reads **CANCEL**; once connected it reads **DISCONNECT**.
- The header shows the connected device's name, or `connecting...` / `offline`.
- Connection problems appear as an error below the button with a **DISMISS** action instead of a silent failure.
- Your last connected device is remembered: on the next launch, while the app is open, it is retried for up to 60 s with backoff.

### 6. Noise Control
Tap **NOISE CANCELLING**, **TRANSPARENCY** or **NORMAL**; the selected one is filled white. All three are disabled while disconnected or while a command is in flight.

### 7. Game Mode
Flip the **GAME MODE** switch for low-latency gaming and video sync. It shows the **confirmed** state, and stays neutral after connecting until you set it (the buds don't report their current mode).

### 8. Battery
The battery row shows **L**, **R** and **CASE**:

- `--` means that device hasn't reported since you connected.
- A red dot next to a caption means that device is **charging**.
- Battery refreshes automatically every **8 seconds** while connected; **↻** requests a fresh reading.
- Partial reports never blank the other devices.

### 9. Protocol Monitor
- Tap **MONITOR** at the bottom of the screen to open the **Protocol Monitor** dialog.
- It shows timestamped, colour-coded `TX`/`RX` lines, capped at 200 entries; **CLEAR** empties it and **CLOSE** dismisses the dialog.

### 🧯 Android Troubleshooting
| Problem | Fix |
| :--- | :--- |
| **Permission denied** | **Settings → Apps → RealmeBuds → Permissions** → allow *Bluetooth* (Android 12+) or *Location* (Android 7–11), then reopen the app. |
| **Device not listed** | Pair the buds in system Bluetooth settings first, then reopen the app. |
| **Won't connect / dropped** | Tap **DISCONNECT**, wait a couple of seconds, tap **CONNECT** again. |
| **Fights with Realme Link** | Only **one** app can hold the RFCOMM session — close Realme Link first. |
| **Permission prompt never appears** | Android remembers a previous "Don't allow". Set the permission manually in system settings. |
| **No low-battery notification** | Android 13+: allow notifications for the app. It only fires while the app is open. |

---

## 🔄 Reinstalling / Updating

**Windows** — just run the new `Realme_Buds_T200x.exe`; there's nothing to uninstall first. Your `config.json` (last port, activity-log state, auto-connect, close-to-tray) is kept alongside the app, so settings survive an update.

**Android** — install the new `Realme_Buds_Controller_min.apk` over the existing app (same signature). If Android reports a signature conflict, uninstall first (you'll need to re-grant permissions). The remembered device survives an in-place upgrade.

## 🗑️ Uninstall

**Windows** — delete `Realme_Buds_T200x.exe` (and optionally `config.json`, which holds your saved port and options). Nothing is written to the registry.

**Android** — long-press the **RealmeBuds** icon → **Uninstall** (or **Settings → Apps → RealmeBuds → Uninstall**). This removes the app; your system Bluetooth pairings are unaffected.
