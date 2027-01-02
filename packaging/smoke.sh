#!/usr/bin/env bash
set -euo pipefail
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"
export ANDROID_USER_HOME="$RUNNER_TEMP/seika-android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
echo no | avdmanager create avd --name seika --package 'system-images;android-35;google_apis;x86_64' --force --path "$ANDROID_AVD_HOME/seika.avd"
emulator -list-avds | grep -Fx seika
emulator -avd seika -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader_indirect -camera-back none -camera-front none > "$RUNNER_TEMP/emulator.log" 2>&1 &
emu=$!
trap 'kill "$emu" 2>/dev/null || true; wait "$emu" 2>/dev/null || true' EXIT
./gradlew :app:assembleFullDebug -Pabi=x86_64
kill -0 "$emu" || { tail -60 "$RUNNER_TEMP/emulator.log"; exit 1; }
timeout 300 bash -c 'until adb shell getprop sys.boot_completed 2>/dev/null | grep -q 1; do sleep 3; done' || { tail -60 "$RUNNER_TEMP/emulator.log"; exit 1; }
adb shell input keyevent 82
adb install -r app/build/outputs/apk/full/debug/app-full-debug.apk
app=io.github.yrmuq.seika.debug

# Read the dominant color across each row so the clock, camera cutout and controls are ignored.
check_status_bar() {
    # Finish writing the frame before transferring it. A streaming capture can end mid-row.
    local attempt
    for attempt in 1 2 3; do
        sleep 1
        if adb shell 'screencap > /data/local/tmp/seika-status.raw' &&
            adb pull /data/local/tmp/seika-status.raw "$RUNNER_TEMP/seika-status.raw"; then
            break
        fi
        echo "$1: failed to capture status bar (attempt $attempt)" >&2
        if [[ $attempt == 3 ]]; then return 1; fi
    done
    adb shell rm /data/local/tmp/seika-status.raw
    python3 - "$1" "$RUNNER_TEMP/seika-status.raw" <<'STATUS'
from collections import Counter
from pathlib import Path
import struct, sys

raw = Path(sys.argv[2]).read_bytes()
width, height, fmt = struct.unpack_from("<III", raw)
assert width > 0 and height > 0 and fmt in (1, 2), (width, height, fmt)
assert len(raw) == 16 + width * height * 4, (width, height, len(raw))
pixels = memoryview(raw)[-width * height * 4:]
def background(y):
    line = pixels[y * width * 4:(y + 1) * width * 4]
    return Counter(bytes(line[x:x+3]) for x in range(0, len(line), 4)).most_common(1)[0][0]

# Both portrait sizes have a status bar above the header and a wide margin around its text.
bar, header = background(width // 35), background(width * 14 // 100)
print(f"{sys.argv[1]} status bar #{bar.hex()} header #{header.hex()}")
assert bar == header, sys.argv[1]
STATUS
}

for mode in yes no; do
    adb shell cmd uimode night "$mode"
    adb shell am start -S -W -n "$app/io.github.yrmuq.seika.Main"
    sleep 7
    adb shell pidof "$app" || { adb logcat -d -b crash; exit 1; }
    adb shell uiautomator dump /sdcard/home.xml
    adb exec-out cat /sdcard/home.xml | grep -E 'Sign in|Войти'
    adb exec-out screencap -p > "login-$mode.png"
    check_status_bar "system-login-$mode"
done

for screen in chats messages titles header dev settings; do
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
        adb shell uiautomator dump /sdcard/groups.xml
        adb exec-out cat /sdcard/groups.xml > "$RUNNER_TEMP/groups.xml"
        grep -q 'Studio' "$RUNNER_TEMP/groups.xml"
        if grep -Eq 'Weather|Ada' "$RUNNER_TEMP/groups.xml"; then exit 1; fi
        adb exec-out screencap -p > login-groups.png
        adb shell input swipe "$((width * 7 / 10))" "$((height / 2))" "$((width * 46 / 100))" "$((height / 2))" 360
        sleep 1
        adb shell uiautomator dump /sdcard/people.xml
        adb exec-out cat /sdcard/people.xml > "$RUNNER_TEMP/people.xml"
        grep -q 'Ada' "$RUNNER_TEMP/people.xml"
        if grep -q 'Weather' "$RUNNER_TEMP/people.xml"; then exit 1; fi
        python3 - "$RUNNER_TEMP/chats.xml" "$RUNNER_TEMP/groups.xml" "$RUNNER_TEMP/people.xml" <<'CHECK'
import re, sys, xml.etree.ElementTree as ET
all_chats, groups, people = [ET.parse(path) for path in sys.argv[1:]]
assert sum(n.get('text') == 'People' for n in people.iter('node')) == 1

def row_top(tree, label):
    for row in tree.iter('node'):
        if row.get('clickable') == 'true' and any(label in n.get('text', '') for n in row.iter('node')):
            return int(re.findall(r'\d+', row.get('bounds'))[1])
    raise AssertionError(label)

assert abs(row_top(all_chats, 'Studio') - row_top(groups, 'Studio')) <= 1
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
python3 - "$RUNNER_TEMP/titles.xml" <<'TITLES'
import re, sys, xml.etree.ElementTree as ET
rows = [(n.get("text", ""), tuple(map(int, re.findall(r"\d+", n.get("bounds")))))
        for n in ET.parse(sys.argv[1]).iter("node")]
clocks = [box for text, box in rows if re.fullmatch(r"\d\d:\d\d", text)]
assert any(text == "Открыть" for text, _ in rows)
for title in ("Загрузка длинного файла завершена", "A long title without any buttons underneath"):
    left, top, right, bottom = next(box for text, box in rows if text == title)
    assert any(right <= x and abs(bottom - end) <= 1 and bottom - top > 2 * (end - y)
               for x, y, _, end in clocks), (title, rows)
    print("Wrapped title and bottom-aligned time:", title)
TITLES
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

# Compare the actual app at 390 dp with the same Russian conversation in all four themes.
# Optional images come from a trusted local mockup. CI uses initials and a generated landscape.
if [[ -n ${SEIKA_REFERENCE_HTML:-} ]]; then
    python3 - "$SEIKA_REFERENCE_HTML" "$app" <<'IMAGES'
import base64, json, pathlib, subprocess, sys
source = pathlib.Path(sys.argv[1]).read_text(encoding="utf-8")
def array(key):
    return json.JSONDecoder().raw_decode(source.split("," + key + "=", 1)[1])[0]
pictures = array("pics")
images = dict(enumerate(array("portraits")[:8]))
images.update({8: pictures[2], "lake": pictures[0]})
for name, data in images.items():
    header, encoded = data.split(",", 1)
    assert header == "data:image/webp;base64"
    subprocess.run(["adb", "exec-in", "run-as", sys.argv[2], "sh", "-c",
                    f"'cat > cache/reference-{name}.webp'"],
                   input=base64.b64decode(encoded, validate=True), check=True)
IMAGES
fi
adb shell wm density 160
adb shell wm size 390x892
adb shell settings put system font_scale 1.0
tap_label() {
    python3 - "$1" "$2" <<'TAP' | xargs adb shell input tap
import re, sys, xml.etree.ElementTree as ET
node = next(n for n in ET.parse(sys.argv[1]).iter("node") if sys.argv[2] in (n.get("text"), n.get("content-desc")))
x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
print((x1+x2)//2, (y1+y2)//2)
TAP
}

read_call() {
    echo "Checking call controls for $1"
    sleep 1
    adb shell uiautomator dump /sdcard/level.xml
    adb exec-out cat /sdcard/level.xml > "$RUNNER_TEMP/level.xml"
    grep -q 'Завершить звонок' "$RUNNER_TEMP/level.xml"
    grep -Fq "text=\"$1\"" "$RUNNER_TEMP/level.xml"
}

drag_volume() {
    python3 - "$RUNNER_TEMP/level.xml" "$1" <<'DRAG' | xargs -r adb shell input swipe
import re, sys, xml.etree.ElementTree as ET
slider, = (n for n in ET.parse(sys.argv[1]).iter("node") if n.get("class") == "android.widget.SeekBar")
x1, y1, x2, y2 = map(int, re.findall(r"\d+", slider.get("bounds")))
y = (y1+y2)//2
print((x1+x2)//2, y, x1 if sys.argv[2] == "min" else x2, y, 400)
DRAG
}

check_directory() {
    local xml="$RUNNER_TEMP/directory.xml"
    sleep 1
    adb shell uiautomator dump /sdcard/directory.xml
    adb exec-out cat /sdcard/directory.xml > "$xml"
    python3 - "$xml" "$1" <<'DIRECTORY'
import re, sys, xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.argv[1]).iter("node"))
texts = [n.get("text") for n in nodes]
assert sys.argv[2] in texts, sys.argv[2]
title = next(n for n in nodes if n.get("text") == "Написать")
assert int(re.findall(r"\d+", title.get("bounds"))[1]) < 90
DIRECTORY
}

adb shell pm grant "$app" android.permission.POST_NOTIFICATIONS
for theme in light dark rose-white rose-black material-light material-dark; do
    screens=(list chat notifications)
    if [[ $theme == dark ]]; then screens+=(call stream); fi
    if [[ $theme == dark || $theme == rose-white ]]; then screens+=(directory); fi
    if [[ $theme == light ]]; then screens+=(profile settings appearance login); fi
    for screen in "${screens[@]}"; do
        name="reference-$screen-$theme"
        if [[ $screen == notifications && $theme == rose-white ]]; then
            adb shell wm size 350x720
            adb shell settings put system font_scale 1.15
        fi
        check_stacks=false
        if [[ $screen == notifications && $theme == light ]]; then check_stacks=true; fi
        adb shell am start -S -W -n "$app/io.github.yrmuq.seika.SampleActivity" \
            --es screen "reference-$screen" --es theme "$theme" --ez checkStacks "$check_stacks"
        sleep 3
        if [[ $check_stacks == true ]]; then sleep 3; fi
        adb shell pidof "$app" || { adb logcat -d -b crash; exit 1; }
        adb shell uiautomator dump /sdcard/reference.xml
        adb exec-out cat /sdcard/reference.xml > "$RUNNER_TEMP/$name.xml"
        adb exec-out screencap -p > "login-$name.png"
        python3 - "$RUNNER_TEMP/$name.xml" "$screen" <<'VERIFY'
import sys, xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.argv[1]).iter("node"))
labels = [node.get(k, "") for node in nodes for k in ("text", "content-desc")]
required = {
    "list": ["Алексей Волков", "Все", "Группы", "Люди", "Боты", "Студия 12", "Лиза Миронова"],
    "chat": ["Лиза Миронова", "Красота! Поедем пораньше?", "Давай в восемь у метро?", "Отправить"],
    "directory": ["Создать", "Все", "Группы", "Люди", "Боты"],
    "call": ["Лиза Миронова", "Громкость собеседника", "Другие действия", "Завершить звонок"],
    "stream": ["Лиза Миронова", "Громкость собеседника", "Громкость трансляции", "Скрыть", "Завершить звонок"],
    "profile": ["Профиль", "Лиза Миронова", "@liza"],
    "settings": ["Настройки", "Алексей Волков", "Оформление", "Безопасность"],
    "notifications": ["Уведомления", "Группировка", "Отправитель"],
    "appearance": ["Оформление", "Rose White", "Rose Black", "Material You"],
    "login": ["Вход в Seika", "Войти"],
}
for label in required[sys.argv[2]]:
    assert any(label in value for value in labels), (sys.argv[1], label, labels)
