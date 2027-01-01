# Development Guide

## Requirements

- JDK 17.
- The Android SDK with platform 36 (Android Studio installs it; on the command
  line, `sdkmanager "platforms;android-36"`).
- The NDK and CMake 3.22.1, for on-device transcription's native library
  (`app/src/main/cpp`). The Android Gradle Plugin installs its default NDK
  and the CMake version the first time it needs them, if the SDK licences
  are accepted; or `sdkmanager "ndk;27.0.12077973" "cmake;3.22.1"`.
- `git` on the path: the build clones transcribe.cpp v0.6.0 once into
  `app/build/transcribe.cpp-v0.6.0` and checks its commit, and fetches
  VoxCtrl's `crates/voxctrl-commands` at `VOXCTRL_COMMANDS_COMMIT`
  (gradle.properties) into `build/voxctrl-commands`.
- Rust (`cargo` and `rustup`, stable), for the voice command library
  (`native/voxcommands`, [Voice commands](./voice-commands.md)): the core
  tests build it for the computer they run on, and the app builds it for
  `aarch64-linux-android` and `x86_64-linux-android` with the NDK's clang as
  linker (the build runs `rustup target add` for them). GitHub's runners
  already have Rust.
- `bash`, `make`, `curl`, `unzip`, `python3` and a C++ compiler for the
  computer (clang or gcc), for the NeuTTS library (`native/voxneutts/build.sh`,
  [On-device](./on-device.md#neutts-experimental)): the build clones NeuTTS at
  a pinned commit into `app/build/voxneutts` and builds a small ICU there, once,
  which takes a few minutes.
- Nothing else: Gradle comes from the wrapper.

## Building

```bash
./gradlew :core:test          # unit tests
./gradlew :app:assembleDebug  # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:lintDebug      # Android lint
scripts/build-release.sh      # the signed release APK, in dist/ (needs the signing key)
```

Install on a connected phone with `./gradlew :app:installDebug`, or
`adb install app/build/outputs/apk/debug/app-debug.apk`.

## Project structure

See [Architecture](./architecture.md) for the classes. The build itself:

| File | |
|---|---|
| `settings.gradle.kts` | The two modules and the repositories (Google, Maven Central) |
| `gradle/libs.versions.toml` | Every version in one place |
| `core/build.gradle.kts` | Kotlin/JVM, JUnit 4; fetches `voxctrl-commands` and builds `libvoxcommands` for the tests |
| `gradle.properties` | `VERSION_NAME`, the one place the version is written; `VOXCTRL_COMMANDS_COMMIT` |
| `native/voxcommands/` | The JNI layer (Rust) over VoxCtrl's `voxctrl-commands` crate; `Cargo.lock` pins its one dependency, `jni` |
| `app/build.gradle.kts` | Android application: `compileSdk` 36, `minSdk` 29, release signing from the environment, the native build (arm64-v8a and x86_64) and the transcribe.cpp clone, and `libvoxcommands.so` for each ABI (cargo, the NDK's clang) |
| `app/src/main/cpp/CMakeLists.txt` | transcribe.cpp built for the phone's CPU, and the JNI layer |
| `scripts/build-release.sh` | Builds, signs and verifies the release APK |

## Tests

All tests are in `core/src/test` and run on the JVM.

| Test | Covers |
|---|---|
| `ServerClientTest` | The client against a stand-in HTTP and HTTPS server: probe, upload format, errors, an unreachable server, a pinned certificate, a wrong certificate, a refused downgrade |
| `PairingCodeTest` | Reading and refusing pairing codes; which address wins |
| `EndpointTest` | Address completion, URLs, tailnet / local / public |
| `BarLayoutTest` | The bar on every Galaxy Z Fold 8 screen and posture, and a sweep of widths |
| `KeyboardLayoutTest`, `KeyboardPlacementTest` | The typing keyboard's pages and hit-testing; where it sits for each hand, width and fold |
| `SwipeDecoderTest`, `WordListTest`, `WordPairsTest` | Swipes to words against the real word list and word pairs, including simulated sloppy, corner-cutting and off-the-keys (shifted) swipes over the 1,500 most common words and everyday messages swiped word by word |
| `SwipeInRealField` (app, emulator) | The real keyboard service swiping into a real text field and into a no-suggestions field; run by the "Swipe check" workflow |
| `MisspelledSwipeTest`, `MisspellingsTest`, `SpellingVariantsTest` | Swipes drawn through common misspellings come out as the meant word; real words ("form", "angle") are never read as another word's misspelling; less common words swiped correctly are not taken by a common word's misspelling; the bundled misspellings list reads whole |
| `TypistTest` | Tapping, shift and caps lock, suggestions, next-word predictions, swiping (also in address bars), delete, punctuation spacing, password fields, against a fake text field |
| `LocalModelsTest`, `ModelDownloadTest`, `TranscriptGuardTest`, `WordErrorRateTest`, `ModelTestTest` | On-device transcription: the model list and language rule, downloads against a stand-in Hugging Face (redirect, checksum, resume, refused hosts), the desktop app's loop and silence checks, word error rate, and the Model test page's measures |
| `LiveClipsTest`, `LiveTranscriptTest`, `SoundTagsTest`, `TextJoinerTest`, `WavTest`, `JsonTest`, `CompatibilityTest` | The small rules |

`core/src/test/resources/test-server.p12` is a throwaway self-signed
certificate and key for the HTTPS stand-in (password `changeit`). It protects
nothing; regenerate it with:

```bash
keytool -genkeypair -alias server -keyalg EC -groupname secp256r1 -validity 36500 \
  -dname "CN=voxctrl-server test" -keystore core/src/test/resources/test-server.p12 \
  -storetype PKCS12 -storepass changeit -keypass changeit
```

The `app` module has no automated tests yet. Its logic is kept thin on
purpose: anything that can be tested is moved to `core`.

The typing tests read the committed word list and word pairs,
`app/src/main/assets/words_en.txt` and `bigrams_en.txt` (the `core` test
task is given their paths). To change the list, edit and rerun
`scripts/build-wordlist.py` (it needs Python with `wordfreq` and the
`wordlist-english` npm package; the commands are at the top of the script),
then `scripts/build-bigrams.py`, which keeps only pairs of listed words, and
commit the results; never edit either by hand.

## What is verified

Be precise about this when changing or releasing anything.

| | Status |
|---|---|
| `core` logic | Unit-tested, run in CI on every push and pull request |
| The app compiles, passes lint and packages into an APK | CI |
| The release build script signs an APK and its signature verifies | CI, with a throwaway key on every pull request |
| The Release workflow with the real key: signing, and publishing the release | Drafts run for 0.1.0 to 0.6.1; publishing straight from the workflow is new in 0.6.2 |
| The keyboard on a real phone | **Partly.** Seen on a Galaxy Z Fold 8 cover screen with 0.1.0: the bar shows, the server's status shows, and a dictation was typed into the app's Try it box. Not yet confirmed: live text, other apps, switching keyboards, Retry |
| The bar on a Galaxy Z Fold 8 | Cover screen upright seen. The fix for the row overlapping the system's navigation strip (0.1.1) and every other screen and posture are **not yet seen on the device**. [The Keyboard Bar](./ui.md#galaxy-z-fold-8) has the list |
| Privacy and about, redrawn (0.46.1) | The page alone was drawn in Robolectric (Android 14), light and dark, 411 and 450 dp wide, and at 360 dp with 1.5x text. `SettingsScreenshots` on the CI emulator opens it. **Not yet seen on a phone** |
| Recording notes and Browse skills (0.46.0) | `core`: `RecordedNoteTest` (where a recording is cut, how a transcript is split, that a retry asks only for what is missing, the store, the Markdown) and `HostedAgentTest` (the gallery, notes and to-do requests). The app: run once in Robolectric against a stand-in server with made-up audio (a minute recorded, stopped, transcribed through the server, written up, a to-do added, shared; a refusal then retried; silence; adding a skill), **not in CI**. **Not run on a phone or an emulator**: recording with the screen off, the speed of the phone's own models on a long recording, and the real service, which does not offer either yet |
| Scheduled skills, To-dos and Past conversations (0.47.0) | `core`: `SkillScheduleTest` (cron lines, the next time across a weekend and a clock change, once per time, late and failed starts), `DailyListsTest`, `HostedAgentTest` (a scheduled run: its own conversation, approvals denied) and `SealedSessionTest` (the to-do and conversation requests through the encrypted session). The app: run once in Robolectric (Android 14) against a stand-in agent, **not in CI**: a schedule set, its alarm fired, one run and one notification, the tap; an agent that is down, then too late; a slow run; the to-do and conversation pages. **Not yet run on a phone**: whether a locked, idle phone runs it on time (a weekday 8:00 briefing for a week is the test) and Samsung's battery limits |
| Assistant sheet uses the phone's dictation model (0.49.1) | Android code only, built and linted by CI. **Not run on a phone**: a question asked in the sheet with dictation on this phone and no server that answers |
| Signed approvals (0.49.0) | `core`: `ApprovalsTest`, against the same signed lists as the desktop's `voxagent-client` tests: real `ssh-keygen` signatures, and a security key's made in software that `ssh-keygen -Y verify` accepts. It checks what is refused (changed text, an unknown key, another namespace, no touch, too long, no compose hash), expiry, withdrawal, that an older list never comes back, when the list is asked for, and that a failed quote is checked again with a newer list. Run on a desktop JVM. **Not run**: the fetch from GitHub in `ServerClient`, against the real service, with a real security key, or on a phone. **The app was not built where this was written** (CI builds and lints it) |
| Synced words (0.48.0) | `core`: `WordSyncTest` (combining, with the cases the desktop app is tested with; another device saving first; an emptied account; the limits) and `SealedSessionTest` (both calls through the encrypted session). The app: run once in Robolectric (Android 14) against a stand-in agent, **not in CI**: combining, a word added, removed and arriving, a change typed while a word arrives and while a sync runs, an agent that is down, turning it off. **Not yet run on a phone**, nor with the desktop app against the real service |
| Vox AI Agent split into pages, one pause setting (0.45.0) | `core`: `PauseSendTest` (the two old pause settings made into one). The pages: `SettingsScreenshots` on the CI emulator opens every page under Vox AI Agent, goes back up from Skills, opens a Learn more, and checks the reply voice, the skills and the lock on a sub-page against a stand-in agent. **Not run on a phone**, and not against a real agent |
| Where dictation runs, one page (0.44.0) | `core`: `DictationPlaceTest` (the choice, when dictation counts as ready, a pairing code against the saved address, a paired server's new name). The page: `SettingsScreenshots#place` on the CI emulator chooses the server, pairs with a stand-in through the one box and reads home's Dictation line. **Not run on a phone**, and not against a real server |
| Phone actions: calls, texts, events, directions (0.43.0) | `core`: `PhoneActionsTest` checks which actions are offered, that numbers, messages and event times are checked on the phone (bad ones refused), the phone-built questions, event times in the phone's zone (default one hour; all-day at UTC midnight, end exclusive) and the maps links for Google Maps, Waze and other apps. `HostedAgentTest` checks the run offers `phone_actions`, that directions are opened on the turn and answered, that calls and texts are passed on to the keyboard and a switched-off one is marked not allowed, and that switched-off directions are refused. voxagent: `m9_phone_actions` (approval after the action, nothing before the yes, a no closes it, directions without approval). **`PhoneActionRunner` (placing the call, the messaging and calendar intents, the calendar insert, opening the maps app), the confirmation in `AgentConversation` and the Phone actions switches were not built or run where this was written** (CI builds and lints them), **not run on a phone**, and not tried against a live voxagent |
| Phone signals, calendar and contacts (0.42.0) | `core`: `HostedAgentTest` passes a `calendar` request's `query` (days clamped to 7) to the reader and answers `contacts`, checks the calendar range starts at local midnight, the calendar JSON (local times, all-day dates, no attendees, under 4,000 bytes with `more`) and the contacts JSON (5 at most, labelled values, no repeats). voxagent: `m9_phone` checks the query, that calendar taints the run and contacts do not. **`PhoneReader.calendar` and `.contacts` (the `CalendarContract` and `ContactsContract` queries) and the two switches were not built or run where this was written** (CI builds and lints them), **not run on a phone** |
| Phone signals, phone's status and app and field type (0.41.0) | `core`: `HostedAgentTest` checks the field sentence for Gmail, Chrome's search box, Signal and the dialer, that password fields send nothing, that it ends the run's `instructions`, and the `device` answer JSON. voxagent: `m9_phone` asks for `device` and reads it back. **`PhoneReader.device` and `TextField.info` (battery, network, Do Not Disturb, app name) were not built or run where this was written** (CI builds and lints them), **not run on a phone** |
| Phone signals, location (0.40.0) | `core`: `HostedAgentTest` runs a turn against a stand-in that sends `phone_context.request`, checks the run offers `phone_context: ["location"]` and `locale`, that the answer is the rounded JSON, that a kind not offered is refused "off", and that `PhoneUsed` is reported once. voxagent's side has its own tests (voxctrl-cloud `m9_phone`). **`PhoneReader` (the location fix and geocoder) was not built or run where this was written** (CI builds and lints it), **not run on a phone**, and not tried against a live voxagent |
| Hardware attestation, TDX (0.39.0) | `core`: `TdxTest` verifies Intel's sample TDX quote with its collateral (from dcap-qvl 0.7.1) to the same result dcap-qvl gives (`UpToDate`, no advisories), refuses a tampered quote, expired collateral and a forged TCB info, matches the published list and the session's report data, replays dstack's sample event log (CC0) to its RTMR3 and compose hash, and reproduces dstack's V2 canonical JSON strings; `SealedSessionTest` refuses a TDX quote that does not check out before the key is sent. Run on a desktop JVM. **Not run against a real service's quote with live collateral from Intel's PCS** (the fetch in `ServerClient` is not exercised by tests), **the app was not built where this was written** (CI builds and lints it; Android's ECDSA and X.509 classes are used, not checked here), and **not run on a phone** |
| Devices for a hosted agent's data key (0.38.0) | `core`: `DeviceCodesTest` (against voxagent-crypto's `devices` vectors), `AccountKeysTest`, `SealedSessionTest`, `ServerClientTest`, `HostedAgentTest`, `VoxagentCryptoTest` on a desktop JVM. **The app was not built where this was written** (CI builds and lints it). **Not run on a phone**, and not against a real service: the Keystore-kept device key, the Devices card, approving with the desktop app |
| "Write …" (0.35.0; the "Talk straight to the agent" switch it came with was removed in 0.36.0) | `core`: `FieldCommandTest` (`Write`, after the wake phrase too) and the rest of `core` (395 tests) on a desktop JVM against VoxCtrl at the pinned commit, and the native crate's tests. **The app was not built where this was written** (no Android SDK; CI builds and lints it). **Not run on a phone**: "Write …" typing into a real field |
| Send after a pause (0.34.0) | When a pause sends is `PauseSendTest` in `core` (speech then 2 s of quiet, shorter pauses, nothing said, a click, loud noise, uneven chunks). **Not run on a phone**: whether `SPEECH_LEVEL` separates speech from a real room's quiet, the keyboard and the assistant sheet sending by themselves, and the settings page were not tried; the app was built and linted by CI only |
| Hands-free conversations with the agent (0.32.0): the pause, talking over a reply through the echo canceller | Segmenter and JNI checks in `HandsFreeTest` and the native tests. **Not run on a phone**: the call microphone, the echo canceller and talking over a reply are untried |
| Editing selected text by voice (0.52.0) | `core`: `FieldCommandTest`, `FieldTextTest`, `ScratchThatTest`, `HostedAgentTest`, `ServerClientTest`. Reading and replacing a selection in a real field is compiled and linted in CI only. **Not run on a phone** |
| Names and jargon on the phone, "scratch that", voice shortcuts (0.51.0) | `core`: `NameFixerTest` (with the real word list), `ScratchThatTest`, `ShortcutsTest`. The Voice shortcuts page and typing into a real field are compiled and linted in CI only. **Not run on a phone** |
| Against a real `voxctrl-server` | Seen working once, as above. The stand-in server in the tests is written from the server's source and documentation |
| The live-clip header, `Server busy` and the contract check (0.1.2) | `core` unit tests against the stand-in server. **Not yet seen** on a phone or against a real 0.9.20 server |
| The typing keyboard (0.2.0) | Its rules (keys, placement, swipe decoding, editing) are `core` unit tests. The app's own layouts and views were rendered off-device (Robolectric) at 412 dp and 816 dp, collapsed, expanded, swiping, left- and right-handed and in book posture, while it was built; that render is not part of the repository. **Not yet run on a phone**: real touches and swipes, the swipe accuracy of a real finger, typing into other apps, TalkBack, and the cursor-tracking in `onUpdateSelection` are all unconfirmed |

| Voice isolation (0.3.0) | The client id, the three `/v1/voice-sample` calls and the sample check are `core` unit tests against the stand-in server. `core`'s `ServerClient` was also run on a JVM against a real `voxctrl-server` 0.9.25 build (Whisper base.en): enroll, status, a two-voice recording transcribed with only the enrolled voice, a recording of only the other voice coming back empty, and delete. **Not yet run on a phone**: recording the sample with `AudioRecord`, the settings section, and the keyboard's own dictations with the switch on |

| Agent conversations (0.5.0) | `core`: the command rules (`AgentCommandTest`, the desktop app's cases), speakable text (`SpeakableTest`), reading a WAV reply, and the agent and speech calls against the stand-in server (`ServerClientTest`). The server side is tested in the VoxCtrl repository against a stand-in Hermes. **Not yet run on a phone, and not against a real server or a real Hermes**: the panel and the pill's reply indicator, the floating bubble and its permission, speech playback and audio focus, approvals, the reply window's timing |
| Wake phrase recognition (0.5.1) | `core`: the recognition prompt (`RecognitionPromptTest`) and the looser wake phrase rule (`AgentCommandTest`). **Not yet tried by voice**: whether the prompt changes what a real whisper.cpp server writes for "Hey Vox", and which words Parakeet actually writes for it. The accepted mishearings are educated guesses until someone reports real ones |
| Key click and swipe trail (0.5.5) | `core`: the trail's geometry (`SwipeTrailTest`: it ends under the finger, smooths jitter, rounds corners, fades with age and after the lift). Compiles and passes lint in CI. **Not yet run on a phone**: how firm the Firm and Standard clicks feel, that the phone's touch-vibration setting still turns them down or off, and how the trail looks and keeps up under a real finger |
| Speech failures shown (0.5.3) | Nothing beyond the build: no test covers the player, which needs Android's audio. **Not yet run on a phone** |
| Tap to dictate, hold for the agent; no tap from a grey press (0.24.0) | `core`: the press rules (`PillPressTest`: a quick press taps, 0.4 s holds, a press begun while grey never taps and becomes a hold once the pill is ready), on a desktop JVM. **The app was not built where this was written** (no Android SDK; CI builds and lints it). **Not yet run on a phone**: the 0.4 s hold under a real thumb and its click, the grey-moment press after "Didn't catch that", and TalkBack's long press |
| Hold for the agent, and no Enter on the bar (0.13.0) | `core`: the bar's widths without Enter (`BarLayoutTest`), on a desktop JVM. The bar was drawn by `BarScreenshots` on an emulator at the Fold 8's cover and unfolded sizes, upright and on their side, and unfolded with a bent fold (Screenshots workflow). **Not yet run on a phone**: the hold under a real thumb, the hold's click and its release sending to the agent, the held reply opening no reply window, and TalkBack's long press |
| Agent mode (0.5.2); removed in 0.24.0 | Replaced by tap to dictate, hold for the agent |
| Typing the agent's words (0.7.0) | `core`: the request rules (`FieldCommandTest`, the desktop app's cases), cleaning and placing the text (`FieldTextTest`), and `deliver` and `field` on a turn against the stand-in server (`ServerClientTest`), run on a desktop JVM. The server side is tested in the VoxCtrl repository against a stand-in Hermes. **The app was not built where this was written** (CI builds and lints it), and **nothing has been run on a phone**: typing into real apps, reading a field with `getExtractedText`, replacing text with `setSelection`, the panel's new states, and whether a real agent's type-only replies come back clean |
| The agent's markers (0.7.1) | `core`: reading `[[type]]` and `[[rewrite]]` (`FieldMarkerTest`, the desktop app's cases) and `field_access` on a turn (`ServerClientTest`), on a desktop JVM. The server's instruction to the agent is tested in the VoxCtrl repository against a stand-in Hermes. **Not built here and not run on a phone**: holding speech until the marker is known, and whether a real Hermes follows the instruction for requests in its own words |
| Closing the panel while the agent talks (0.7.2) | Nothing beyond the build: the change is in the app's conversation and panel, which no JVM test covers. **Not built here and not run on a phone**: the ×, the bubble and sheet closing, speech stopping at once, and the next turn carrying on from the unheard reply |
| Sound tags left out (0.7.3) | `core`: `SoundTagsTest` and a silent answer through `ServerClientTest`, run in CI only (the sandbox this was written in could not download the build tools). **Not yet run on a phone against a whisper.cpp server** |
| Hosted agents (0.8.0) | `core`: the Runs API calls, event translation, stream resume and status polling, 429 messages, approvals, tool results, the usage meter, the session rules and the instructions (copied from the desktop app) are `HostedAgentTest`, against a stand-in written from voxagent's design doc and its `voxagent-api` crate, run on a desktop JVM. **The app was not built where this was written** (no Android SDK; CI builds and lints it). **Not yet run on a phone, and not against a real voxagent**: the settings section and usage meter on every Fold 8 screen, the clipboard local action, the test-service note on the panel, and the assistant sheet with a hosted agent. Sealed transport came in 0.9.0 (next row) |
| Save and test result (0.9.1) | `core`: the checks before sending and the reasons (`HostedCheckTest`), and an `http://` address answered by an HTTPS proxy's plain 400 (`SealedSessionTest`), on a desktop JVM. The 0.9.0 client was also run, from a desktop JVM, against a real dev-mode voxagent built from voxctrl-cloud main (with sealed sessions and test attestation) using a tester token signed like voxops's and a static key: status, the encrypted session, the usage meter and a turn reaching the model call all worked; the trust switch off refused the service before the key was sent. **Not built here and not run on a phone**: the green and red line on every Fold 8 screen, and how TalkBack reads it |
| Stopping the agent talking (0.21.1) | `core`: what a press of Stop does (`StopPressTest`: the first press on a spoken turn only silences it, between sentences too; the second, or one with nothing to hear, stops the run), on a desktop JVM through a scratch build of that one file (the full `core` build was not run here). **The app part was not built where this was written** (CI builds and lints it), and **nothing has been run on a phone**: the mic press silencing either voice (on the phone and the server's), a tap on the reply putting it away, and a dictation started while the agent talks |
| Reminders and timers (0.21.0) | `core`: reading the hosted agent's tasks and the server's list into reminders, lateness and order (`ReminderTest`), and both calls against the stand-ins (`HostedAgentTest`, `ServerClientTest`), on a desktop JVM. **The app part was not built where this was written** (CI builds and lints it), and **nothing has been run on a phone**: the alarms going off on time, the notification and its sound, the permission prompt, the 15-minute check and the alarms coming back after a restart |
| The agent knows the time (0.20.0) | `core`: the time zone and its offset (summer time, half-hour zones, odd values dropped) and the two fields on a hosted run and a server turn (`HostedAgentTest`, `ServerClientTest`), on a desktop JVM. The server and hosted-agent sides are tested in their own repositories. **Not built here and not run on a phone**, and not yet asked of a real agent |
| Setup links (0.10.0, server address in 0.10.1) | `core`: reading and refusing links and codes (`SetupLinkTest`), on a desktop JVM, and a link made by the VoxCtrl dashboard (voxops demo) read correctly. **Not built here and not run on a phone**: opening `voxkeys://setup#…` from a browser, a chat app or a QR scanner, the confirmation dialog, and the fields being filled in and tested |
| Reply voice picker and upload (0.11.0) | `core`: `speechOffer`, `voices`, `putVoice`, `deleteVoice`, `agentVoice` and `setAgentVoice`, the 403 from an older server, and the picker's choices, names and engine choice (`ReplyVoiceTest`), against a stand-in written from the VoxCtrl server's `http.rs`, on a desktop JVM. The server side (1.0.16) is tested in the VoxCtrl repository. **Not built here and not run on a phone**: the settings section, recording, the file picker, and a reply heard in an uploaded voice |
| Reply voice box label and Play a sample (0.14.2) | On the CI emulator (API 34), `SettingsScreenshots` checked that the box shows the voice the stand-in server has set ("Kokoro: af_heart") with a non-zero width, at Fold cover and unfolded sizes, light and dark. The old code was not run against that check, so the cause of the blank box is not confirmed. **Not run on a phone**, and the sample was not heard |
| Voice clip transcribed without isolation; empty speech reported (0.14.3) | `core`: `Wav.isEmptySpeech` (`WavTest`) on a desktop JVM. **Not built here and not run on a phone or against a real speech engine**: the cause of the silent sample for the reported clip was not reproduced, and the new message was not seen |
| Commands on your PC (0.27.0; readable names 0.27.1) | `core`: reading the PC's targets and offering them as `PC: <label>`, with the id fallbacks and the mapping back to ids (`RemotePcTest`), the command and its outcome and refusals against a stand-in written from voxops' `remote.rs`, the 30-second cache, and the PC's targets declared after the phone's own on a hosted run (`HostedAgentTest`), on a desktop JVM. The voxops side was tested end to end in voxctrl-cloud. **Not built here** (CI builds and lints the app) and **not run on a phone, against a real voxops or with a real PC** |
| A long list of PC commands (0.52.3) | `core`: 300 PC targets sent whole to a stand-in agent that says it takes 512, 32 to one that doesn't say, and 32 on a second try to one that refuses after all (`HostedAgentTest`), on a desktop JVM. **Not run on a phone or with a real PC** |
| Dictation streamed while recording (0.33.0) | `core`: the streamed request (every chunk in order, the `0xFFFFFFFF` WAV header, prompt and language), a server answering 411 asking for the whole recording, a wrong key not sent again, an abort stopping the upload at once, nothing listening, and the stall rule (`ServerClientTest`, `AudioFeedTest`), on a desktop JVM through a scratch build (the full `core` build was not run here). The header matches the desktop app's `create_streaming_wav_header` byte for byte. **The app part was not built where this was written** (CI builds and lints it). **Not run on a phone or against a real `voxctrl-server`**: the stream through Android's `HttpURLConnection`, the fallback to a whole upload, and the time saved with voice isolation on |
| Account sign-in (0.16.0) | `core`: the account calls against a stand-in written from voxops' `accounts.rs` (sign in, wrong password, an ended session, rename, change password, sign out, a paused account, a server without accounts), what signing in changes and signing out restores, the address and name rules, renewal timing and when a refused token is renewed (`AccountTest`), on a desktop JVM. **The app was not built where this was written** (CI builds and lints it). `SettingsScreenshots#account` signs in through the Account page to a stand-in account server on the CI emulator, checks the settings it applies and that signing out restores them, and draws the pages at every Fold 8 size (cover and unfolded, light and dark, and on their side); it passed on all of them in PR 44's Screenshots run. **Not run on a phone or against a real voxops**: renewal from the keyboard, the agent's name reaching the desktop app, password managers filling the form |
| Reply voice on this phone, own voices (0.18.0) | `core`: the model and voice files and their pins, the voice choice (default, catalog, own) and when the phone speaks (`PhononTest`), and the account voice calls against a stand-in written from voxops' `voices.rs` (`AccountVoicesTest`), on a desktop JVM. The JNI library was built for the desktop host where this was written; the same `ptts` 0.8.5 and model spoke on a CI runner in VoxCtrl PR 270, and the spike (PR 46) ran it on the CI emulator. **The app was not built where this was written** (CI builds and lints it); `PhoneVoiceRun` in the Screenshots workflow downloads the model and speaks on the emulator. **Not run on a phone, and not against a real voxops or Gradium**: speed on the Fold, playback through `AudioTrack`, recording an own voice, and the settings page on every Fold 8 screen |
| Pocket TTS and voices made on the phone (0.22.0) | `core`: the files and their pins, the config, the voice choice, the sample limits and the engine setting (`PocketTtsTest`). The mirror's weights were compared tensor by tensor with Kyutai's ungated file on CI (all non-encoder tensors identical, encoder non-zero). The JNI additions were type-checked (`cargo check`) for the desktop host where this was written. **The app was not built where this was written** (CI builds, lints and runs `PocketVoiceRun` on the emulator: download, a short sample refused, a voice made from `jfk.wav`, speech in a catalog voice and the new one, reload); it passed on the CI emulator for 0.22.0 (0.8x to 1.6x real time there, against Phonon's 1.5x to 2.5x). **Not run on a phone**: speed and memory on the Fold, the settings page by hand, a real recording, and whether the copied voice sounds like the speaker |
| NeuTTS, experimental (0.50.0) | `core`: the files and pins, voices, languages, cutting a sample in a pause, splitting long text and the kept words (`NeuTtsTest`). CI builds the native library for the phone's ABIs. `NeuVoiceRun` passed on the CI emulator (2026-12-26, x86-64 with AVX2): the library loads, reports no usage and refuses a missing model; the model downloads from this project's copy; `jfk.wav` is cut to 8.1 s, its words are written down by Moonshine small, and a voice is made from them (7.0 s with loading the model); Amelia and the new voice speak a sentence that Moonshine hears back without a wrong word (7.7x and 8.3x real time, first audio after 154 and 141 ms), and Lena speaks German (only checked for sound). **Not run on a phone**: speed and memory on the Fold, the settings page by hand, a real recording, and whether a copied voice sounds like the speaker |
| NeuTTS: choosing a file, and voices saved for Pocket TTS (0.50.1) | `core`: the kept words and where a voice came from, and cutting a sample that fills the limit (`NeuTtsTest`). `NeuVoiceRun` presses the settings page's buttons on the emulator: the missing consent is said on the screen, a 10 MB WAV handed over by a stand-in file picker becomes a voice, and a recording saved for Pocket TTS does. **Not run on a phone**, nor with Android's own file picker |
| Memory card (0.31.0) | `core`: reading and saving the memory file through a hosted agent (`HostedAgentTest`: the request, its body with Windows line ends as `\n`, too long refused before sending) and through the VoxCtrl server's `/v1/agent/memory` (`ServerClientTest`, including "too old" from a server without it), on a desktop JVM through a scratch Gradle build (the Android plugin can't be fetched here). **Not built here, not run on a phone or emulator, and not tried against a real agent**: the card itself is only compiled and linted by CI |
| soul.md editor (0.19.0) | `core`: reading and saving the soul.md through a hosted agent (`HostedAgentTest`: the request, its body, the length counted as the service counts it and refused before sending, blank back to the default) and through the VoxCtrl server's `/v1/agent/soul` (`ServerClientTest`, and "too old" from a server without it), against stand-ins written from voxagent's `data.rs` and VoxCtrl's `http.rs`, on a desktop JVM. The service side (voxctrl-cloud) and the server and desktop side (VoxCtrl 1.0.23) are tested in their repositories. **The app was not built where this was written** (no Android SDK; CI builds and lints it). **Not run on a phone or emulator, and not against a real voxagent**: the box, Open file, Reload appearing on an edit, and the next turn sounding different |
| Back up your agent: Export all and Import (0.30.0) | `core`: the import body (conversations dropped, non-exports and over 1 MB refused before sending), the report and its summary, the file name and `Json.write` (`AgentBackupTest`); export and import through a hosted agent (`HostedAgentTest`) and through the VoxCtrl server (`ServerClientTest`), against the stand-ins, on a desktop JVM. **Not built here** (CI builds and lints the app) **and not run on a phone**: the file pickers, writing the file and the card were not seen, and not tried against a real voxagent |
| Skills list and editor (0.23.0) | `core`: listing, opening, creating and saving skills through a hosted agent (`HostedAgentTest`: the requests and bodies, `expected_version`, Windows line ends, the agent's refusals for a stale save, a taken name and a deleted skill, and empty / over 16 KB / bad ids refused before sending) and through the VoxCtrl server's `/v1/agent/skills` (`ServerClientTest`, the server's 502 refusal passed on, and "too old" from a server without it), against stand-ins written from voxagent's `skills.rs` and VoxCtrl's `http.rs`, on a desktop JVM. `SettingsScreenshots` checks the stand-in's two skills are in the dropdown and the first one's text is in the box on the Agent page, and captures `agent-skills` (CI only). **The app was not built where this was written** (no Android SDK; CI builds and lints it). **Not run on a phone, and not against a real voxagent**: picking from the dropdown, New skill, Save skill, Discard and the agent using a saved skill |
| Renamed agent shown on the keyboard at once (0.15.1) | Android code only (no `core` logic changed). Built and linted by CI. **Not run on a phone or emulator**: the keyboard redrawing on a rename was not seen |
| Final upload not queued behind a live clip (0.10.2) | **Nothing run.** A change of thread in the app only; not built here (CI builds and lints it) and not timed on a phone |
| Sealed transport (0.9.0) | `core`: every voxagent-crypto test vector (content, wrapped keys, the session handshake and sealed frames, from `JRufer/voxagent-client` at `ec5c042`) is reproduced and opened by `VoxagentCryptoTest`, with HChaCha20 also checked against the XChaCha draft's vector. The handshake, test-quote check (refused unless "Trust test attestation" is on), sealed requests and event streams, `session_unknown` retry, replay refusal and the refusals (hardware quote, unbound quote, production with a test quote) are `SealedSessionTest`, against a stand-in enclave written from voxagent's `sealed.rs` that opens what the keyboard seals. Run on a desktop JVM. **Not run against a real voxagent** (the stand-in is not the service), **the app was not built where this was written** (CI builds and lints it; Bouncy Castle on Android is checked only by that build), and **not run on a phone**: the new settings switch and panel notes on every Fold 8 screen, and how long a handshake takes on a phone |
| On-device transcription and Model test (0.14.0) | `core`: the model list, downloads against a stand-in Hugging Face, the loop and silence checks (the desktop app's cases), word error rate and the test page's arithmetic, on a desktop JVM. CI builds the native library for arm64 and x86-64 and lints. On the CI emulator (x86-64, Android 14), `LocalModelRun` downloaded all three models from Hugging Face (checksums matched) and ran each on the sample clip through the Model test page: all three transcribed it with 0% WER ([On-device transcription](./on-device.md#checked-on-the-emulator) has the numbers), and both pages were drawn at the Fold 8's cover and unfolded sizes. **Not run on a phone**: the arm64 build itself, speed and memory on a real phone, a dictation through the keyboard (live text, the final run stopping a live clip), recording on the Model test page, and memory pressure |
| Hands-free "send" (0.28.0) | `core`: `HandsFreeTest` ran the whole shared corpus (every never-send and send line), the segmenter cutting a part and the in-order release through the JNI library built for the desktop host, on a desktop JVM through a scratch build of the hands-free files (the full `core` build was not run here). The rules themselves are tested in the VoxCtrl repository. **The app was not built where this was written** (no Android SDK; CI builds and lints it), and **nothing has been run on a phone**: the island check with a real model, the timing of "Sending…", parts typed while the mic stays on, and false sends in real speech |
| Assistant sheet hears the microphone with no text field (0.35.1) | Android code only. The cause was read from Android 15's source (AppOps foreground-only microphone; the session binding passes no microphone capability; the sheet's window lets a microphone foreground service start). Built and linted by CI only. **Not run on a phone**: the sheet recording real sound with no field focused, the notification, and the "no sound" message |
| The assistant sheet as the keyboard's bar (0.27.3) | Android code only. `AssistantScreenshots` drew the sheet (its layout and `assistantBar`, put in each state by the test) on the CI emulator at the Fold 8's cover and unfolded sizes; see the PR for the run. **Not run on a phone**: the sheet called up from the side button, and the real session moving between the states |
| The phone assistant (0.5.0) | Compiles and passes lint. **Nothing else is verified.** Whether Android lists the app as a digital assistant once the switch is on, the sheet, listening that runs until the tap (0.27.2; the rule is `AssistantListeningTest` in `core`), and the side-button behaviour on the Galaxy Z Fold 8 have not been run on any device |
| Contextual swipe decoding and next words (0.6.0) | `core`: the decoder against simulated straight and corner-cutting swipes and swiped messages (`SwipeDecoderTest`), the word pairs (`WordPairsTest`) and the strip's completions and next words (`TypistTest`), run on a desktop JVM; `core` only, since the app was not built where this was written (CI builds it). **Not yet run on a phone**: real swiping accuracy, how fast decoding is on the phone, next words in real apps and the cursor-move rule that puts them away |
| Swiping in address bars and no-suggestion fields (0.15.2) | `core`: `TypistTest`. On the CI emulator, `SwipeInRealField` (workflow "Swipe check") runs the real keyboard service and injects a swipe for "hello" into a message field and into a field that asks for no suggestions; see the PR for its result. **Not yet run on a phone**: Chrome's address bar itself |
| Misspelled swipes (0.15.0) | `core`: the decoder against simulated quick-finger swipes of 79 common misspellings, the 1,500 most common words, 500 less common words and swiped messages (`MisspelledSwipeTest`, `SwipeDecoderTest`), run on a desktop JVM (`core` only; the app was not built where this was written, CI builds it). **Not yet run on a phone**: whether real misspelled swipes come out right, how long decoding takes on a phone (about 3.4 ms per swipe on a desktop JVM, up from about 0.8 ms), and how long the keyboard takes to read the extra list when it starts |
| Double space for a full stop, 1.1 s and apps that do not report their text (0.15.3) | `core`: `TypistTest` (after typed, swiped and picked words, in a field that reports no text, a letter between the taps). **Not yet run on a phone** |
| Space bar (0.5.7): no second space after a picked suggestion, double space for a full stop | `core`: `TypistTest`. **Not yet run on a phone**: whether 0.4 s suits a real thumb |
| "Hey <agent name>", shared voice command rules (0.17.0) | `core`: the JNI library built from VoxCtrl's `voxctrl-commands` (at the pinned commit, VoxCtrl 1.0.21's merge) for the desktop JVM, and every `core` test run against it, including `AgentCommandTest`, `FieldCommandTest`, `RecognitionPromptTest` and `HostedAgentTest` (the name sentence in a hosted turn's instructions). The rules themselves are the crate's tests in VoxCtrl. `native/voxcommands` was type-checked for `aarch64-linux-android`. **The app was not built where this was written** (no Android SDK; CI builds the Android libraries and lints). **Not run on a phone or emulator**: the library loading in the APK, "Hey Carl" by voice, Also heard as, and the "Agent" placeholder being cleared on upgrade |
| Updates (0.5.0) | `core`: reading a release, version comparison, checksums (`UpdateCheckTest`). **Not yet run**: the request to GitHub, the download, the signature comparison, and Android's install prompt. The first real test is updating 0.5.0 to the release after it |

When one of these is verified, update this table.

## Continuous integration

`.github/workflows/ci.yml` runs on pushes to `main` and on every pull request:
core tests, the debug APK, lint, and a rehearsal of the release build with a
throwaway key. The debug APK and the lint report are uploaded as artifacts of
the run.

`.github/workflows/release.yml` runs on pushes to `main` and by hand: it
builds the signed release APK and publishes it as the latest GitHub
release. A push to `develop` builds and signs the same APK for testing; it is on the
[`develop-build` pre-release](https://github.com/JRufer/voxctrl-keys/releases/tag/develop-build)
(replaced by each push, never offered by the in-app updater) and in the run's
Artifacts. CI also runs on
pushes to `develop`. See [Building and Signing Releases](./release-signing.md). Like VoxCtrl's CI, it runs for pull requests against any
branch, so a stacked change is still built on its own.

### Screenshots

The pictures in the README (`docs/images/`) are made by
`.github/workflows/screenshots.yml`. It boots an Android emulator (Pixel 7
size, Android 14), installs the debug app, and runs
`app/src/androidTest/kotlin/ai/voxctrl/keys/ReadmeScreenshots.kt`, which puts
the real keyboard views (`KeyboardBar`, `KeyboardView`, `AgentPanel`, the
`Typist` and the word list) in each state and captures the screen. The swipe
is real touch input. No server or microphone is involved: the bar's states,
the agent's text and the dictated words are set by the test, so the text in
the pictures is sample text.

The same run also draws the settings screen (`SettingsScreenshots`) and the
voice bar (`BarScreenshots`) at the Galaxy Z Fold's window sizes: cover and
unfolded, upright and on their side, and unfolded half-open with a bent fold,
and the phone-assistant sheet (`AssistantScreenshots`) at the cover and
unfolded sizes. Those files are named after the layout
(`bar-cover-dark-idle.png`, `assistant-cover-dark-listening.png`, …) and are
for checking a change, not for the README. Run by hand with **only** set to
`assistant`, the workflow takes just the assistant sheet, in a few minutes
(`ONLY=assistant` for the script).

To refresh them after a change to how the keyboard looks: Actions >
Screenshots > Run workflow, download the `screenshots` artifact, and copy the
PNGs over `docs/images/`. The workflow also runs on pull requests that change
the screenshot code. With a device or emulator attached, the same thing runs
locally:

```
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
scripts/readme-screenshots.sh build/screenshots
```

## Conventions

- **Docs stay accurate.** A change that alters behaviour updates the page in
  `docs/` that describes it, in the same pull request. The fixed values in
  [Configuration](./configuration.md#fixed-values) and the tables in
  [The Keyboard Bar](./ui.md) are the easiest to forget.
- **Rules go in `core`, with a test.** If a piece of logic does not need an
  Android class, it does not belong in `app`.
- **The server contract is documented before it is used.** A new request or a
  newly read field goes into [protocol.md](./protocol.md) and VoxCtrl's
  `docs/clients.md` in the same change. See
  [Keeping in Sync with VoxCtrl](./sync-with-voxctrl.md).
- **No new network destinations.** `ServerClient` is the only code that opens
  a connection, and only to the configured server, the hosted agent and
  account server the user entered, and Intel's PCS for TDX collateral
  (besides `UpdateCheck` and `ModelDownload`; see [privacy.md](./privacy.md)).
- **No logging of audio or text.** The app writes nothing to logcat today;
  keep transcripts and recordings out of any logging that is added.
- **Branches and pull requests.** `main` is the integration branch. Work goes
  on a branch and arrives as a pull request.
- **Bug reports through GitHub issues**, not email.

## Versioning and releases

The version is `VERSION_NAME` in `gradle.properties`, and nowhere else:
`versionName` and `versionCode` are derived from it. For every change that is
going to be released:

1. Raise `VERSION_NAME` (semantic versioning).
2. Add `docs/release-notes/<version>.md`. The Release workflow refuses to
   build a version without one.
3. If the server contract changed, follow
   [Keeping in Sync with VoxCtrl](./sync-with-voxctrl.md).

Merging to `main` then builds the signed `VoxCtrl-Keys-<version>.apk` and puts
it on a GitHub release, published as the latest so the in-app updater finds it. The whole process,
the signing key's one-time setup and how to build a release APK locally are in
[Building and Signing Releases](./release-signing.md).

## Troubleshooting the build

- **`SDK location not found`**: set `ANDROID_HOME`, or create
  `local.properties` with `sdk.dir=/path/to/Android/Sdk`.
- **`Failed to find target with hash string 'android-36'`**: install platform
  36 with the SDK manager.
- **A Kotlin or AGP version error after changing `libs.versions.toml`**: the
  Android Gradle Plugin, Kotlin and Gradle versions are tied together; check
  the plugin's compatibility table before raising one alone.
