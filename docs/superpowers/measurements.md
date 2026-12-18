# Measurements

Numbers for the 1.4.0 performance work on the Windows app, measured on this
machine (Windows, Python 3.11.9). "Port scan" is `get_available_ports()`.

## Baseline (2026-12-18)

Port scan: 14 ms (13-15 ms across 3 runs). It ran synchronously on the Tk main
thread during `App.__init__`, so that whole time was startup cost before the
window could respond.

Connect drain: fixed `time.sleep(0.6)` plus a blocking drain in `_do_connect`.

## After (2026-12-18)

Port scan: 11-14 ms (3 runs), now on a background thread. With the scan
artificially slowed to 1.0 s, `App()` still constructs in 0.374 s and the port
menu fills in from the `("ports", ports)` event afterwards - the UI no longer
waits for it.

Connect drain (quiet-window loop, max 0.8 s), timed against a fake serial port
with the real 0.25 s read timeout:

- no startup noise: 0.251 s (one read timeout, then the 150 ms quiet window)
- 0.5 s of noise then silence: 0.751 s
- continuous noise: 0.802 s (cap)

Connect-to-confirmed with the real buds: unverified - no buds attached in this
session. The numbers above cover the drain path only.
