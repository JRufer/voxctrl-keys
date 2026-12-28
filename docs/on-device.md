# On-device transcription and reply voice

With **This phone** chosen under **Settings → Where dictation runs**, dictation is turned into text on
the phone itself, by a speech model downloaded once, and never leaves the
phone. No VoxCtrl server is needed for it. The AI agent is unaffected: its
turns still go to your server or hosted agent.

This is new in 0.14.0 and is a test of how well these models do on a phone;
**Settings → Model test** is the page for measuring them.

---

## The models

Three models, all run by [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp)
(MIT), the same C library and release (v0.6.0) as the VoxCtrl desktop app's
Cohere engine, which uses it through the `transcribe-cpp` crate.

| Model | File | Download | Parameters | Languages | Published WER* |
|---|---|---:|---:|---|---:|
| Moonshine Streaming small | `moonshine-streaming-small-Q8_0.gguf` | 199 MB | 140M | English | 2.54% |
| Moonshine Streaming medium | `moonshine-streaming-medium-Q8_0.gguf` | 296 MB | 266M | English | 2.16% |
| Cohere Transcribe 2 Nano | `cohere-transcribe-2.0-nano-Q5_K_M.gguf` | 386 MB | 456M | 14 | 1.59% |

\* LibriSpeech test-clean, from transcribe.cpp's catalog
(`catalog/<model>.json`). Clean read audiobooks: a phone in a room will do
worse, which is what the Model test page is for.

- **Quantisation.** Moonshine is published as F32, F16 and Q8_0; Q8_0 is the
  smallest and within 0.01 points of F32. Cohere Nano uses Q5_K_M, the
  desktop app's default (`crates/voxctrl-inference/src/cohere.rs`); its
  publisher measured every quantisation within 0.03 points of BF16.
- **Language.** The Dictation page's language is passed to Cohere Nano when
  it is one of its 14 (read as the desktop's sidecar reads it: `en-US` is
  `en`, anything else is "detect"). Moonshine is English only and is never
  given one.
- **Transcript style.** Cohere Nano runs in its "clean" style (fillers and
  false starts dropped), as on the desktop.
- **After the model.** Every transcript goes through the desktop app's
  repetition-loop guard and silence check (`TranscriptGuard`, ported from
  `crates/voxctrl-text` and `crates/voxctrl-inference/src/postprocess.rs`,
  with the same tests).
