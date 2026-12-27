#!/bin/sh
set -eu
mkdir -p dist
./gradlew :app:assembleFullDev
cp app/build/outputs/apk/full/dev/app-full-dev-unsigned.apk dist/Seika-arm64-v8a.apk
if [ "${FOSS:-false}" = true ]; then
    ./gradlew :app:testFossDebugUnitTest :app:assembleFossDev
    cp app/build/outputs/apk/foss/dev/app-foss-dev-unsigned.apk dist/Seika-foss-arm64-v8a.apk
fi
tools="$ANDROID_HOME/build-tools/36.0.0"
for apk in dist/*.apk; do
    case "${apk##*/}" in
        Seika-arm64-v8a.apk) expected=io.github.yrmuq.seika.dev ;;
        Seika-foss-arm64-v8a.apk) expected=io.github.yrmuq.seika.foss.dev ;;
        *) echo "Unexpected APK in development signing inputs" >&2; exit 1 ;;
    esac
    if [ "$("$tools/aapt2" dump packagename "$apk")" != "$expected" ]; then
        echo "Refusing to sign $apk with the development key: expected $expected" >&2
        exit 1
    fi
    manifest=$("$tools/aapt2" dump badging "$apk")
    printf '%s\n' "$manifest" | grep -F "versionName='${DEV_VERSION:-0.0.0-dev.local}'"
    printf '%s\n' "$manifest" | grep -E "^(application-label:|application: label=)'Seika dev'"
    printf '%s\n' "$manifest" | grep -F "versionCode='${GITHUB_RUN_NUMBER:-1}'"
    "$tools/zipalign" -c -P 16 4 "$apk"
    unzip -Z1 "$apk" | grep -Fx lib/arm64-v8a/liblkjingle_peerconnection_so.so
done
