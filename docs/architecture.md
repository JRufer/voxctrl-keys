# Architecture

Two Gradle modules. `core` knows nothing about Android and holds every rule
that can be stated without it. `app` is the Android side: the keyboard
service, the views, the microphone and the settings. Its one asset is the
typing keyboard's word list.

```
voxctrl-keys/
├── core/                                   # Kotlin/JVM; one dependency, Bouncy Castle (sealed transport)
│   └── src/main/kotlin/ai/voxctrl/keys/core/
│       ├── ServerClient.kt     # The HTTP client: probe, transcribe, certificate pinning, error mapping
│       ├── Endpoint.kt         # Tidying addresses, building URLs, tailnet / local / public
│       ├── PairingCode.kt      # Reading vxpair_ codes
│       ├── Compatibility.kt    # Protocol revision, minimum server version
│       ├── Wav.kt              # PCM samples to a WAV file
│       ├── Json.kt             # A small JSON reader
│       ├── LiveClips.kt        # When to send a live-text clip, and where it ends
│       ├── LiveTranscript.kt   # Steadies live text across clips
│       ├── TextJoiner.kt       # Spacing between existing text and a dictation
│       ├── BarLayout.kt        # Where the pill goes for a width, a preference and a fold
│       ├── KeyboardPlacement.kt # Width and side of the typing keyboard
│       ├── KeyboardLayout.kt   # The typing keyboard's pages, key positions, hit-testing
│       ├── SwipeDecoder.kt     # A swipe's path to words
│       ├── Misspellings.kt     # Common misspellings a swipe may be drawn through
│       ├── SpellingVariants.kt # One-slip misspellings of a word: swapped, left out, wrong vowel
│       ├── SwipeTrail.kt       # The drawn swipe trail: smoothing, fade, gradient positions
│       ├── WordList.kt         # The word list: lookup, completions
│       ├── WordPairs.kt        # Which words follow which: context for swipes and suggestions
│       ├── Typist.kt           # What taps, swipes and suggestions do to the field
│       ├── VoiceSample.kt      # Whether a voice sample is good enough; the random client id
│       ├── VoxCommands.kt      # VoxCtrl's voice command rules (libvoxcommands, JNI): the desktop app's own code
│       ├── AgentCommand.kt     # Which dictations are for the AI agent ("Hey Carl", "Vox Control"), via VoxCommands
│       ├── FieldCommand.kt     # "Type that", "type a shorter version", "make it shorter", via VoxCommands
│       ├── FieldText.kt        # The agent's text as typed, and where a rewrite goes in the field
│       ├── FieldMarker.kt      # The agent's [[type]] / [[rewrite]] markers on a reply
│       ├── Speakable.kt        # A reply as speech: sentences as they complete, no markdown or code
│       ├── StopPress.kt        # What a press of Stop does: silence the agent first, stop its run on the second
│       ├── AgentBackend.kt     # Where agent turns go: ServerAgent (the VoxCtrl server's agent) or HostedAgent
│       ├── HostedAgent.kt      # A hosted agent over the Runs API: runs, events, local actions, usage, sessions
│       ├── HostedPrompt.kt     # What a hosted agent is told: the desktop app's instructions, word for word
│       ├── AgentMemory.kt      # The agent's memory file as the service answers it; the body of a save
│       ├── AgentSoul.kt        # The agent's soul.md as the service answers it; the length it counts; the body of a save
│       ├── Approvals.kt        # Signed public list of server builds approved after this app was released
│       ├── SealedSession.kt    # A hosted agent's end-to-end encrypted session: handshake, sealed requests and events
│       ├── SetupLink.kt        # voxkeys://setup#vxsetup_…: a hosted agent (and server) in one link, read and checked
│       ├── DictationPlace.kt   # Where dictation runs, when it is ready, and what the server's one box means
│       ├── Account.kt          # A VoxCtrl account: its answers, what signing in changes and signing out gives back, renewal
│       ├── VoxagentCrypto.kt   # voxagent-crypto's formats (HPKE X-Wing, XChaCha20-Poly1305), checked against its vectors
│       ├── LocalModels.kt      # The on-device models: files, sizes, languages, published accuracy
│       ├── ModelDownload.kt    # Fetching a model from Hugging Face: redirects checked, resume, size and SHA-256
│       ├── TranscriptGuard.kt  # The desktop app's repetition-loop and silence checks, for on-device transcripts
│       ├── WordErrorRate.kt    # Word error rate and the mistakes behind it, for the Model test page
│       ├── ModelTest.kt        # The Model test page's measures, its sample clip and sentences
│       └── UpdateCheck.kt      # GitHub releases: the check, versions, checksums
│
└── app/                                    # Android application
    └── src/main/
        ├── AndroidManifest.xml
        ├── kotlin/ai/voxctrl/keys/
        │   ├── VoxKeyboardService.kt   # The InputMethodService: taps, the dictation, typing the result, the field for the Typist
        │   ├── KeyboardBar.kt          # BarState and the views that show it; showing and placing the typing keyboard
        │   ├── KeyboardView.kt         # The typing keyboard's keys: drawing, touches, swipes, TalkBack
        │   ├── Haptics.kt              # The click on every key and button
        │   ├── Recorder.kt             # AudioRecord into a memory buffer
        │   ├── WaveformView.kt         # The moving bars while listening
        │   ├── FoldWatcher.kt          # Fold and posture, via androidx.window
        │   ├── Prefs.kt                # Settings; the API key encrypted with the Keystore
        │   ├── SettingsActivity.kt     # The settings screen: home, its pages and the pages under them
        │   ├── ButtonRow.kt            # Buttons side by side on the settings pages, wrapping when they don't fit
        │   ├── HelpText.kt             # A setting's line of help, with Learn more
        │   ├── VoiceIsolationSection.kt # Settings → Your voice: record the sample, the switch
        │   ├── AgentConversation.kt    # A conversation with the agent: the turn, approvals, the reply window
        │   ├── AgentPanel.kt           # The agent's panel, shared by the bar, the bubble and the assistant sheet
        │   ├── ReplyBubble.kt          # The same panel floating over other apps
        │   ├── ReplyPlayer.kt          # Speech for a reply: fetched per sentence, played in order
        │   ├── Accounts.kt             # Signing in and out of a VoxCtrl account, renewal, the agent's name to the account
        │   ├── AccountSection.kt       # Settings → Account
        │   ├── AgentSection.kt         # Settings → Vox AI Agent and most pages under it, and Phone assistant
        │   ├── AboutSection.kt         # Settings → Privacy and about: version, privacy in short (docs/privacy.md), connections, credits
        │   ├── MemorySection.kt        # Settings → Vox AI Agent → What it knows about you → Memory: the agent's memory file, Save once edited
        │   ├── SoulSection.kt          # Settings → Vox AI Agent → What it knows about you → Personality: the agent's soul.md, Save once edited
        │   ├── LocalActions.kt         # What a hosted agent may do on the phone after a yes: copy to the clipboard
        │   ├── AssistantService.kt     # The three services that make the app selectable as the assistant
        │   ├── AssistantSession.kt     # The assistant sheet: listen, send to the agent, speak, listen again
        │   ├── Updater.kt              # Download, verify and hand an update to Android
        │   ├── NotesSection.kt         # Recording notes: the Record notes button and the notes on this phone
        │   ├── Notes.kt                # The notes on this phone, and having the agent write one
        │   ├── RecordNotesService.kt   # Records for notes with the screen on or off (docs/recording-notes.md)
        │   ├── TodosSection.kt         # To-dos: the agent's list, by when each is due (docs/daily.md)
        │   ├── HistorySection.kt       # Past conversations: read, continue, delete, how long they are kept
        │   ├── SkillSchedules.kt       # Which skills this phone runs by itself, and the alarm for the next
        │   ├── SyncedWords.kt          # Names and jargon, the same on all the user's devices
        │   ├── PhoneNames.kt           # Names and jargon applied to what the phone's model heard (core's NameFixer)
        │   ├── ShortcutsSection.kt     # Settings → Voice shortcuts: the list and its form
        │   ├── RunSkillsService.kt     # Runs a scheduled skill with the phone locked, and notifies
        │   ├── UpdateSection.kt        # Settings → Updates
        │   ├── LocalEngine.kt          # On-device transcription: the loaded model, one run at a time (JNI)
        │   ├── ModelStore.kt           # Downloaded models: where, which are whole, the download running
        │   ├── OnDeviceSection.kt      # Settings → Where dictation runs, This phone
        │   └── ModelTestSection.kt     # Settings → Model test (debug): latency, CPU, memory, accuracy
        ├── cpp/                        # transcribe.cpp (fetched at build time, v0.6.0) and its JNI layer
        ├── assets/jfk.wav              # The Model test page's sample clip (public domain)
        ├── assets/words_en.txt         # The typing keyboard's word list (CC BY-SA 4.0; see docs/typing.md)
        ├── assets/bigrams_en.txt       # Its word pairs (from SymSpell, MIT; see docs/typing.md)
        ├── assets/misspellings_en.txt  # Common misspellings for swipes (from codespell, CC BY-SA 3.0; see docs/typing.md)
        └── res/                        # Layouts, vector icons, strings, the VoxCtrl palette
```

