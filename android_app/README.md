# Android application module

Kotlin app that parses a subset of DuckyScript and emits USB HID keyboard reports via `/dev/hidg0` on a rooted device.

See the [repository README](../README.md) for goals, legal use, and quick start. Device setup: [docs/SETUP.md](../docs/SETUP.md).

## Main components

| Class | Role |
|-------|------|
| `DuckyScriptParser` | Parses `DELAY`, `STRING`, `ENTER`, `GUI` |
| `KeyInjector` | Root, SELinux, gadget I/O, logging |
| `USBHIDKeyboard` | HID report encoding |
| `MainActivity` | UI, ready mode, execution coroutines |

## Build

```bash
./gradlew assembleDebug
```

Requires JDK 17+ and Android SDK 34.