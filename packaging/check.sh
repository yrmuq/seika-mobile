#!/usr/bin/env bash
set -euo pipefail

sdkmanager 'emulator' 'platform-tools' 'platforms;android-37.0' 'build-tools;36.0.0' 'system-images;android-35;google_apis;x86_64'
sudo chown "$(id -u)" /dev/kvm
./gradlew :app:testFullDebugUnitTest :app:testFossDebugUnitTest :app:testFullReleaseUnitTest :app:testFossReleaseUnitTest
bash packaging/smoke.sh