- **Names and jargon** (0.51.0). The models take no hint of what to listen for,
  so your list is applied to the transcript instead (`NameFixer` in `core`):
  "tail scale" becomes Tailscale, "fala" becomes Phala. It forgives the same
  slips as the desktop app's correction, one letter in a four-letter word and
  two in a longer one, and none in a shorter one. Unlike the desktop's, it
  leaves ordinary English words alone (the 20,000 or so most common in the
  typing keyboard's list), so "reason" does not become Jason. So a name heard
  as an everyday word is not put right. In a transcript that is mostly not
  English, only the same letters count. It runs on live text, dictation, the
  phone assistant and recording notes, not on the Model test page. The whole
  list is used, however long.

The model list, file sizes and published accuracy are `LocalModels` in
`core`; adding a model is one entry there (and its row in this table).

## Downloading

A model is downloaded only when **Download** is pressed, from
`https://huggingface.co/handy-computer/<model>-gguf/resolve/main/<file>`,
which redirects to Hugging Face's file storage (`*.hf.co`). `ModelDownload`
(in `core`, with tests against a stand-in server):

- follows each redirect itself and refuses anything that is not HTTPS to
  `huggingface.co`, `hf.co` or their subdomains;
- sends no account, token or identifier, only a `User-Agent` naming the app
  and its version;
- writes `<file>.part`, and resumes it with a `Range` request next time if
  the download stopped or was stopped;
- accepts the file only if its size is exactly the catalog's, its SHA-256
  matches the one pinned in the app (`LocalModel.sha256`), and it starts
  with `GGUF`; then renames it into place. If Hugging Face's first answer
  states a different SHA-256 (`X-Linked-Etag`, the Git LFS object id), the
  file has changed upstream and nothing is downloaded.

The pinned values were read from Hugging Face when the CI emulator first
downloaded the files (2026-12-11) and checked against the bytes:

| File | SHA-256 |
|---|---|
| `moonshine-streaming-small-Q8_0.gguf` | `d03670f69629b649085d0f44a63d97668b4119117cc9611a4e4ad94341713dfc` |
| `moonshine-streaming-medium-Q8_0.gguf` | `f7c9564249b508f6012927ec4f9e536087da53a7047f858ca9975bea5f75299e` |
| `cohere-transcribe-2.0-nano-Q5_K_M.gguf` | `b4777c482d026ef4f9b9df26692e41abf0a214cf4324ebbee86756e97c16286f` |

The files are fetched from `main`; a new upload there is refused until the
app is updated with its checksum.

Models live in the app's no-backup folder (`noBackupFilesDir/models`), are
never put in a backup, and are removed with the app. **Delete** removes one
(and frees it if it is loaded). Downloads run one at a time on a thread of
the app's own and continue when the settings page is left, but not if
Android stops the app; pressing **Resume** continues from the part saved.

## Running

- **The engine.** `app/src/main/cpp` builds transcribe.cpp for the phone with
  the NDK, as a static library inside `libvoxkeys_local.so` with a small JNI
  layer (`voxkeys_local.cpp`). `LocalEngine` loads one model into one session
  and keeps it loaded for the next dictation; picking another model or
  choosing a server for dictation frees it. Weights are memory-mapped.
- **CPU only.** ggml's CPU backend, with ARMv8.2 dot-product and half-float
  instructions (`-march=armv8.2-a+dotprod+fp16`): every phone core since
  about 2018, including every Galaxy Z Fold. A phone without them is told so
  on the page and can't choose it: `LocalEngine.supported` reads
  `/proc/cpuinfo` before the library is loaded. No GPU (Vulkan) yet.
- **Threads.** Four by default. The Model test page's thread choice is saved
  and used by the keyboard.
- **A dictation.** The model is loaded (if it is not already) when the mic
  starts. With live text on, clips are transcribed on the phone like they
  are sent to the server, except that a clip is skipped while the model is
  still loading or busy. When the mic stops, any live clip still running is
  stopped and the whole recording is transcribed. The generation counter
  works as it does for the server: a late answer is never typed into
  another field.
- **Failure.** "On-device transcription failed" on the bar; live text on
  screen stays as ordinary text. Tapping opens the settings. There is no
  Retry, since nothing is unreachable.
- **Memory.** When Android reports it is critically short of memory, the
  keyboard frees the model; the next dictation loads it again.
- **The bar.** With a downloaded model chosen, the bar is ready (green dot)
  whether or not a server is set up or reachable.

## Model test (debug)

**Settings → Model test** runs a downloaded model and measures it:

- **Sample clip**: 11 s of John F. Kennedy's 1961 inaugural address
  (public domain; transcribe.cpp's `samples/jfk.wav`, bundled as
  `assets/jfk.wav`), the same audio for every model.
- **Your voice**: read the sentence shown, then **Stop and test**. Up to 30 s.

Each test frees the model, loads it, runs the clip once ("First run",
which pays for warming up) and again (what a dictation waits for once the
keyboard has the model loaded), and shows:

| Line | Meaning |
|---|---|
| Latency | The second run, and how many times faster than real time it is |
| Encode / decode | transcribe.cpp's own split of that run |
| First run, Load | The first run, and reading the model |
| CPU | CPU time the app's process used during the second run (`Process.getElapsedCpuTime`), how many cores that kept busy on average, and the share of the phone's CPU |
| Memory | The most resident memory (`VmRSS` in `/proc/self/status`, sampled every 20 ms) during the runs; how much loading and the first run added ("model"); how much the second run added on top |
| Accuracy | Word error rate against what was said, with each mistake (`said→heard`, `-missed`, `+added`), beside the published figure |

Word error rate is computed by `WordErrorRate` in `core`, after lower-casing
and dropping punctuation on both sides. Every run is also added to a list for
the session, one line each, to compare models and thread counts; **Copy**
puts the last result and that list on the clipboard.

The keyboard and the settings share one process, so a test frees whatever
model the keyboard had loaded; the keyboard loads its own again at its next
dictation.

## Checked on the emulator

`LocalModelRun` (an instrumented test, run by the Screenshots workflow)
downloads all three models from Hugging Face and runs each on the sample
clip through the Model test page, on an x86-64 Android 14 emulator with
4 cores. It is a check that everything works, not a measure of a phone:
the emulator build uses only baseline x86-64 instructions, and a phone's
cores are different. On 2026-12-11, 4 threads:

| Model | Latency (11 s clip) | First run | Peak memory | WER on the clip |
|---|---:|---:|---:|---:|
| Moonshine Streaming small | 8.87 s | 10.1 s | 605 MB | 0% |
| Moonshine Streaming medium | 6.30 s | 7.2 s | 847 MB | 0% |
| Cohere Transcribe 2 Nano | 5.42 s | 6.0 s | 669 MB | 0% |

All three heard the clip word for word. The small model being the slowest
here is not expected and is not understood yet; phone numbers will tell.

## Reply voice on this phone

From 0.18.0, agent replies can be made into speech **on the phone** with
Gradium's [Phonon](https://github.com/gradium-ai/xn-ptts) 31m English model,
the same runtime (`ptts` 0.8.5), model and voices as the VoxCtrl desktop app.
No reply audio crosses the network then.

- **When.** Always while signed in to a VoxCtrl account (Settings → Account):
  the voice is the account's (`account.reply_voice`, shared with the desktop
  app), and signing in starts the model download by itself. Otherwise
  Settings → Vox AI Agent → Reply voice → **Speak replies on this phone** turns it on. Until the
  model is downloaded, or on a phone that can't run it, the VoxCtrl server
  speaks as before (`Phonon.speaksOnPhone`, core).
