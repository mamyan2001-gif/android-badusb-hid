#!/usr/bin/env bash
# Build and install the debug APK via adb.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_PATH="${ROOT}/android_app/app/build/outputs/apk/debug/app-debug.apk"

if ! command -v adb &>/dev/null; then
  echo "adb not found. Install Android SDK Platform Tools."
  exit 1
fi

device_count="$(adb devices | awk 'NR>1 && $2=="device" { c++ } END { print c+0 }')"
if [[ "${device_count}" -eq 0 ]]; then
  echo "No adb device. Enable USB debugging and authorize this host."
  exit 1
fi

if [[ ! -f "${APK_PATH}" ]]; then
  echo "APK missing; building debug..."
  (cd "${ROOT}/android_app" && ./gradlew assembleDebug)
fi

echo "Installing ${APK_PATH}"
adb install -r "${APK_PATH}"
echo "Done. Open BadUSB HID Keyboard on the device."