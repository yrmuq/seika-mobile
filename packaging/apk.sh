#!/usr/bin/env bash
set -euo pipefail
: "${CODE:?Missing Android version code}" "${VERSION_NAME:?Missing package version}"
case "$VARIANT" in
  dev) export DEV_VERSION="$VERSION_NAME"; suffix=.dev; label='Seika dev' ;;
  release) test "$VERSION_NAME" = "$(cat VERSION)"; suffix=''; label=Seika ;;
  *) exit 1 ;;
esac
flavors=(full)
if [[ "$INCLUDE_FOSS" == true ]]; then flavors+=(foss); fi
tasks=()
for flavor in "${flavors[@]}"; do
  tasks+=(":app:assemble${flavor^}${VARIANT^}")
done
./gradlew -Pabi=arm64-v8a,x86_64 "${tasks[@]}"
tools="$ANDROID_HOME/build-tools/36.0.0"
for flavor in "${flavors[@]}"; do
  app=io.github.yrmuq.seika
  apk=unsigned.apk
  if [[ "$flavor" == foss ]]; then app+=.foss; apk=unsigned-foss.apk; fi
  cp "app/build/outputs/apk/$flavor/$VARIANT/app-$flavor-$VARIANT-unsigned.apk" "$apk"
  test "$("$tools/aapt2" dump packagename "$apk")" = "$app$suffix"
  manifest=$("$tools/aapt2" dump badging "$apk")
  grep -F "versionName='$VERSION_NAME'" <<< "$manifest"
  grep -F "versionCode='$CODE'" <<< "$manifest"
  grep -Fx "application-label:'$label'" <<< "$manifest" || grep -F "application: label='$label'" <<< "$manifest"
  "$tools/zipalign" -c -P 16 4 "$apk"
  for abi in arm64-v8a x86_64; do
    unzip -Z1 "$apk" | grep -Fx "lib/$abi/liblkjingle_peerconnection_so.so"
  done
done
