#!/usr/bin/env bash
# Runs the on-device tests on the connected phone or emulator and collects the pictures they take.
set -uo pipefail
out=$(mktemp)
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb root >/dev/null; adb wait-for-device
adb emu sms send 5550177 "Are you home yet?"
adb logcat -c
adb shell am instrument -w -r app.bodi.test/androidx.test.runner.AndroidJUnitRunner | tee "$out"
mkdir -p screens && adb pull /sdcard/Android/data/app.bodi/files/. screens >/dev/null
adb logcat -d -s BodiTest:I Bodi:W AndroidRuntime:E
grep -qE '^OK \(' "$out"
