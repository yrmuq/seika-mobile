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

for screen in chats messages header dev settings; do
    adb shell am start -S -W -n "$app/io.github.yrmuq.seika.SampleActivity" --es screen "$screen"
    sleep 5
    adb shell pidof "$app" || { adb logcat -d -b crash; exit 1; }
    adb shell uiautomator dump /sdcard/page.xml
    adb exec-out cat /sdcard/page.xml > "$RUNNER_TEMP/$screen.xml"
    adb exec-out screencap -p > "login-$screen.png"
    if [[ $screen == chats ]]; then
        # A slow, short horizontal gesture should advance one tab.
        read -r width height < <(adb shell wm size | tr -d '\r' | awk -F'[: x]+' '/size:/ {w=$3;h=$4} END {print w,h}')
        adb shell input swipe "$((width * 7 / 10))" "$((height / 2))" "$((width * 46 / 100))" "$((height / 2))" 360
        sleep 1
        adb shell uiautomator dump /sdcard/people.xml
        adb exec-out cat /sdcard/people.xml > "$RUNNER_TEMP/people.xml"
        grep -q 'Ada' "$RUNNER_TEMP/people.xml"
        if grep -q 'Weather' "$RUNNER_TEMP/people.xml"; then exit 1; fi
        python3 - "$RUNNER_TEMP/chats.xml" "$RUNNER_TEMP/people.xml" <<'CHECK'
import re, sys, xml.etree.ElementTree as ET
all_chats, people = [ET.parse(path) for path in sys.argv[1:]]
assert sum(n.get('text') == 'People' for n in people.iter('node')) == 1

def row_top(tree, label):
    for row in tree.iter('node'):
        if row.get('clickable') == 'true' and any(label in n.get('text', '') for n in row.iter('node')):
            return int(re.findall(r'\d+', row.get('bounds'))[1])
    raise AssertionError(label)

assert abs(row_top(all_chats, 'Studio') - row_top(people, 'Ada')) <= 1
CHECK
        adb exec-out screencap -p > login-people.png
        # Both edges of the one-row list should stretch, then return to rest.
        for edge in top bottom; do
            end=$((height * 8 / 10))
            if [[ $edge == bottom ]]; then end=$((height * 2 / 10)); fi
            adb shell input swipe "$((width / 2))" "$((height / 2))" "$((width / 2))" "$end" 2000 &
            swipe=$!
            sleep 1.4
            adb exec-out screencap -p > "login-pull-$edge.png"
            wait "$swipe"
            sleep 1
        done
        adb exec-out screencap -p > login-rest.png
    elif [[ $screen == dev ]]; then
        python3 - "$RUNNER_TEMP/dev.xml" <<'TAP' | xargs adb shell input tap
import re, sys, xml.etree.ElementTree as ET
items = [n for n in ET.parse(sys.argv[1]).iter('node') if n.get('content-desc') in ('Increase','Увеличить')]
x1,y1,x2,y2 = map(int,re.findall(r'\d+',items[1].get('bounds')))
print((x1+x2)//2,(y1+y2)//2)
TAP
        sleep 1
        adb exec-out screencap -p > login-dev.png
    fi
done
grep -q 'Weather' "$RUNNER_TEMP/chats.xml"
grep -q 'Была в сети' "$RUNNER_TEMP/header.xml"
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
