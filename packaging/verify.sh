#!/usr/bin/env bash
set -euo pipefail
case "$APP_ID" in
  io.github.yrmuq.seika|io.github.yrmuq.seika.foss) name=Seika ;;
  io.github.yrmuq.seika.dev|io.github.yrmuq.seika.foss.dev) name='Seika dev' ;;
  *) exit 1 ;;
esac
mkdir -p screens
for mode in yes no; do
  adb shell cmd uimode night "$mode"
  adb shell am start -S -W -n "$APP_ID/io.github.yrmuq.seika.Main"
  sleep 6
  adb shell pidof "$APP_ID"
  adb shell uiautomator dump /sdcard/sign-in.xml
  adb exec-out cat /sdcard/sign-in.xml > "$RUNNER_TEMP/sign-in.xml"
  grep -Fq "text=\"Sign in to $name\"" "$RUNNER_TEMP/sign-in.xml"
  adb exec-out screencap -p > "screens/$APP_ID-$mode.png"
done
