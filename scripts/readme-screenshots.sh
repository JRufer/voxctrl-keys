#!/usr/bin/env bash
# Installs the debug app and its screenshot code on the connected device or
# emulator, runs ReadmeScreenshots, and copies the PNGs to $1.
# Used by .github/workflows/screenshots.yml; build first with
#   ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
#
# ONLY=assistant takes just the phone-assistant sheet (AssistantScreenshots),
# a few minutes instead of most of an hour. ONLY=neutts takes no screenshots
# and runs just NeuVoiceRun.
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

# Copies the PNGs off the device, and prints them as text for tools that
# can read a run's log but not its artifacts.
pull_screenshots() {
  adb exec-out run-as "$app" tar -c -C files screenshots | tar -x -C "$out" --strip-components=1
  ls -l "$out"
  echo "::group::Screenshots as base64"
  for f in "$out"/*.png; do
    echo "=== BEGIN $(basename "$f")"
    base64 -w 0 "$f"
    echo
    echo "=== END $(basename "$f")"
  done
  echo "::endgroup::"
}

# The phone-assistant sheet over another screen: the keyboard's voice bar
# with only the pill, in the agent's green.
assistant_ok=true
assistant() {
  local prefix="$1" size="$2" night="$3"
  adb shell wm size "$size"
  adb shell wm density 420
  adb shell cmd uimode night "$night"
  sleep 3
  local r
  r=$(adb shell am instrument -w -e class "$app.AssistantScreenshots" -e prefix "$prefix" "$app.test/androidx.test.runner.AndroidJUnitRunner")
  echo "$r"
  grep -q "^OK (" <<<"$r" || assistant_ok=false
}
all_assistants() {
  assistant assistant-cover-dark 1080x2520 yes
  assistant assistant-cover-light 1080x2520 no
  assistant assistant-unfolded-dark 1968x2184 yes
}

# NeuTTS: its library, and when the model's copy can be downloaded, a voice
# made from a sample and speech (NeuVoiceRun).
neutts_ok=true
neutts_run() {
  local r
  adb exec-out run-as "$app" rm -f files/screenshots/neutts-results.txt || true
  r=$(adb shell am instrument -w -e class "$app.NeuVoiceRun" "$app.test/androidx.test.runner.AndroidJUnitRunner")
  echo "$r"
  grep -q "^OK (" <<<"$r" || neutts_ok=false
  echo "::group::NeuTTS results"
  adb exec-out run-as "$app" cat files/screenshots/neutts-results.txt || true
  echo "::endgroup::"
}

if [ "${ONLY:-}" = neutts ]; then
  neutts_run
  adb exec-out run-as "$app" cat files/screenshots/neutts-results.txt > "$out/neutts-results.txt"
  [ "$neutts_ok" = true ] || { echo "NeuTTS did not work as expected; see above." >&2; exit 1; }
  exit 0
fi

if [ "${ONLY:-}" = assistant ]; then
  all_assistants
  adb shell wm size reset
  adb shell wm density reset
  adb shell cmd uimode night no
  pull_screenshots
  [ "$assistant_ok" = true ] || { echo "Some screenshots failed; see above." >&2; exit 1; }
  exit 0
fi

result=$(adb shell am instrument -w -e class "$app.ReadmeScreenshots" "$app.test/androidx.test.runner.AndroidJUnitRunner")
echo "$result"

# On-device transcription: download each model from Hugging Face and run it
# on the sample clip through the Model test page (LocalModelRun). First, so
# the settings screenshots below show the models downloaded.
adb shell wm size 1080x2520
adb shell wm density 420
adb shell cmd uimode night yes
sleep 3
models=$(adb shell am instrument -w -e class "$app.LocalModelRun" "$app.test/androidx.test.runner.AndroidJUnitRunner")
echo "$models"
models_ok=true
grep -q "^OK (" <<<"$models" || models_ok=false
echo "::group::Model results"
adb exec-out run-as "$app" cat files/screenshots/model-results.txt || true
echo "::endgroup::"

# The on-phone reply voice: download Phonon and speak with it (PhoneVoiceRun).
voice=$(adb shell am instrument -w -e class "$app.PhoneVoiceRun" "$app.test/androidx.test.runner.AndroidJUnitRunner")
echo "$voice"
voice_ok=true
grep -q "^OK (" <<<"$voice" || voice_ok=false
echo "::group::Voice results"
adb exec-out run-as "$app" cat files/screenshots/voice-results.txt || true
echo "::endgroup::"

# Pocket TTS: download it, make a voice from a sample, speak (PocketVoiceRun).
pocket=$(adb shell am instrument -w -e class "$app.PocketVoiceRun" "$app.test/androidx.test.runner.AndroidJUnitRunner")
echo "$pocket"
pocket_ok=true
grep -q "^OK (" <<<"$pocket" || pocket_ok=false
echo "::group::Pocket TTS results"
adb exec-out run-as "$app" cat files/screenshots/pocket-results.txt || true
echo "::endgroup::"

neutts_run

# The settings screen at the Galaxy Z Fold's two screen sizes, light and dark:
# the cover screen (1080x2520, about 411 dp wide) and the unfolded inner
# screen (1968x2184, about 750 dp wide: home and the open page side by side).
settings_ok=true
settings() {
  local prefix="$1" size="$2" night="$3"
  adb shell wm size "$size"
  adb shell wm density 420
  adb shell cmd uimode night "$night"
  sleep 3
  local r
  r=$(adb shell am instrument -w -e class "$app.SettingsScreenshots" -e prefix "$prefix" "$app.test/androidx.test.runner.AndroidJUnitRunner")
  echo "$r"
  grep -q "^OK (" <<<"$r" || settings_ok=false
}
settings cover-dark 1080x2520 yes
settings cover-light 1080x2520 no
settings unfolded-dark 1968x2184 yes
settings unfolded-light 1968x2184 no

# Settings → Account on its side too (the cover and unfolded screens in
# landscape): only the account pages, signing in to a stand-in account server.
account() {
  local prefix="$1" size="$2" night="$3"
  adb shell wm size "$size"
  adb shell wm density 420
  adb shell cmd uimode night "$night"
  sleep 3
  local r
  r=$(adb shell am instrument -w -e class "$app.SettingsScreenshots#account" -e prefix "$prefix" "$app.test/androidx.test.runner.AndroidJUnitRunner")
  echo "$r"
  grep -q "^OK (" <<<"$r" || settings_ok=false
}
account cover-landscape-dark 2520x1080 yes
account unfolded-landscape-dark 2184x1968 yes

# The voice bar ("Hold for <agent>" under "Tap to speak") in every Fold
# layout: cover and unfolded screens, upright and on their side, and the
# unfolded screen half open like a book (a bent fold down the middle).
bar() {
  local prefix="$1" size="$2" night="$3" book="${4:-false}"
  adb shell wm size "$size"
  adb shell wm density 420
  adb shell cmd uimode night "$night"
  sleep 3
  local r
  r=$(adb shell am instrument -w -e class "$app.BarScreenshots" -e prefix "$prefix" -e book "$book" "$app.test/androidx.test.runner.AndroidJUnitRunner")
  echo "$r"
  grep -q "^OK (" <<<"$r" || settings_ok=false
}
bar bar-cover-dark 1080x2520 yes
bar bar-cover-light 1080x2520 no
bar bar-cover-landscape-dark 2520x1080 yes
bar bar-unfolded-dark 1968x2184 yes
bar bar-unfolded-landscape-dark 2184x1968 yes
bar bar-book-dark 1968x2184 yes true
all_assistants
adb shell wm size reset
adb shell wm density reset
adb shell cmd uimode night no

pull_screenshots

if ! grep -q "^OK (" <<<"$result" || [ "$settings_ok" != true ] || [ "$assistant_ok" != true ] || [ "$models_ok" != true ] || [ "$voice_ok" != true ] || [ "$pocket_ok" != true ] || [ "$neutts_ok" != true ]; then
  echo "Some screenshots failed; see above." >&2
  exit 1
fi
