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

for screen in chats messages settings; do
    adb shell am start -S -W -n "$app/io.github.yrmuq.seika.SampleActivity" --es screen "$screen"
    sleep 5
    adb shell pidof "$app" || { adb logcat -d -b crash; exit 1; }
    adb shell uiautomator dump /sdcard/page.xml
    adb exec-out cat /sdcard/page.xml > "$RUNNER_TEMP/$screen.xml"
    adb exec-out screencap -p > "login-$screen.png"
done
grep -q 'Weather' "$RUNNER_TEMP/chats.xml"
grep -q 'Meeting notes.pdf' "$RUNNER_TEMP/messages.xml"
grep -q 'Example.invalid' "$RUNNER_TEMP/messages.xml"
python3 - "$RUNNER_TEMP/settings.xml" <<'PY' | xargs adb shell input tap
import re, sys, xml.etree.ElementTree as ET
item = next(node for node in ET.parse(sys.argv[1]).iter('node') if node.get('text') in ('Security', 'Безопасность'))
x1,y1,x2,y2 = map(int,re.findall(r'\d+',item.get('bounds')))
print((x1+x2)//2,(y1+y2)//2)
PY
sleep 2
adb shell uiautomator dump /sdcard/security.xml
adb exec-out cat /sdcard/security.xml | grep 'Fingerprint\|Отпечаток'
adb exec-out screencap -p > login-security.png
