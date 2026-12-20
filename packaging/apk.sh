#!/bin/sh
set -eu
mkdir -p dist
./gradlew :app:assembleFullDev
cp app/build/outputs/apk/full/dev/app-full-dev-unsigned.apk dist/Seika-arm64-v8a.apk
if [ "${FOSS:-false}" = true ]; then
    ./gradlew :app:testFossDebugUnitTest :app:assembleFossDev
    cp app/build/outputs/apk/foss/dev/app-foss-dev-unsigned.apk dist/Seika-foss-arm64-v8a.apk
fi
for apk in dist/*.apk; do
    "$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 "$apk"
    unzip -Z1 "$apk" | grep -Fx lib/arm64-v8a/liblkjingle_peerconnection_so.so
done
