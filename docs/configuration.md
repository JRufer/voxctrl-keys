# Configuration

All settings are in the app (open **VoxCtrl Keys** from the app drawer, or
tap the bar when it says *Open*). There is no configuration file: a phone
keyboard has no convenient place for one.

## How the screen is laid out

The app opens on **home**:

- **Setup**: one line each for the keyboard (turned on and chosen), the
  microphone (allowed) and dictation (its model on the phone, or a server that answers), with a tick or a
  warning and, for anything not ready, the button that fixes it. The title
  says *Ready to dictate* or how many steps are left.
- **Try it**: a field to dictate into.
- The settings, as rows grouped by subject. Each row names a page and says
  what it is set to now, and opens that page:

| Group | Page | Holds |
|---|---|---|
| Connection | **Account** | [Account](#account): sign in to a VoxCtrl account for hosted speech and agent |
| Connection | **Where dictation runs** | [Where dictation runs](#where-dictation-runs): this phone, your own server, or Vox Services |
| Dictation and typing | **Dictation** | [Dictation](#dictation): live text, hands-free, language, names and jargon |
| Dictation and typing | **Voice shortcuts** | Names, and the text that "insert" and the name types ([Voice commands](./voice-commands.md#voice-shortcuts)). None to begin with, kept on this phone (0.51.0) |
| Dictation and typing | **Your voice** | [Voice isolation](#voice-isolation): only your voice is transcribed, and the sample it learns from |
| Dictation and typing | **Keyboard** | Microphone position, typing keyboard hand, key click |
| Agent | **Vox AI Agent** | [Vox AI Agent](#vox-ai-agent), and rows to the pages under it |
| Agent | **Phone assistant** | [Phone assistant](#phone-assistant) |
| Agent | **Recording notes** | Record a meeting or memo, and the notes kept on this phone ([Recording notes](./recording-notes.md)). Shown when the agent writes notes (0.46.0) |
| Agent | **To-dos** | The agent's to-do list, to tick, change and add to, with repeats ([Daily](./daily.md#to-dos)). Shown when the agent offers it (0.47.0) |
| Agent | **Past conversations** | Read, continue and delete them, and how long they are kept ([Daily](./daily.md#past-conversations)). Shown when the agent offers it (0.47.0) |
| App | **Updates** | [Updates](#updates) |
| App | **Model test** | A debug page: speed, CPU, memory and accuracy of each downloaded model ([On-device transcription](./on-device.md#model-test-debug)) |
| App | **Privacy and about** | The version, what happens to your data, what the app connects to, and the open source it is built on |

In a window narrower than 600 dp (a phone, or the Fold's cover screen) a
page replaces home and Back returns to it. In a window 600 dp or wider (an
unfolded Fold, a tablet) home stays on the left as a list and the open page
shows beside it, *Where dictation runs* to begin with. Folding or unfolding keeps the
open page. A page opened from a row on another page (0.45.0), such as
*Vox AI Agent* → *Conversation*, has a back arrow at every width.

A setting has one line of help; **Learn more** opens the rest of it in place.

## Settings

### Account

Signing in to a VoxCtrl account (invite only during the beta) uses the VoxCtrl
service for the agent, and for dictation when the account includes it, with
nothing else to set up. See [Server Protocol](./protocol.md#accounts) for the API and exactly what
changes.

| Setting | Default | Meaning |
|---|---|---|
| **Account server** | the hosted agent's address, if set; else `https://cloud.voxctrl.com` (0.39.0) | Where the account is, like `vox.example.com`. `https://` only (plain `http://` only to this device or the emulator's host) |
| **Username**, **Password** | empty | The account's. The password is sent once and never stored; the phone keeps a session token, encrypted |
| **Sign in** | | For a subscriber, points the agent, and dictation if the account includes it, at the service and takes the account's agent name. Your own settings are kept |
| **Check now** | | Asks the account for fresh details and credentials. The keyboard also does this by itself every 6 hours or so, and at once when Vox AI refuses its token |
| **Sign out** | | Ends the session and puts your own server and agent settings back. The agent's name stays |
| **Change password** | | At least 10 characters. Your other devices are signed out |

While the account runs dictation, the server on **Where dictation runs** is
**Vox Services**, with no fields; otherwise that page stays yours,
and Settings → **Vox AI Agent** → **Connection** has nothing to fill in. The agent's
name is saved to the account, so the desktop app answers to it too. With **This phone**
chosen, dictation stays on the phone.

### Where dictation runs

One choice (0.44.0; before, the pages *Speech server* and *On this phone*).
The chosen place shows its settings; the other's are behind **Settings**,
since a server can still run your agent, reply voices or voice isolation while
the phone does the dictation, and hands-free dictation to a server needs a
model on the phone.

| Choice | Meaning |
|---|---|
| **This phone** (recommended) | Dictation is transcribed on the phone by the chosen model, once it is downloaded; until then it goes to the server, if there is one. The choice until you make another, as long as no server is set up. Not available on a phone without ARMv8.2 dot-product instructions. See [On-device transcription](./on-device.md) |
| **My own server** | Dictation goes to your VoxCtrl server |
| **Vox Services** | In the place of *My own server* while you are signed in to an account that includes dictation. To use your own server, sign out |

**This phone:**

| Setting | Default | Meaning |
|---|---|---|
| **Download …** | | Downloads the chosen model from Hugging Face; a stopped download resumes |
| **Other models** | Moonshine Streaming small | Pick, download or delete Moonshine Streaming small, Moonshine Streaming medium or Cohere Transcribe 2 Nano |
| **CPU threads** (on Model test) | 4 | 1, 2, 4, 6 or 8. Chosen on the Model test page and used by the keyboard |

<a id="your-voxctrl-server"></a>**My own server:**

| Setting | Default | Meaning |
|---|---|---|
| **Pairing code or address** | empty | A `vxpair_…` code from `voxctrl-server --pairing-code`, which fills in the address, port, API key and certificate and is not itself stored; or the server's name or address. A bare host is completed the way the desktop app does it: `homeserver` becomes `http://homeserver:8787/v1`. For a paired server a bare host keeps the paired port. A full URL is kept as typed (and given `/v1` if it has no path). If a code names another address than the one saved, the app asks which to use |
| **Connect** | | Saves the address and key and checks them against the server |
| **Advanced → API key** | empty | Filled in by pairing. Can be typed by hand for a server without encryption. Opens by itself when the server refuses the key |
| **Advanced → Remove pairing** | | Shown when a certificate is saved. Forgets it, for going back to a server without encryption |

### Voice isolation

**Only transcribe my voice** (off by default). Needs a VoxCtrl 0.9.25 or newer
server with voice isolation turned on (`voxctrl-server --voice-isolation on`).
The switch can only be turned on after **Record voice sample** has recorded a
good 20-second sample, or when the server already has this keyboard's sample.
See [Server Protocol](./protocol.md#voice-isolation) for what it sends.

### Dictation

| Setting | Default | Meaning |
|---|---|---|
| **Show words as I speak** | on | Live text. Off: the words appear only when you stop, with one request per dictation instead of several a second |
| **Keep listening after "send"** (beta) | off | Hands-free tap recordings: pause, say "send", pause, and what you said so far is typed while the mic stays on. Needs a model on the phone, which hears the word on the phone; greyed out until one is downloaded. See [Voice commands](./voice-commands.md#hands-free-send) |
| **Language** | empty | A language code (`en`, `de`, …) sent with each request. Empty uses the server's own setting. Only whisper.cpp models honour it |
| **Names and jargon** | empty | Words to bias recognition toward, sent as the request's `prompt`. Separate them with commas. While commands for the agent are on, "Vox Control" and "Hey" with the agent's name ("Hey Vox" for an agent with no name) are sent ahead of them without being listed here. On a server, only whisper.cpp models use the prompt; Parakeet and Moonshine ignore it. What the phone itself transcribes is corrected with the list afterwards (0.51.0, [On-device](./on-device.md#the-models)) |
| **Sync with my account** | off | Keeps names and jargon the same on all your devices ([Synced words](./synced-words.md), 0.48.0). Shown when the agent offers it. Signing out turns it off |
| **Microphone position on wide screens** | Centre | Where the microphone pill sits when the keyboard is 600 dp or wider: Left, Centre or Right. See [The Keyboard Bar](./ui.md#layout-rules) |
| **Key click** | Firm | The vibration when you touch a key, a suggestion or a bar button. Firm is Android's heavy click; Standard is its ordinary click, close to the system's key tap. The phone's touch-vibration setting still applies to both. See [The Typing Keyboard](./typing.md#touch-feedback) |
| **Typing keyboard on wide screens** | Right-handed | Which edge the typing keyboard sits against when the keyboard is 600 dp or wider: Right-handed or Left-handed. Narrower screens always get a full-width keyboard. See [The Keyboard Bar](./ui.md#the-typing-keyboard) |

Language, names and jargon save when you leave the field or the screen; the
rest save as you change them.

<a id="ai-agent"></a>

### Vox AI Agent

They only matter when there is an agent. See [Talking to the
agent](./agent.md#settings).

| Setting | Default | Meaning |
|---|---|---|
| **Vox AI Agent** | on | Send "Hey Carl, …" (the agent's name) to the agent. Off: it is typed like any other dictation |
| **What you call it** | Vox | A hosted agent's name |
| **Other spellings it answers to** | empty | Other spellings your speech engine writes for the agent's name, comma separated; "Hey" and any of them wakes the agent too |
| **Read replies aloud** | on | Speak the agent's replies, in the voice on **Reply voice** |
| **Show replies in a floating bubble** | off | Replies float over other apps instead of showing above the bar. Needs "Display over other apps" |

The pages under it:

| Page | Setting | Default | Meaning |
|---|---|---|---|
| **Reply voice** | **Speak replies on this phone** and the phone's voice | off | [On-device](./on-device.md#reply-voice-on-this-phone); always on while signed in, with your own voices |
| **Reply voice** | **Reply voice on the VoxCtrl server** | the server's | Shown while the phone's voice is not the account's. See [Server Protocol](./protocol.md#reply-voice) |
| **Conversation** | **Send after a pause** | off, 2 s | Whatever you say to the agent (a hold, the reply window, an approval, a hands-free conversation, the phone assistant) is sent once you stop talking this long, 0.5 to 5 s. See [Sending after a pause](./agent.md#sending-after-a-pause) |
| **Conversation** | **Reply window (seconds)** | 15 | How long after a reply the next dictation goes back to the agent. 0 to 120; 0 turns it off |
| **Conversation** | **Let me talk over the agent** | on | In a hands-free conversation, record through the phone's echo canceller so talking over a reply stops it; off (or without one), the mic is muted while the agent speaks |
| **What it knows about you** | **Memory**, **Personality**, **Skills** | the agent's own | Editors for what the agent keeps: [Memory](./agent.md#memory), [Personality](./agent.md#personality), [Skills](./agent.md#skills) |
| **Skills → Set a schedule** | not scheduled | Days and a time for a skill to run by itself; kept with the skill, for all your devices ([Daily](./daily.md), 0.47.0) |
| **Skills → Run on this phone** | off | Skills with a schedule run on this phone at their time, one turn each. Shown once a skill has one |
| **What it can use** | **It can look up**, **It can do** | off | Shown for a hosted agent: [Phone info](./agent.md#phone-info) and [Phone actions](./agent.md#phone-actions) |
| **What it can use** | **Run commands on my PC** | off | Shown while signed in to an account that provides the agent. Lets the agent use the commands of the account's PC, each approved here (0.27.0). See [Commands on your PC](./agent.md#commands-on-your-pc) |
| **Devices and backup** | **Devices**, **Recovery code**, **Backup** | | [Devices](./agent.md#devices) and [Backup](./agent.md#backup) |
| **Connection** | The agent on my VoxCtrl server, or **Another agent** with its **Address** and **Key** | the server's | Not shown while an account runs the agent. **Advanced** has **Trust a test server** (off), for a test service you run |

### Phone assistant

**Use as phone assistant** (off by default) makes the app selectable as
Android's digital assistant. See [The phone assistant](./assistant.md).

### Updates

| Setting | Default | Meaning |
|---|---|---|
| **Check for updates** | | Asks GitHub now |
| **Check automatically** | off | Ask GitHub once a day. See [Updates](./updates.md) |

## Fixed values

These are constants in the code rather than settings. They are listed here so
that a behaviour can be traced to its number.

| Value | Where | Meaning |
|---|---|---|
| 8787 | `Endpoint.DEFAULT_PORT` | Port given to a bare host |
| 4 s | `ServerClient.CONNECT_TIMEOUT_MS` | How long to wait for the server to accept a connection (the desktop app's value) |
| 30 s | `ServerClient.READ_TIMEOUT_MS` | How long a transcription may take |
| 15 s | `VoxKeyboardService.PROBE_INTERVAL_MS` | Least time between checks of a server known to be up |
| 0.33 s | `VoxKeyboardService.MIN_SAMPLES` | Recordings shorter than this are dropped as mis-taps |
| 5 min | `Recorder.MAX_SAMPLES` | Longest recording, about 10 MB as a WAV |
| 0.8 s / 0.6 s / 45 s | `LiveClips` | Live text: first clip, least new audio between clips, and where it stops updating |
| 1.2 s / 80 ms | `LiveClips` | Live text: how far back a clip looks for a pause to end in, and the shortest pause |
| 600 dp / 420 dp / 416 dp | `BarLayout` | Wide-layout threshold, widest pill, narrowest bar that names the server in "Can't reach …" |
| 0.9.0 | `Compatibility.MIN_SERVER_VERSION` | Oldest server the keyboard accepts |
| 440 dp / 260 dp / 10 dp / 12 dp | `KeyboardPlacement` | Typing keyboard on a wide screen: widest, narrowest, gap to the screen's edge, gap to a bent fold |
| 52 dp / 42 dp / 500 dp | `KeyboardLayout` | Key row height, on a short screen, and what counts as short |
| 0.45 key | `KeyboardView.SWIPE_START` | How far a finger moves before a touch is a swipe |
| 4 dp | `KeyboardView.TRAIL_STEP_DP` | Spacing of the points the swipe trail is drawn through |
| 280 ms / 160 ms | `SwipeTrail.FADE_MS`, `LIFT_FADE_MS` | How long each part of the swipe trail lasts behind the finger; how long the trail takes to fade after the lift |
| 30% | `KeyboardView.TRAIL_TAIL_WIDTH` | The trail's width at its tail, as a share of its 7 dp head |
| Heavy click | `Haptics` | Touch feedback on every key and button (`EFFECT_HEAVY_CLICK`; `EFFECT_CLICK` with **Key click** set to Standard) |
| 0.4 s / 0.4 s, then 50 ms | `Typist.DOUBLE_TAP_MS`, `KeyboardView` | Double-tap Shift for caps lock; Delete starts repeating, then repeats every |
| 1.1 s | `Typist.SPACE_PERIOD_MS` | Two taps on space within this, after a word, type ". " |
| 3 | `Typist.SUGGESTIONS` | Places in the suggestions strip |
| 50,000 | `words_en.txt` | Words the typing keyboard knows |
| about 143,000 | `bigrams_en.txt` | Word pairs it uses for context |
| about 41,000 | `misspellings_en.txt` | Common misspellings a swipe may be drawn through ("recieve" for "receive") |
| 1.5 / 2.0 | `SwipeDecoder.LISTED_PENALTY`, `VARIANT_PENALTY` | How much less a swipe counts when it matches a listed misspelling, or a generated one-slip misspelling, rather than the word |
| Zipf 3.5, 4 letters | `SwipeDecoder.VARIANT_MIN_ZIPF`, `VARIANT_MIN_LENGTH` | Which words get generated one-slip misspellings |
| 1.6 key | `SwipeDecoder.PRUNE_RADIUS` | A word with a letter further than this from the swipe is not considered; nearer misses only cost points |
| 0.45 key / 1.5 | `SwipeDecoder.SHIFT_SIGMA`, `SHIFT_COST` | How far a whole swipe typically sits off its word's keys, and the least a shifted reading costs |
| 0.40 / 0.40 | `SwipeDecoder.FREQUENCY_WEIGHT`, `CONTEXT_WEIGHT` | How much a word's commonness, and the word before it, count against how well a swipe fits |

## Where settings are stored

In the app's private shared preferences, file `voxctrl_keys`:

| Key | Content |
|---|---|
| `endpoint` | The completed server address |
| `fingerprint` | The paired certificate's SHA-256, lowercase hex. Absent when not paired with an encrypted server |
| `api_key_sealed` | The API key, AES-256-GCM encrypted (12-byte IV followed by ciphertext, base64) under the Android Keystore key `voxctrl_keys_api_key` |
| `live_text` | boolean |
| `hands_free` | boolean: **Keep listening after "send"** (0.28.0) |
| `agent_pause_send`, `agent_pause_ms` | boolean and int (ms, 500 to 5000, default 2000): **Send after a pause** (0.34.0). From 0.45.0 also in hands-free conversations; `hands_free_pause_end` and `hands_free_pause_ms`, which held that before, are merged into these once and removed |
| `hands_free_echo_cancel` | boolean, default true: **Let me talk over the agent** (0.32.0) |
| `language`, `vocabulary` | strings |
| `sync_vocabulary` | boolean: **Sync with my account** (0.48.0) |
| `synced_words`, `synced_words_account`, `sync_vocabulary_problem` | The list as last agreed with the account (JSON: `words`, `version`), which agent and account that was, and why the last sync failed |
| `pill_position` | `left`, `center` or `right` |
| `keyboard_hand` | `right` or `left` |
| `key_click_strength` | `heavy` (Firm, the default) or `standard` |
| `voice_isolation` | boolean: send `X-VoxCtrl-Client` so the server keeps only your voice |
| `client_id` | 32 random hex digits; this keyboard's id on the server for voice isolation, made on first use |
| `agent_also_heard` | **Other spellings it answers to**, as typed (comma separated) |
| `legacy_agent_name_checked` | boolean: the old "Agent" placeholder for an unnamed hosted agent has been cleared (0.17.0) |
| `account_server` | The account server's `scheme://host[:port]`, kept after signing out |
| `account_session_sealed` | The session token while signed in, encrypted like the API key |
| `account_info` | JSON: who is signed in, as the account last said |
| `account_backup_sealed` | JSON of the settings signing in replaced, encrypted like the API key |
| `account_manages_speech`, `account_manages_agent` | booleans: which settings are the account's now |
| `account_renewed_at`, `account_agent_expires` | When the account was last asked, and when its agent token runs out |
| `remote_commands` | boolean: **Run commands on my PC** (0.27.0) |
| `account_problem`, `account_speech_problem` | What to show on the Account page about the last check |

None of it is backed up or transferred to a new device. See
[Privacy & Security](./privacy.md#what-is-stored-on-the-phone).

## On the server

The keyboard needs nothing configured on the server beyond a working
`voxctrl-server`. Two server settings are worth knowing about:

- `public_host` (`VOXCTRL_SERVER_PUBLIC_HOST`): set it to the server's tailnet
  name and pairing codes will carry that address, so the **Address** box can be
  left empty when pairing.
- `[tls] enabled`: the server's own encryption. Not needed over Tailscale;
  recommended on any other network.

Both are documented in VoxCtrl's
[server configuration reference](https://github.com/JRufer/VoxCtrl/blob/master/docs/server.md#configuration-reference).