## Why two modules

- **Tests without a device.** The server client is tested against a stand-in
  HTTP and HTTPS server on the JVM, including a pinned certificate, a wrong
  certificate and a refused downgrade. The layout rules are tested for every
  screen and posture of a foldable. None of that needs an emulator.
- **A hard boundary.** `core` cannot import `android.*`, so the rules cannot
  quietly grow a dependency on a view or a context.
- **One place for the server contract.** Everything the keyboard sends to or
  expects from `voxctrl-server` is in `core`, next to the tests that pin it.

The agent ([Talking to the agent](./agent.md)), the phone assistant
([The phone assistant](./assistant.md)) and the updater ([Updates](./updates.md))
each have their own page.

`core` uses the JDK (`HttpURLConnection`, `javax.net.ssl`,
`java.util.Base64`), which behaves the same on Android 10+ and on a desktop
JVM, and one library: Bouncy Castle (`bcprov-jdk18on`), for the post-quantum
HPKE (X-Wing) and ChaCha20-Poly1305 of a hosted agent's sealed transport,
which neither Android nor the JDK offers. Only its lightweight classes are
used; no security provider is registered. Its Java 9+ copies of classes
(`META-INF/versions`) are left out of the APK. It has its own small JSON reader for the same reason: Android's bundled
`org.json` is not available to plain JVM tests.

