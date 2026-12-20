#!/usr/bin/env bash
set -euo pipefail
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"
echo no | avdmanager create avd --name seika --package 'system-images;android-35;google_apis;x86_64' --force
emulator -avd seika -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader_indirect -camera-back none -camera-front none > "$RUNNER_TEMP/emulator.log" 2>&1 &
emu=$!
trap 'kill "$emu" || true' EXIT
./gradlew :app:assembleFullDebug -Pabi=x86_64
timeout 300 bash -c 'until adb shell getprop sys.boot_completed 2>/dev/null | grep -q 1; do sleep 3; done' || { tail -60 "$RUNNER_TEMP/emulator.log"; exit 1; }
adb shell input keyevent 82
adb install -r app/build/outputs/apk/full/debug/app-full-debug.apk
app=io.github.yrmuq.seika.debug
for mode in yes no; do
    adb shell cmd uimode night "$mode"
    adb shell am start -S -W -n "$app/io.github.yrmuq.seika.Main"
    sleep 7
    adb shell pidof "$app" || { adb logcat -d -b crash; exit 1; }
    adb shell uiautomator dump /sdcard/home.xml
    adb exec-out cat /sdcard/home.xml | grep -E 'Sign in|Войти'
    adb exec-out screencap -p > "login-$mode.png"
done
