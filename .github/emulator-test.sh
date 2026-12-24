#!/usr/bin/env bash
# Runs inside the emulator step. Pictures land in shots/.
mkdir -p shots
adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure show_ime_with_hard_keyboard 1
sleep 25 # let the fresh emulator finish starting up
adb logcat -c
timeout 480 adb shell am instrument -w com.nodedev.browser.test/androidx.test.runner.AndroidJUnitRunner | tee shots/result.txt
# Full close and reopen: the intro plays, then the last page comes back
adb shell am force-stop com.nodedev.browser
timeout 60 adb shell am start -W -n com.nodedev.browser/.MainActivity
sleep 3; adb exec-out screencap -p > shots/90-reopen-intro.png
sleep 14; adb exec-out screencap -p > shots/91-reopen-after.png
adb pull /sdcard/Android/data/com.nodedev.browser/files/shots/. shots/ || true
adb logcat -d | grep -E "AndroidRuntime|FATAL|NodeBrowser|Gecko.*(Error|crash)" | tail -200 > shots/log.txt
if ! grep -q "^OK (" shots/result.txt; then
  grep -E "Error|Exception|FAIL|at com.nodedev|Process crashed" shots/result.txt | head -20 | cut -c1-600 | while IFS= read -r l; do echo "::error::${l//%/%25}"; done
  exit 1
fi
