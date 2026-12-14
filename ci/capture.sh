#!/usr/bin/env bash
set -euo pipefail
mkdir -p artifacts
trap 'echo "Failure on line $LINENO" >> artifacts/failed.log' ERR
adb shell wm size "$1"
adb shell wm density "$2"
adb shell settings put system accelerometer_rotation 0
adb shell settings put secure show_ime_with_hard_keyboard 1
adb install -r -t apks/app-debug.apk
adb install -r -t apks/app-debug-androidTest.apk
for rotation in 0 1; do
  adb shell settings put system user_rotation "$rotation"
  sleep 3
  for theme in LIGHT DARK; do
    output="artifacts/test-$rotation-$theme.log"
    adb shell am instrument -w -e theme "$theme" -e rotation "$rotation" \
      dev.codex.mobile.test/androidx.test.runner.AndroidJUnitRunner | tee "$output"
    adb pull /sdcard/Android/data/dev.codex.mobile/files/screenshots/. artifacts/
    grep -Eq 'OK \([0-9]+ tests?\)' "$output"
  done
done
