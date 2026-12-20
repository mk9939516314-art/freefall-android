#!/usr/bin/env bash
# Runs inside the emulator action: install, enable the accessibility service, run the instrumented test.
set -u
cd android
gradle :app:installDebug --no-daemon --console=plain > ../emulator.log 2>&1 || { echo "install failed" >> ../emulator.log; exit 1; }
adb shell settings put secure enabled_accessibility_services io.freefall.android/io.freefall.app.AgentAccessibilityService
adb shell settings put secure accessibility_enabled 1
adb shell appops set io.freefall.android SYSTEM_ALERT_WINDOW allow
adb shell pm grant io.freefall.android android.permission.POST_NOTIFICATIONS || true
adb shell input keyevent 82
sleep 3
adb logcat -c
gradle :app:connectedDebugAndroidTest --no-daemon --console=plain --stacktrace >> ../emulator.log 2>&1
code=$?
adb logcat -d -s FreefallBrain:V python.stderr:V python.stdout:V AndroidRuntime:E System.err:W "*:S" > ../logcat.txt 2>&1
adb logcat -d > ../logcat_full.txt 2>&1; grep -iE "freefall|chaquopy|python|AndroidRuntime|FATAL" ../logcat_full.txt | tail -300 >> ../logcat.txt
adb shell dumpsys accessibility | grep -iE -B2 -A6 "freefall|Binding|crash" | head -120 >> ../logcat.txt
adb exec-out screencap -p > ../screen.png
exit $code
