# Operations guide

For authorized physical-access and USB-drop scenarios in scope of your ROE.

## Ready mode

1. Load DuckyScript (`.txt`).
2. Tap **Run Script** — UI enters ready mode and acquires a partial wake lock.
3. Optional: screen dims or turns off (root `KEYCODE_POWER` or timeout) while execution continues.
4. Attach USB to target; the app polls until `KeyInjector.initialize()` succeeds.
5. Five-second countdown, then command execution with progress in the UI (if screen is on).

## Stop and safety

- **Stop Script** sets `isRunning = false`, releases wake lock, and calls `releaseAllKeys()` twice to avoid stuck modifiers on Windows.
- On destroy, the execution scope is cancelled and HID cleanup runs.
- Prefer lab VMs first to tune delays for each keyboard layout.

## Logging

`KeyInjector` writes timestamped logs under:

`Android/data/com.badusb.hidkeyboard/files/logs/badusb_*.log`

After disconnecting USB (so adb can reach the phone):

```bash
adb pull /sdcard/Android/data/com.badusb.hidkeyboard/files/logs/
```

Logcat tag: `BadUSB`, `KeyInjector`.

## DuckyScript notes

Supported commands: `REM`, `DELAY`, `STRING`, `ENTER`, `GUI`, `GUI <single-char>`.

The parser merges `GUI` + optional `DELAY` + single-character `STRING` into one Windows-key combo (e.g. Run dialog).

Timing defaults favor Windows + PowerShell staging; shorten delays only after validating on your target hardware.

## Engagement hygiene

- Store client scripts outside this repo (`operator/` is gitignored).
- Replace `LAB_C2_HOST` in templates with infrastructure you control.
- Document chain: HID → staging → implant in your report appendix, not in public git.