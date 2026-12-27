#!/usr/bin/env bash
#
# Install the app and its instrumented tests on the running emulator, run them,
# and print what the player and the fake panel recorded. Fails when a test does.
set -uo pipefail

apk="$(find app/build/outputs/apk/mobile/debug -name '*.apk' | head -1)"
tests="$(find app/build/outputs/apk/androidTest -name '*.apk' | head -1)"
adb install -r -g "$apk"
adb install -r -g "$tests"
adb logcat -G 16M
adb logcat -c
adb shell am instrument -w -r -e shard "${1:-0}" -e shards "${2:-1}" \
  tv.enktel.app.mobile.test/androidx.test.runner.AndroidJUnitRunner | tee /tmp/instrument.txt
echo "--- what happened ---"
adb logcat -d -v raw -s LOOPLAB:I
echo "--- engine ---"
adb logcat -d -v time -s PlayerEngine:I | tail -200
grep -q '^OK (' /tmp/instrument.txt
