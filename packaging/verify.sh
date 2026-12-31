#!/usr/bin/env bash
set -euo pipefail
case "$APP_ID" in
  io.github.yrmuq.seika|io.github.yrmuq.seika.foss) name=Seika ;;
  io.github.yrmuq.seika.dev|io.github.yrmuq.seika.foss.dev) name='Seika dev' ;;
  *) exit 1 ;;
esac
mkdir -p screens
for mode in yes no; do
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell cmd uimode night "$mode"
  adb shell am start -S -W -n "$APP_ID/io.github.yrmuq.seika.Main"
  sleep 6
  # A theme change can leave the emulator showing a system window during the first dump.
  ready=false
  for attempt in {1..5}; do
    adb shell pidof "$APP_ID"
    view="/sdcard/sign-in-$APP_ID-$mode-$attempt.xml"
    if adb shell uiautomator dump "$view" &&
       adb exec-out cat "$view" > "$RUNNER_TEMP/sign-in.xml" &&
       grep -Fq "text=\"Sign in to $name\"" "$RUNNER_TEMP/sign-in.xml"; then
      ready=true
      break
    fi
    if (( attempt < 5 )); then sleep 2; fi
  done
  adb exec-out screencap -p > "screens/$APP_ID-$mode.png"
  if [[ "$ready" != true ]]; then
    echo "Missing sign-in title for $APP_ID (night mode: $mode)" >&2
    exit 1
  fi
done
