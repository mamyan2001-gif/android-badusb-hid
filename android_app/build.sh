#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"

if [ -z "${ANDROID_HOME:-}" ]; then
  echo "ANDROID_HOME is not set. Install Android SDK or open this folder in Android Studio."
  exit 1
fi

./gradlew assembleDebug
echo "APK: app/build/outputs/apk/debug/app-debug.apk"
echo "Install: adb install -r app/build/outputs/apk/debug/app-debug.apk"