if sys.argv[2] == "chat":
    assert any(node.get("class") == "android.widget.EditText" and
               "Давай в восемь у метро?" in node.get("text", "") for node in nodes)
VERIFY
        if [[ $screen != profile ]]; then check_status_bar "$name"; fi
        if [[ $screen == notifications && ( $theme == light || $theme == dark || $theme == rose-white ) ]]; then
            tap_label "$RUNNER_TEMP/$name.xml" "Группировка"
            sleep 1
            adb shell uiautomator dump /sdcard/choice.xml
            adb exec-out cat /sdcard/choice.xml > "$RUNNER_TEMP/choice.xml"
            adb exec-out screencap -p > "login-reference-grouping-$theme.png"
            tap_label "$RUNNER_TEMP/choice.xml" "Приложение"
            sleep 1
            adb shell uiautomator dump /sdcard/selected.xml
            adb exec-out cat /sdcard/selected.xml > "$RUNNER_TEMP/selected.xml"
            grep -Fq 'text="Приложение"' "$RUNNER_TEMP/selected.xml"
        fi
        if [[ $screen == directory ]]; then
            echo "Checking directory size, swipe, close and back"
            view="$RUNNER_TEMP/directory.xml"
            tap_label "$RUNNER_TEMP/$name.xml" "Создать"
            check_directory "Лиза Миронова"
            adb exec-out screencap -p > "login-reference-compose-$theme.png"
            tap_label "$view" "Группа"
            check_directory "Студия 12"
            tap_label "$view" "Бот"
            check_directory "Погода"
            adb shell input swipe 180 55 180 640 420
            check_directory "Погода"
            adb exec-out screencap -p > "login-reference-bot-$theme.png"
            tap_label "$view" "Закрыть"
            sleep 1
            adb shell uiautomator dump /sdcard/closed.xml
            adb exec-out cat /sdcard/closed.xml > "$RUNNER_TEMP/closed.xml"
            tap_label "$RUNNER_TEMP/closed.xml" "Создать"
            check_directory "Лиза Миронова"
            adb shell input keyevent BACK
            sleep 1
            adb shell uiautomator dump /sdcard/back.xml
            adb exec-out cat /sdcard/back.xml > "$RUNNER_TEMP/back.xml"
            grep -q 'Алексей Волков' "$RUNNER_TEMP/back.xml"
            tap_label "$RUNNER_TEMP/back.xml" "Люди"
            sleep 1
            adb shell uiautomator dump /sdcard/tab.xml
            adb exec-out cat /sdcard/tab.xml > "$RUNNER_TEMP/tab.xml"
            grep -q 'Лиза Миронова' "$RUNNER_TEMP/tab.xml"
            adb exec-out screencap -p > "login-reference-people-$theme.png"
            echo "Checking short and deliberate top pulls"
            adb shell input swipe 195 280 195 390 410
            sleep 1
            adb shell uiautomator dump /sdcard/short.xml
            adb exec-out cat /sdcard/short.xml > "$RUNNER_TEMP/short.xml"
            if grep -q 'android.widget.EditText' "$RUNNER_TEMP/short.xml"; then exit 1; fi
            adb shell input swipe 195 280 195 540 520
            sleep 1
            adb shell uiautomator dump /sdcard/pulled.xml
            adb exec-out cat /sdcard/pulled.xml > "$RUNNER_TEMP/pulled.xml"
            grep -q 'android.widget.EditText' "$RUNNER_TEMP/pulled.xml"
            adb exec-out screencap -p > "login-reference-search-$theme.png"
            if [[ $theme == rose-white ]]; then
                adb shell wm size 390x892
                adb shell settings put system font_scale 1.0
            fi
        elif [[ $screen == call ]]; then
            tap_label "$RUNNER_TEMP/$name.xml" "Громкость собеседника"
            read_call "100%"
            adb exec-out screencap -p > login-reference-volume-dark.png
        elif [[ $screen == stream ]]; then
            level="$RUNNER_TEMP/level.xml"
            tap_label "$RUNNER_TEMP/$name.xml" "Громкость собеседника"
            read_call "100%"
            drag_volume min
            read_call "0%"
            tap_label "$level" "Громкость трансляции"
            read_call "100%"
            drag_volume max
            read_call "200%"
            adb exec-out screencap -p > login-reference-stream-volume-dark.png
            tap_label "$level" "Скрыть"
            read_call "Вернуть трансляцию"
            if grep -Eq 'Громкость трансляции|android.widget.SeekBar' "$level"; then exit 1; fi
            tap_label "$level" "Вернуть трансляцию"
            read_call "Скрыть"
            tap_label "$level" "Громкость трансляции"
            read_call "200%"
            tap_label "$level" "Громкость собеседника"
            read_call "0%"
        fi
        if [[ $screen == list && ( $theme == light || $theme == dark ) ]]; then
            tap_label "$RUNNER_TEMP/$name.xml" "Алексей Волков"
            sleep 1
            adb shell uiautomator dump /sdcard/account.xml
            adb exec-out cat /sdcard/account.xml > "$RUNNER_TEMP/account.xml"
            grep -q 'Мой аккаунт' "$RUNNER_TEMP/account.xml"
            grep -q 'Настройки' "$RUNNER_TEMP/account.xml"
            adb exec-out screencap -p > "login-reference-account-$theme.png"
            if [[ $theme == dark ]]; then
                tap_label "$RUNNER_TEMP/account.xml" "Настройки"
                sleep 1
                adb shell uiautomator dump /sdcard/menu.xml
                adb exec-out cat /sdcard/menu.xml > "$RUNNER_TEMP/menu.xml"
                grep -q 'Безопасность' "$RUNNER_TEMP/menu.xml"
                adb exec-out screencap -p > login-reference-settings-dark.png
                tap_label "$RUNNER_TEMP/menu.xml" "Оформление"
                sleep 1
                adb shell uiautomator dump /sdcard/appearance.xml
                adb exec-out cat /sdcard/appearance.xml > "$RUNNER_TEMP/appearance.xml"
                grep -q 'Графит' "$RUNNER_TEMP/appearance.xml"
                grep -q 'Material You' "$RUNNER_TEMP/appearance.xml"
                adb exec-out screencap -p > login-reference-appearance-dark.png
                adb shell input keyevent BACK
                sleep 1
            fi
            adb shell input keyevent BACK
            sleep 1
            adb shell uiautomator dump /sdcard/list.xml
            adb exec-out cat /sdcard/list.xml > "$RUNNER_TEMP/list.xml"
            grep -q 'Студия 12' "$RUNNER_TEMP/list.xml"
            if [[ $theme == light ]]; then
                tap_label "$RUNNER_TEMP/list.xml" "Алексей Волков"
                sleep 1
                adb shell uiautomator dump /sdcard/add.xml
                adb exec-out cat /sdcard/add.xml > "$RUNNER_TEMP/add.xml"
                tap_label "$RUNNER_TEMP/add.xml" "Добавить аккаунт"
                sleep 1
                adb shell uiautomator dump /sdcard/signin.xml
                adb exec-out cat /sdcard/signin.xml > "$RUNNER_TEMP/signin.xml"
                grep -q 'Добавить аккаунт' "$RUNNER_TEMP/signin.xml"
                grep -q 'Войти' "$RUNNER_TEMP/signin.xml"
                adb exec-out screencap -p > login-reference-add-light.png
                check_status_bar "add-account-light"
                adb shell input keyevent BACK
                sleep 1
                adb shell uiautomator dump /sdcard/returned.xml
                adb exec-out cat /sdcard/returned.xml > "$RUNNER_TEMP/returned.xml"
                grep -q 'Алексей Волков' "$RUNNER_TEMP/returned.xml"
                grep -q 'Студия 12' "$RUNNER_TEMP/returned.xml"
            fi
        fi
    done
done
