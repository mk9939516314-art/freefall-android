#!/usr/bin/env bash
# Runs inside the emulator action: install the debug APK, enable the accessibility service, drive the app over adb.
set -u
cd android
gradle :app:installDebug --no-daemon --console=plain > ../emulator.log 2>&1 || { echo "install failed" >> ../emulator.log; exit 1; }
cd ..
adb shell settings put secure enabled_accessibility_services io.freefall.android/io.freefall.app.AgentAccessibilityService
adb shell settings put secure accessibility_enabled 1
adb shell appops set io.freefall.android SYSTEM_ALERT_WINDOW allow
adb logcat -c
python3 -m pip install -q websockets >> emulator.log 2>&1
if [ "${E2E_MODE:-scripted}" = "real" ]; then
  sudo apt-get install -y -qq espeak-ng >> emulator.log 2>&1 || true
  python3 .github/scripts/make_voice.py >> emulator.log 2>&1 || true
fi
python3 .github/scripts/e2e_harness.py >> emulator.log 2>&1
code=$?
adb logcat -d > logcat_full.txt 2>&1
grep -iE "freefall|chaquopy|python|AndroidRuntime|FATAL|Accessibility" logcat_full.txt | tail -400 > logcat.txt
adb shell dumpsys accessibility | grep -iE -B2 -A6 "freefall|Bound|crash" | head -80 >> logcat.txt
adb exec-out screencap -p > screen.png
exit $code