- **The files.** `Phonon.MODEL` (core): `config.json`, `tokenizer.json`,
  `model.q8.gguf` and `default-voice.safetensors` of
  [`gradium/phonon-31m-en`](https://huggingface.co/gradium/phonon-31m-en) at
  commit `92741c5`, 65 MB, into `models/phonon-31m-en/`. A catalog voice
  (24 English voices of [`gradium/phonon-voices`](https://huggingface.co/gradium/phonon-voices)
  at `a0637be`, 256 KB each) is fetched the first time it speaks. Every file
  is pinned by size and SHA-256 and checked by `ModelDownload` like the
  transcription models (a `.json` must start with `{`, a `.safetensors` with
  its JSON header). All Apache 2.0.
- **Your own voice** (signed in, when the account offers it): record 20
  seconds or choose a file, tick that it is your voice or the speaker agreed,
  and **Record** or **Choose a file**. The recording goes once to the account
  (`POST /account/v1/me/voices`, docs/protocol.md "Accounts"), which has
  Gradium make it into a Phonon voice file and does not keep the recording;
  the phone downloads the file (`GET …/voices/{id}/file`) into
  `models/phonon-31m-en/voices/custom/` and speaks in it. Phonon itself can't
  learn a voice from a recording.
- **The engine.** `native/voxphonon`: a small JNI layer over `ptts`, built by
  cargo for arm64 (with `+dotprod,+fp16`, the same CPU floor as
  transcription) and x86-64 (emulators), `libvoxphonon.so`. `PhoneVoice`
  (app) keeps one model loaded and speaks one sentence at a time with two
  threads; `ReplyPlayer` plays each piece of 24 kHz audio as it is made
  (`AudioTrack`, float, streaming), so the first words play before the
  sentence is finished.

Measured in the spike (Keys PR 46): 8.5x real time and about 95 ms to the
first audio on a 4-core x86-64 server CPU, 1.8x on the emulator's generic
build; phone numbers are still to come. `PhoneVoiceRun` (Screenshots
workflow) downloads the model on the emulator and speaks in three voices.

## Your own voice with Pocket TTS

From 0.22.0, Settings → Vox AI Agent → Reply voice → **Voice model** can switch the phone's reply
voice from Phonon to Kyutai's [Pocket TTS](https://huggingface.co/kyutai/pocket-tts)
(100M parameters, English). It runs in the same library: `ptts` 0.8.5 loads
Pocket TTS checkpoints, and Pocket's checkpoint carries the speaker encoder
that Phonon's lacks, so a voice of the user's own is made **on the phone**
and never uploaded. Phonon stays the default.

- **Making a voice.** The same card and buttons as the account's own voices:
  a name, the consent box, then **Record** (20 seconds) or **Choose a file**
  (WAV, MP3, M4A, FLAC or Ogg, up to 32 MB: only a recording sent to the
  account or a server is held to 8 MB). The sample is decoded and
  resampled to 24 kHz in the library (`nDecodeVoiceSample`, `ptts::audio`),
  cut to its first 10 seconds and refused under 5 (`PocketTts.MIN_SECONDS`,
  `MAX_SECONDS`), made into a voice once to check it (`nAddVoicePcm`), and
  kept as `models/pocket-tts-en/own/<id>.wav` with its name beside it. It is
  made into a voice again from that file the first time it speaks after the
  model loads. **Remove** deletes both files. Signed in or not, as nothing
  leaves the phone; `PocketTts.cloningAllowed` (core) is the one place to
  change if it becomes a paid feature.
- **Which voice speaks.** With Pocket TTS the voice is always this phone's
  pick (`Prefs.pocketVoiceName`): one made here (`mine:<id>`) or one of
  Kyutai's eight English voices (Alba, the default, Azelma, Cosette,
  Eponine, Fantine, Javert, Jean, Marius). The account's reply voice is a
  Phonon voice and is not used. Signed in, replies are still always spoken
  on the phone.
- **The files.** `PocketTts.MODEL` (core), 236 MB, into
  `models/pocket-tts-en/`: `tokenizer.json` and the catalog voices (512 to
  660 KB each, fetched when first used) from Kyutai's ungated
  [`kyutai/pocket-tts-without-voice-cloning`](https://huggingface.co/kyutai/pocket-tts-without-voice-cloning)
  at `0fc1853`, and the weights (`tts_b6369a24.safetensors`, bf16) from the
  public mirror [`lunahr/pocket-tts-ungated`](https://huggingface.co/lunahr/pocket-tts-ungated)
  at `d03cd73`, because Kyutai's own `kyutai/pocket-tts` asks each user to
  accept terms before downloading. Kyutai's ungated file is the same file
  with the encoder zeroed; CI compared the two tensor by tensor
  (2026-12-14): all 171 other tensors are byte-identical, and the mirror's
  42 encoder tensors are non-zero. Every file is pinned by size and SHA-256.
  Pocket TTS ships no config in `ptts`' format, so `PocketTts.CONFIG_JSON`
  (the original Pocket TTS shape, as in `ptts`' own test fixture) is written
  beside the weights before loading.
- **License.** Weights and voices are CC BY 4.0: commercial use is allowed
  with credit, which the setting's note gives ("Pocket TTS by Kyutai"). Kyutai's
  terms forbid copying a voice without the speaker's explicit consent, which
  the consent box asks for.
- **Memory.** One model is loaded at a time; switching the model frees the
  other. Pocket TTS needs more memory and CPU than Phonon (its language model
  is twice as wide).

`PocketVoiceRun` (Screenshots workflow) downloads the model on the emulator,
checks that a 2-second sample is refused, makes a voice from the bundled
11-second `jfk.wav`, speaks in Alba and in the new voice, reloads, speaks in
the kept voice, and removes it. Timings go to its "Pocket TTS results" log
group. On the CI emulator (4 cores, x86-64 generic build, 2026-12-14):
loading the model and making a voice took 8.6 s; a sentence spoke at 0.8x to
1.6x real time (Phonon: 1.5x to 2.5x on the same run), first audio after
0.8 s once the voice was loaded and 3 to 4 s on a voice's first use; a fresh
load plus re-making the kept voice took 11 s before its first words. Not yet
run on a phone.

## NeuTTS (experimental)

From 0.50.0, **Voice model** also offers Neuphonic's
[NeuTTS Mini 1](https://huggingface.co/neuphonic/neutts-mini-1) (37M
parameters), to compare with the other two. Phonon stays the default. It
speaks seven languages here (English, French, German, Spanish, Portuguese,
Italian, Korean) in 17 built-in voices, and makes voices of the user's own on
the phone. Chinese (14 MB of data in the APK) and Japanese (a 107 MB
dictionary) are left out of the build.

- **The licence, and why no Hugging Face account is needed.** Neuphonic's
  repository is gated: each person agrees to the terms with an account of
  their own, which an app can't do for them, and an app must not carry
  someone else's token. The
  [NeuTTS Open License 1.1](https://huggingface.co/neuphonic/neutts-mini-1/blob/main/LICENSE)
  allows passing the files on with the licence, so the app downloads them from
  this project's public copy, `JRufer/neutts-mini-1`, made once with
  `scripts/mirror-neutts.sh`. While NeuTTS is picked, a line under
  the voice model gives its one condition, and **View license** shows the full
  text (`assets/neutts/LICENSE.txt`). The licence asks that each recipient gets
  a copy, not that they press agree, so the app does not ask. Commercial use by an organization with a yearly
  revenue of US$1 million or more is not covered. That limit is on NeuTTS, its
  code included, and not on the rest of this app, which is MIT.
- **The files.** `NeuTts.MODEL` (core), 128 MB: `neutts-backbone-q8_0.gguf` and
  `neutts-decoder-q8_0.gguf` into `models/neutts-mini-1/`, and
  `neutts-voice-encoder-q8_0.gguf` (49 MB of it), which makes voices: in the
  same download, so that cloning works as soon as it is done. All are pinned to the SHA-256 in Neuphonic's `SHA256SUMS`.
  The built-in voices (90 KB each) and word lists are in the APK and copied
  beside the model once per app version, as the runtime reads files.
- **Your own voice.** Pick the language spoken, tick the consent box, then
  **Record** (10 seconds) or **Choose a file**. A longer recording is cut in
  the last pause between 5 and 10 seconds (`NeuTts.sample`). NeuTTS needs
  the exact words said, so whatever turns dictation into text now (the model
  on this phone, else the speech server) fills them in; check them and press
  **Make the voice**. When nothing can recognise it (no dictation set up, or an English-only
  model and another language), type them. The new voice is picked, and **Speak
  replies on this phone** turned on, so it is heard at once. The runtime
  says when the words don't seem to match, and the app passes that on. Kept:
  the voice (`own/<id>.mtv`) with its name, language and words
  (`own/<id>.txt`), not the recording. Like Pocket TTS's, these voices are this
  phone's only.
- **Voices you already have** (0.50.1). The three models can't read each
  other's voices. Voices made with Pocket TTS are listed as "(yours, from
  Pocket TTS)": picking one asks, then makes a NeuTTS voice from the recording
  Pocket TTS keeps, its words written down as above (typed by the user when
  nothing can). The new voice remembers which it came from (`OwnInfo.madeFrom`),
  so the list shows it once. The account's voices are Phonon files whose
  recording was not kept, so they can't be used here; the page names them and
  says so.
- **The engine.** `native/voxneutts`: Neuphonic's C++ runtime v2.0.1 at a
  pinned commit and a JNI layer, in one `libvoxneutts.so` that exports only the
  JNI functions, so its ggml never meets transcribe.cpp's. Same CPU floor as
  the other libraries; on x86-64 it needs AVX2. Two threads, as Phonon.
- **No usage reports.** Neuphonic's runtime can send anonymous usage counts.
  They are compiled out (`NEUTTS_TELEMETRY_DEFAULT=-1`, no address), and its
  Android telemetry classes are not used. `NeuVoiceRun` checks it.
- **Length.** One call makes at most 30 seconds of speech; a very long sentence
  is spoken in pieces (`NeuTts.pieces`).
- **Credit.** The built-in voices are made from recordings in Google's FLEURS
  (CC BY 4.0) and Mozilla Common Voice (CC0); `assets/neutts/voices/VOICES.md`
  names each one, and the other notices are beside it.

## What is not done

- **Streaming.** Moonshine Streaming can be fed audio as it arrives
  (transcribe.cpp's `transcribe_stream_*`); live text here re-runs the
  recording so far, as with a server.
- **GPU.** No Vulkan build.
- **Downloads in the background** with a notification (a foreground service);
  today a download stops if Android stops the app.
