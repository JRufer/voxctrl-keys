#!/usr/bin/env bash
# Installs the debug app and its screenshot code on the connected device or
# emulator, runs ReadmeScreenshots, and copies the PNGs to $1.
# Used by .github/workflows/screenshots.yml; build first with
#   ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
set -euo pipefail

out="${1:-build/screenshots}"
app=ai.voxctrl.keys
mkdir -p "$out"

# A freshly booted emulator often shows "Pixel Launcher isn't responding",
# which dims the screen and takes the touches. No error dialogs, and a moment
# for the launcher to settle.
adb shell settings put global hide_error_dialogs 1
sleep 20
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS
adb shell input keyevent KEYCODE_HOME

adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

# The keyboard on and chosen, so the settings screen shows it ready.
# The input method list can take a moment to see a newly installed keyboard.
ime="$app/$app.VoxKeyboardService"
for _ in $(seq 1 15); do
  list=$(adb shell ime list -a -s)
  grep -q "VoxKeyboardService" <<<"$list" && break
  sleep 2
done
echo "Input methods: $list"
adb shell ime enable "$ime" || echo "Could not enable the keyboard here; ReadmeScreenshots tries again." >&2
adb shell ime set "$ime" || true

# A tidy status bar: fixed clock, full battery, no notifications.
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941
adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false
adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false

result=$(adb shell am instrument -w -e class "$app.ReadmeScreenshots" "$app.test/androidx.test.runner.AndroidJUnitRunner")
echo "$result"

adb exec-out run-as "$app" tar -c -C files screenshots | tar -x -C "$out" --strip-components=1
ls -l "$out"

# The images again as text, for tools that can read a run's log but not its artifacts.
echo "::group::Screenshots as base64"
for f in "$out"/*.png; do
  echo "=== BEGIN $(basename "$f")"
  base64 -w 0 "$f"
  echo
  echo "=== END $(basename "$f")"
done
echo "::endgroup::"

if ! grep -q "^OK (" <<<"$result"; then
  echo "Some screenshots failed; see above." >&2
  exit 1
fi
