#!/usr/bin/env bash
# Used by .github/workflows/android.yml: emulator-test.sh <models folder> <where to put screenshots>
set -uo pipefail
cd "$(dirname "$0")"
APK=app/build/outputs/apk
RUNNER=io.github.livetranslate.test/androidx.test.runner.AndroidJUnitRunner
adb push "$1" /data/local/tmp/models > /dev/null
adb shell chmod -R a+rX /data/local/tmp/models
adb install -r "$APK/debug/app-debug.apk"
adb install -r "$APK/androidTest/debug/app-debug-androidTest.apk"
adb logcat -c
adb shell am instrument -w "$RUNNER" | tee result.txt
echo "--- what the app heard"
adb logcat -d | grep -E "RESULT|FATAL|AndroidRuntime|sherpa-onnx|LiveTranslate" | cut -c1-400 | tail -80
mkdir -p "$2"
adb pull /sdcard/Android/data/io.github.livetranslate/files/screenshots/. "$2"
grep -q "^OK (" result.txt
