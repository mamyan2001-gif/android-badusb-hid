# Device setup

## 1. Root and SELinux

The injector writes raw HID reports to `/dev/hidg0`. That requires:

- Working `su` (Magisk recommended)
- SELinux **Permissive** during tests, or a policy that allows the app/root to write `hidg`

The app runs `getenforce` and attempts `setenforce 0` when status is `Enforcing`. If that fails, set permissive manually before an engagement:

```bash
adb shell su -c setenforce 0
```

Revert when finished:

```bash
adb shell su -c setenforce 1
```

## 2. USB gadget keyboard

You need a HID keyboard function bound to a configfs gadget. Common options:

- **USB Gadget Tool** (Play Store / GitHub) — user-friendly profiles
- Manual `configfs` scripts on custom ROMs

Verify from root shell on the phone **before** connecting to the target PC:

```bash
ls -l /dev/hidg0
```

If the node is missing, the PC will not see a keyboard and injection will fail.

## 3. OTG cabling

1. Configure gadget on the phone.
2. Open the BadUSB app and load a script.
3. Tap **Run Script** and wait in ready mode.
4. Connect USB to the **target host** (phone acts as USB device).
5. Grant root if prompted; watch the countdown in logcat if the screen is off.

## 4. Build toolchain

- JDK 17+
- Android SDK (platform 34)
- `ANDROID_HOME` or `local.properties` with `sdk.dir=...`

```bash
cd android_app
./gradlew assembleDebug
```

## 5. Common failures

| Symptom | Likely cause |
|---------|----------------|
| Timeout waiting for PC | No OTG data connection; gadget not enabled |
| Permission denied on write | SELinux enforcing; fix policy or permissive |
| Keys stuck on target | Tap **Stop**; app sends release reports on stop/destroy |
| Garbled typing | Host locale/layout mismatch; adjust delays in script |
| Script stops when screen locks | Ensure wake lock granted; avoid revoking root mid-run |