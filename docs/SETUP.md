# Setup reference

Primary validation: **Xiaomi Poco F1**, rooted, USB HID gadget enabled, Windows target in a lab.

## Poco F1 notes

- Custom ROM + Magisk is a common stack; exact ROM varies by operator.
- USB OTG to the target is required; the phone presents as a USB keyboard.
- Confirm gadget before each session: `su -c 'ls -l /dev/hidg0'`.

## Root and SELinux

The app writes HID reports to `/dev/hidg0` as root. If SELinux is Enforcing and writes fail, the app tries `setenforce 0`; you can set it manually:

```bash
adb shell su -c setenforce 0
```

Restore when done: `adb shell su -c setenforce 1`.

## USB gadget keyboard

Use USB Gadget Tool or your ROM’s equivalent. Without `/dev/hidg0`, the PC never receives keystrokes.

## Session flow

1. Enable gadget on phone.
2. Load script in app → **Run Script**.
3. Connect USB to target PC → grant root → countdown → execution.
4. Optional: screen may turn off during run (wake lock keeps the process alive on the Poco F1 test device).

## Logs

`Android/data/com.badusb.hidkeyboard/files/logs/badusb_*.log`

```bash
adb pull /sdcard/Android/data/com.badusb.hidkeyboard/files/logs/
```

Logcat tags: `BadUSB`, `KeyInjector`.

## Developer build

JDK 17+, `sdk.dir` in `android_app/local.properties` if needed:

```bash
cd android_app && ./gradlew assembleDebug
```