## The life of a dictation

```
 tap                                                tap
  │                                                  │
  ▼                                                  ▼
Idle ──────────────▶ Listening ──────────────▶ Finishing ──────▶ Idle
                        │                           │
        Recorder thread │ every 100 ms              │ network thread
                        ▼                           ▼
              buffer grows in memory        POST /v1/audio/transcriptions
                        │                     (the whole recording)
        if live text    │                           │
        and LiveClips   ▼                           ▼
        .shouldSend   POST …/transcriptions   commitText(final)
                      (recording so far)      replaces the composing text
                        │
                        ▼
              setComposingText(preview)
```

1. **Start.** `VoxKeyboardService.startListening` checks that a server is
   configured and the microphone permission is held, notes the character
   before the cursor, raises the generation counter and starts a `Recorder`.
2. **Recording.** The recorder's thread reads 100 ms chunks of 16 kHz mono
   16-bit PCM into a growing in-memory buffer and reports the running total
   and a loudness level. The service posts those to the main thread for the
   timer and the waveform. A dictation for the server (not on the phone, not
   hands-free) also goes to it as it is recorded: the recorder's thread hands
   each chunk to an `AudioFeed`, and `ServerClient.transcribeStreaming`, on a
   dictation thread, sends it with chunked transfer (docs/protocol.md,
   "Streamed dictation"), so a server with voice isolation isolates it while
   the user talks.
3. **Live text.** On each chunk the service asks `LiveClips.shouldSend`. When
   it says yes, the buffer so far is copied and, on the live-text thread,
   `LiveClips.clipEnd` picks where the clip ends: in the latest pause between
   words, so the server never sees half a word. A clip with no speech yet is
   not sent. The answer goes through the dictation's `LiveTranscript`, which
   keeps the words two answers in a row agreed on, and is shown with
   `setComposingText`.
4. **Stop.** The recorder stops and the stream is ended; its answer is typed
   with `commitText`, which replaces the composing text. If the server would
   not take a stream, the stream broke, or it stops moving for
   `AudioFeed.STALL_MS` after the recording ends, the whole buffer is encoded
   and sent on the network thread instead, as it was before 0.33.0 (and
   always for an on-phone or hands-free dictation). Live clips have their own thread so the final upload
   never queues on the phone behind a clip still waiting for its answer; that
   clip's late answer is dropped because the bar is no longer listening.
5. **Failure.** If the server cannot be reached, the WAV bytes are held in
   memory and the bar offers Retry. Any other failure leaves whatever live text
   is on screen in place as ordinary text and points the user at the settings.

### The generation counter

Requests take time, and the user can do anything meanwhile: discard, switch
keyboards, move to another app. Every answer from the server is therefore
checked against `generation`, an integer that goes up whenever a dictation
starts, is discarded, or is abandoned because the keyboard was hidden. An
answer whose request was made under an older generation is thrown away. This is
what guarantees a transcript is never typed into a field other than the one it
was dictated for.

## Typing

The typing keyboard is three pieces with one direction of travel:

