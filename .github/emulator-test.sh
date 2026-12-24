#!/usr/bin/env bash
# Runs inside the emulator step. Pictures land in shots/.
mkdir -p shots
A="timeout 60 adb"
P=com.nodedev.browser
$A shell settings put secure immersive_mode_confirmations confirmed
$A shell settings put global hide_error_dialogs 1
$A shell settings put secure show_ime_with_hard_keyboard 1
$A root; sleep 5; $A wait-for-device
sleep 20 # let the fresh emulator finish starting up
$A logcat -c
adb logcat -v time > full.txt 2>/dev/null & LOG=$!

# 1. The real, optimized release build: does it open, load a page and come back after a full close?
timeout 200 adb install -r app/build/outputs/apk/release/app-x86_64-release.apk
$A shell am start -W -n $P/.MainActivity | tee shots/startup.txt
sleep 3; $A exec-out screencap -p > shots/80-release-intro.png
sleep 9; $A exec-out screencap -p > shots/81-release-start.png
$A shell am start -W -a android.intent.action.VIEW -d https://example.com $P
sleep 14; $A exec-out screencap -p > shots/82-release-page.png
$A shell dumpsys meminfo $P | grep -E "TOTAL PSS|TOTAL:" | tee -a shots/startup.txt
$A shell input keyevent HOME; sleep 4
$A shell am force-stop $P
$A shell am start -W -n $P/.MainActivity | tee -a shots/startup.txt
sleep 15; $A exec-out screencap -p > shots/83-release-reopened.png
$A shell pidof $P || echo "::error::The release build is not running after reopening"
$A uninstall $P

# 2. The full walk through the app
timeout 200 adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk
timeout 100 adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# The emulator's simulated graphics chip locks up on busy pages (seen in the traces), so the engine draws in software here.
cat > gecko.yaml <<'Y'
prefs:
  gfx.webrender.software: true
Y
$A push gecko.yaml /data/local/tmp/$P-geckoview-config.yaml
$A shell chmod 644 /data/local/tmp/$P-geckoview-config.yaml
$A shell am set-debug-app --persistent $P
( while sleep 12; do timeout 20 adb pull /sdcard/Android/data/$P/files/shots/. shots/ >/dev/null 2>&1; done ) & PULL=$!
# If the app freezes: is it the app, or the whole emulator? Record what every drawing thread waits for.
( while sleep 3; do if grep -q "FROZEN-NOW" full.txt; then
    PID=$(timeout 10 adb shell pidof $P)
    { echo "== app"; timeout 40 adb shell debuggerd -b $PID; } > shots/freeze-app.txt 2>&1
    { echo "== surfaceflinger"; timeout 40 adb shell 'debuggerd -b $(pidof surfaceflinger)'; } > shots/freeze-sf.txt 2>&1
    GPU=$(timeout 10 adb shell "ps -A -o PID,NAME | grep $P:gpu" | awk '{print $1}')
    { echo "== gpu $GPU"; timeout 40 adb shell debuggerd -b $GPU; } > shots/freeze-gpu.txt 2>&1
    { time timeout 30 adb exec-out screencap -p > shots/freeze-screen.png; } 2> shots/freeze-screen-time.txt
    break; fi; done ) & WATCH=$!
timeout 1300 adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee shots/result.txt
# Closed completely with the lock on: intro first, then the question, and nothing opens without the PIN
$A shell am force-stop $P
$A shell am start -W -n $P/.MainActivity
sleep 3; $A exec-out screencap -p > shots/90-lock-cold-intro.png
sleep 11; $A exec-out screencap -p > shots/91-lock-cold-question.png
$A shell input text 1234; $A shell input keyevent 66
sleep 8; $A exec-out screencap -p > shots/92-lock-cold-open.png
$A shell locksettings clear --old 1234
kill $PULL $WATCH
$A pull /sdcard/Android/data/$P/files/shots/. shots/ || echo "::error::The emulator stopped answering"
kill $LOG
grep -E "AndroidRuntime|FATAL|NodeBrowser|CameraX|Camera2|CameraManager|CameraService|PreviewView|SurfaceProcessor|ANR in|lowmemorykiller|Killing.*$P|F DEBUG|signal " full.txt | cut -c1-300 | grep -v "first composite\|VM exiting\|AndroidRuntime\|Zygote" | tail -900 > shots/log.txt
if ! grep -q "^OK (" shots/result.txt; then
  grep -E "Error|Exception|FAIL|Process crashed" shots/result.txt | head -6 | cut -c1-3000 | while IFS= read -r l; do echo "::error::${l//%/%25}"; done
  grep "STEP" full.txt | tail -1 | while IFS= read -r l; do echo "::error::Last step: $l"; done
  exit 1
fi
