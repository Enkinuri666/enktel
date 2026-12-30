#!/usr/bin/env bash
#
# Install the app and its instrumented tests on the running emulator, run them,
# and print what the player and the fake panel recorded. Fails when a test does.
#
# Usage: live-playback.sh [LAB_CASES] [SOAK_MINUTES]
set -uo pipefail
lab="${1:-}"
if [ -n "$lab" ]; then
  what="-e class tv.enktel.app.playback.LongPlayLab -e lab $lab -e soakMin ${2:-100}"
else
  what="-e notClass tv.enktel.app.playback.LongPlayLab"
fi

apk="$(find app/build/outputs/apk/mobile/debug -name '*.apk' | head -1)"
tests="$(find app/build/outputs/apk/androidTest -name '*.apk' | head -1)"
adb install -r -g "$apk"
adb install -r -g "$tests"
adb logcat -G 16M
adb logcat -c
# shellcheck disable=SC2086
adb shell am instrument -w -r $what \
  tv.enktel.app.mobile.test/androidx.test.runner.AndroidJUnitRunner | tee /tmp/instrument.txt
echo "--- what happened ---"
adb logcat -d -v raw -s LiveChannelTest:I LongPlayLab:I
echo "--- engine ---"
adb logcat -d -v time -s PlayerEngine:I | tail -400
grep -q '^OK (' /tmp/instrument.txt
