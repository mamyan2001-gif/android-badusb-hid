#!/bin/bash
# Build script for BadUSB Android App

echo "Building BadUSB HID Keyboard App..."
echo ""

# Check if Android SDK is available
if [ -z "$ANDROID_HOME" ]; then
    echo "⚠️  ANDROID_HOME not set."
    echo ""
    echo "📱 Options to fix this:"
    echo ""
    echo "1. Install Android Studio (Recommended):"
    echo "   - Download from: https://developer.android.com/studio"
    echo "   - Open this folder in Android Studio"
    echo "   - Click 'Run' - no ANDROID_HOME needed!"
    echo ""
    echo "2. Install SDK via Homebrew:"
    echo "   brew install --cask android-commandlinetools"
    echo "   export ANDROID_HOME=~/Library/Android/sdk"
    echo ""
    echo "3. See INSTALL_SDK.md for detailed instructions"
    echo ""
    echo "💡 Tip: Android Studio is the easiest option - it handles everything!"
    echo ""
    exit 1
fi

# Build the APK
./gradlew assembleDebug

if [ $? -eq 0 ]; then
    echo ""
    echo "✅ Build successful!"
    echo "📦 APK location: app/build/outputs/apk/debug/app-debug.apk"
    echo ""
    echo "To install on your Poco F1:"
    echo "  adb install app/build/outputs/apk/debug/app-debug.apk"
else
    echo ""
    echo "❌ Build failed. Check errors above."
    exit 1
fi
