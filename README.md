# Android BadUSB HID Keyboard

DuckyScript keystroke injection over USB HID from a rooted Android phone.

> **Warning:** **Educational purposes only.** Use only in labs you control or with explicit written authorization for penetration testing. Misuse may be illegal. [DISCLAIMER.md](DISCLAIMER.md)

**Tested device:** [Xiaomi Poco F1](https://www.mi.com/global/product/poco-f1/) (rooted, USB gadget keyboard, cable to a Windows lab VM).

## What you need

| | |
|---|---|
| Phone | Android with USB OTG, **root** (e.g. Magisk), HID gadget support |
| Cable | Data-capable USB from phone to target PC |
| Target | Windows workstation or VM in scope of your test |
| PC (optional) | `adb` to install the APK and pull logs |

Other rooted phones may work if `/dev/hidg0` is available after enabling a USB keyboard gadget profile.

## Phone setup (once)

1. **Root** the device and install a root manager (Magisk on the Poco F1 test unit).
2. Install **[USB Gadget Tool](https://github.com/nkh-lab/usb-gadget-tool)** (or equivalent) and enable a **USB HID keyboard** profile so the kernel exposes **`/dev/hidg0`**.

   ```bash
   adb shell su -c 'ls -l /dev/hidg0'
   ```

   If this file is missing, fix the gadget profile before using the app.

3. **SELinux:** if injection fails with permission errors, set permissive for the session (Poco F1 / Lineage-style ROMs often need this):

   ```bash
   adb shell su -c setenforce 0
   ```

4. Install the app (see below) and **grant root** when the app asks.

## Install the app

```bash
./scripts/install.sh
```

Or:

```bash
cd android_app && ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Run a script

1. On the phone, turn on the **USB keyboard gadget** (step 2 above).
2. Open **BadUSB HID Keyboard** → **Load Script** → pick a `.txt` file (start with `examples/ducky/benign/notepad_poc.txt`).
3. Tap **Run Script**.
4. Plug the phone into the **target PC** with USB (phone = USB device).
5. Allow **root** if prompted.
6. Wait for the 5 second countdown, then the script runs.
7. To abort, tap **Stop Script** (releases keys on the host).

Logs (after disconnecting USB from the target):

```bash
adb pull /sdcard/Android/data/com.badusb.hidkeyboard/files/logs/
```

## Example scripts

| File | Use |
|------|-----|
| `examples/ducky/benign/notepad_poc.txt` | Lab PoC |
| `examples/ducky/templates/` | Placeholders (`LAB_C2_HOST`) — keep real payloads private |

DuckyScript supported: `REM`, `DELAY`, `STRING`, `ENTER`, `GUI`, `GUI <char>`.

## Build

JDK 17+, Android SDK 34. Package: `com.badusb.hidkeyboard`.

```bash
cd android_app && ./gradlew assembleDebug
```

More detail: [docs/SETUP.md](docs/SETUP.md).

## Troubleshooting

| Problem | Check |
|---------|--------|
| Timeout waiting for PC | OTG data cable; gadget on; cable plugged into target |
| Permission denied | Root granted; `setenforce 0` |
| Stuck keys on Windows | **Stop Script** or disconnect after run completes |
| Wrong characters | Keyboard layout on target; increase `DELAY` in script |

## License

[MIT](LICENSE) · [SECURITY.md](SECURITY.md)