```
KeyboardView ──taps, swipes──▶ Typist ──edits──▶ Typist.Editor ──▶ InputConnection
 (app: pixels,                  (core: what each                (app: FieldEditor in
  touches, trail)                action does)                    VoxKeyboardService)
        ▲                          │
        └────── onChange ──────────┘  (page, shift, suggestions → redraw)
```

- `Typist` holds the word being composed, shift, the page and the
  suggestions, and turns each action into edits on `Typist.Editor`, an
  interface with the six operations it needs (text before the cursor, set and
  finish composing text, commit, delete, Enter, caps mode). The tests drive it
  with a fake field.
- `FieldEditor` implements that interface over `currentInputConnection`, and
  wraps each action's edits in `beginBatchEdit`/`endBatchEdit`, so the field
  reports one cursor change per action.
- **Whose cursor move was it?** When the cursor moves (`onUpdateSelection`)
  and the composing word is no longer at the cursor, the user moved it, and
  the word is left as it is. But the field also reports the keyboard's own
  edits, and late. So each batch the keyboard makes is counted, and that many
  reports (within a second) are taken as its own before a report is trusted to
  mean the user moved the cursor.
- The word list and word pairs are read on a `voxctrl-words` thread when the
  service starts, and handed to the `Typist` on the main thread.
- Next-word predictions are not composing text, so a cursor move the user
  made drops them through `forgetComposing` as well.
- While a dictation's live text is in the field (listening, finishing, or held
  for Retry), `KeyboardBar` disables the keys, since the live text is the
  field's composing text too.

## Threading

| Thread | Does |
|---|---|
| Main | All view work, all `InputConnection` calls, all state |
| `voxctrl-recorder` | Blocks on `AudioRecord.read`; lives for one recording |
| `voxctrl-words` | Reads the word list and word pairs once when the service starts |
| Network (one thread) | Every request to the server, one at a time, except live clips |
| Live network (one thread) | Live-text clips, so the final upload never waits behind one |
| Dictation network (a thread per streamed dictation) | A dictation streamed to the server while it is recorded; its connection is open as long as the user talks, so nothing else waits behind it |
| Local (one thread) | On-device transcription: loading the model and the final transcription. A live clip runs on the live thread and is skipped while the model is busy; the final stops a live clip in progress. See [On-device transcription](./on-device.md#running) |
| `voxctrl-models` | Model downloads, one at a time |

State (`state`, `generation`, `recorder`, `heldAudio`) is touched only on the
main thread. The recorder's buffer is the one shared structure, guarded by a
lock inside `Recorder`.

There are no coroutines and no third-party libraries in the app beyond
`androidx.window` (and `androidx.core`, which it needs), and transcribe.cpp
(with the ggml it vendors), built from source by the NDK into
`libvoxkeys_local.so` for on-device transcription. The typing keyboard's
TalkBack support uses the framework's `AccessibilityNodeProvider` directly
rather than adding `androidx.customview`. The keyboard is small
enough that a handler and one executor are easier to follow than a framework.

## The bar and its layout

`KeyboardBar` owns the views. `show(BarState)` sets every view for a state from
scratch (defaults first, then the state's overrides), so no state depends on
which one came before. Layout is recomputed whenever the bar's width or the
fold changes: `BarLayout.compute` returns the pill's width and the share of
free space to put on its left, and `KeyboardBar.applyLayout` turns that into
`LinearLayout` weights. See [The Keyboard Bar](./ui.md#layout-rules).

`KeyboardBar` also listens for window insets and pads the bar by the
navigation bar and display cut-out, so the row never sits under the system's
own keyboard buttons along the bottom edge.

`FoldWatcher` wraps `androidx.window`'s `WindowInfoTracker`. It is started with
the input view and reports the first `FoldingFeature`, or null. Everything it
does is inside a `try`: on a device or Android version that gives a keyboard no
fold information, the bar simply lays itself out by width.

## Errors

`ServerClient` turns every way a request can fail into a `ServerException` with
one of six `Failure` values, each of which maps to something the user can do:

| `Failure` | The bar shows | The user's move |
|---|---|---|
| `NOT_CONFIGURED` | Set up dictation | Choose where it runs |
| `UNREACHABLE` | Can't reach … · Retry | Check Tailscale and the server |
| `UNAUTHORIZED` | Check server settings | Pair again |
| `CERTIFICATE_MISMATCH` | Check server settings | Pair again, or investigate |
| `REFUSED_DOWNGRADE` | Check server settings | Use `https://`, or remove the pairing |
| `SERVER_ERROR` | Check server settings | Check the server's log |

The server sends its errors in OpenAI's envelope with a message written for a
person. **Save and test** in the settings shows that message as is.
