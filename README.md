# Android BadUSB HID Keyboard

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](android_app/)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9+-7F52FF.svg)](android_app/)

Portable **USB HID keystroke injector** for Android, aimed at **licensed penetration testers and authorized red teams** who need a **Flipper Zero–style BadUSB workflow** on a rooted phone. Load DuckyScript, connect over USB OTG to a target workstation, and execute keystrokes through the kernel USB gadget (`/dev/hidg0`).

> **⚠️ Authorized penetration testing only** — This repository is offensive-security tooling. Use **only** on systems you own or are explicitly allowed to test under a **signed rules-of-engagement (ROE)**. Unauthorized use may violate computer-crime laws; **you are solely responsible** for compliance. Read the full terms: **[DISCLAIMER.md](DISCLAIMER.md)** · [SECURITY.md](SECURITY.md)

## Why this project

| Capability | Detail |
|------------|--------|
| DuckyScript subset | `DELAY`, `STRING`, `ENTER`, `GUI` / `GUI r` (Run dialog) |
| HID via USB gadget | Root + USB Gadget Tool / `configfs` HID profile |
| Operator UX | Material UI, progress, USB attach detection, wake-lock for screen-off runs |
| Assessment hygiene | Lab templates and benign PoC under `examples/` — no live C2 in git |

## Architecture

```mermaid
flowchart LR
  subgraph phone [Android device rooted]
    App[BadUSB HID app]
    Parser[DuckyScript parser]
    Injector[KeyInjector]
    HID["/dev/hidg0"]
    App --> Parser --> Injector --> HID
  end
  subgraph target [Target workstation]
    OS[Windows / Linux USB stack]
    Session[User session]
    OS --> Session
  end
  HID -->|USB OTG cable| OS
```

**Flow:** Operator loads a `.txt` script → taps **Run** → app waits for USB host connection → countdown → keystrokes are written as HID reports (with timing tuned for reliability on Windows).

## Requirements

### Hardware

- Android phone with **USB OTG** (data role swap / device mode when cabled to a PC)
- USB cable to the assessment target
- Rooted device (Magisk / similar) with persistent `su`

### Software on the phone

1. **USB Gadget HID keyboard** enabled (e.g. [USB Gadget Tool](https://github.com/nkh-lab/usb-gadget-tool) or equivalent `configfs` setup exposing `/dev/hidg0`).
2. Grant **root** to the app when prompted (SELinux may need `Permissive` for gadget writes — the app attempts `setenforce 0` when enforcing).
3. Install the APK (see [Build & install](#build--install)).

### Target

- Primarily tested mindset: **Windows** desktops where Run-dialog and PowerShell staging are in scope for your ROE.
- Lab VMs recommended before client environments.

## Quick start

```bash
# From repository root
./scripts/install.sh          # builds debug APK if needed, installs via adb

# Or manually
cd android_app && ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On device:

1. Enable USB gadget keyboard profile and confirm `/dev/hidg0` exists (root shell).
2. Open **BadUSB HID Keyboard**.
3. **Load Script** → start with `examples/ducky/benign/notepad_poc.txt` on a lab VM.
4. **Run Script** → plug USB into the target → observe the 5s countdown → execution.

Pull session logs after a run (path shown in logcat / documented in [docs/OPERATIONS.md](docs/OPERATIONS.md)):

```bash
adb pull /sdcard/Android/data/com.badusb.hidkeyboard/files/logs/
```

## Payloads

| Location | Description |
|----------|-------------|
| `examples/ducky/benign/` | Safe demonstrations |
| `examples/ducky/templates/` | Engagement templates with `LAB_C2_HOST` placeholders |
| `examples/hta/` | HTA loader **template** for lab C2 only |
| `android_app/app/src/main/assets/` | Copies shipped for on-device demos |

Customize engagement-specific scripts locally or in a private repo — do not commit client infrastructure here.

## Build & install

| Item | Value |
|------|-------|
| `minSdk` | 21 |
| `compileSdk` | 34 |
| Package | `com.badusb.hidkeyboard` |

```bash
cd android_app
./gradlew assembleDebug    # debug APK
./gradlew assembleRelease  # release (signing config not included)
```

Detailed gadget setup, SELinux notes, and troubleshooting: **[docs/SETUP.md](docs/SETUP.md)**.  
Operator workflow (ready mode, stealth screen-off, stop/reset): **[docs/OPERATIONS.md](docs/OPERATIONS.md)**.

## Mitigations (defensive reference)

Useful when presenting this work to blue teams:

- USB device control policies (allow-list keyboards, block new HID on lock)
- [Device Guard / WDAC](https://learn.microsoft.com/en-us/windows/security/application-security/application-control/windows-defender-application-control/wdac) and PowerShell Constrained Language Mode
- Physical port control and awesome-buskill policies for sensitive stations
- EDR telemetry on `Run` → `powershell` chains and HTA execution

## Project layout

```
├── android_app/          # Kotlin application (parser, HID injector, UI)
├── docs/                 # Setup and operations
├── examples/             # Benign PoCs and lab templates
├── scripts/install.sh    # adb install helper
├── LICENSE
└── SECURITY.md
```

## Contributing

Bug fixes and parser compatibility improvements are welcome. Do not open PRs that add weaponized payloads, live C2 endpoints, or client-specific data. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Author note

This repository is suitable for a **public security portfolio**: it shows practical USB attack-surface knowledge, Android systems programming (root, gadget, wake locks), and assessment discipline (templates, disclaimers, benign PoCs). Pair the README with your bio, certs (e.g. OSCP, CRTO), and write-ups of **authorized** engagements where you validated or improved these controls.

---

**Legal:** [DISCLAIMER.md](DISCLAIMER.md) · [SECURITY.md](SECURITY.md) — penetration testing and lab use only.