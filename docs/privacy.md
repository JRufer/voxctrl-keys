# Privacy & Security

A keyboard sees what you say and, in principle, everything you type. This page
states exactly what VoxCtrl Keys does with that, and how to check it.

## The short version

- Your voice goes to **one place: the VoxCtrl server whose address you
  entered**, or, with **This phone** chosen for dictation, nowhere: it is
  transcribed on the phone ([On-device transcription](./on-device.md)). No
  analytics, no crash reporting, and no account unless you sign in to one
  ([VoxCtrl account](#voxctrl-account)); then that server is the VoxCtrl
  service's.
- **The only other thing the app contacts is GitHub, to check for updates**,
  when you press Check for updates, or once a day if you turn automatic checks
  on (they are off by default). That request says the app's name and version
  and nothing else. See [Updates](./updates.md). The only other request is
  a speech or voice model's download from **Hugging Face**, when you press
  Download, turn on the on-phone reply voice, or sign in to an account; it
  carries no identifier either (see below). And when a hosted agent proves
  itself with Intel TDX hardware, the app fetches Intel's public certificates
  and revocation lists for that proof from **Intel** (see below).
- **What you say to the AI agent goes to your server too**, and from there to
  the agent your server is set up with. Or, if you choose a hosted agent in
  the settings, straight to that service (the one other place the app can
  talk to; see [Hosted agents](#hosted-agents)). Nothing is sent to an agent
  unless you say the wake word and its name, reply while the button is green,
  use the phone-assistant sheet, or record notes.
- **Audio is held in memory** while you dictate and sent to your server as
  you speak (and again whole, if sending it that way did not work, once you
  stop). It is never written to the phone's storage.
- **Text is not kept.** The transcript is typed into the app you are using and
  forgotten. There is no history. The one exception is what you make with
  **Record notes** ([below](#recording-notes)).
- **What you type stays on the phone.** The typing keyboard sends nothing
  anywhere: swipes are decoded and suggestions looked up on the phone, from a
  word list that ships with the app. It keeps only the word being typed, in
  memory, and learns nothing. It reads the character before the cursor to
  decide spacing and capitals, as dictation does when it starts, and the
  word before the cursor (from the last few dozen characters) to rank words
  that usually follow it.
- **The microphone is open only between your tap to start and your tap to
  stop**, and closes immediately if the keyboard is hidden.

## What leaves the phone

Every request below goes to the configured server. A hosted agent, a VoxCtrl
account, the update check and model downloads, below, are the only things that
go anywhere else.

| When | What is sent | Why |
|---|---|---|
| The keyboard appears (at most every 15 s) | `GET /health`, and `GET /v1/models` with the API key | To show whether the server is reachable |
| While you speak, with live text on | The recording so far, as a WAV file, a few times a second, plus the language and "names and jargon" settings if set, and the wake phrases and the agent's name while commands for the agent are on | To show words as you speak |
| While you speak, a dictation for the server (0.33.0) | The recording, as a WAV file sent as it is recorded, with the same two settings. Throwing the dictation away, or a slip of the thumb, cuts it off | To get the transcript, and so the server can isolate your voice as you go |
| When you stop | Only if sending as you spoke did not work, or for a hands-free part: the whole recording, as a WAV file, with the same two settings | To get the transcript |
| With **Keep listening after "send"**, each time "send" ends a part | That part of the recording, as a WAV file, with the same two settings. Each part is sent once; the check for the word "send" itself runs on the phone and sends nothing | To get that part's transcript |
| **Save and test** in the settings | The same two requests | To verify the address and key |
| The settings open, with a server set up | `GET /v1/voice-sample` with the client id | To show whether voice isolation is available and on |
| You turn **Only transcribe my voice** on (or record again while it is on) | Your 20-second voice sample, as a WAV file, with the client id | The server keeps it to recognise your voice |
| You turn it off | `DELETE /v1/voice-sample` with the client id | The server removes your voice sample |
| After each successful check of the server | `GET /v1/agent` with the client id | To know whether the server has an AI agent and what it is called |
| A dictation is for the agent | The transcript, as text, with the client id and where it was said (`keys` or `assistant`) | The server passes it to its agent and streams the reply back |
| A reply is read aloud | Each sentence of the reply, as text | The server turns it into speech |
| You say yes or no to an approval, stop, or "Hey Carl, we're done" | That answer | To approve or deny a command, stop the run, or end the conversation |

The requests carry a `User-Agent` of `voxctrl-keys` and nothing that
identifies you or the device. With voice isolation on they also carry
`X-VoxCtrl-Client`: 32 random hex digits made by the app, not derived from
the device or from you, so your own server can find your voice sample.

**Your voice sample** is the one recording that is kept anywhere: on your own
server, in VoxCtrl's data folder, for as long as voice isolation is on. On the
phone it is held in memory only, like every recording, and dropped when you
leave the settings. Turning the switch off deletes it from the server. What the server does with a recording is the
server's side: `voxctrl-server` keeps audio in memory for the length of the
request and logs durations, never content. See VoxCtrl's
[server security notes](https://github.com/JRufer/VoxCtrl/blob/master/docs/server.md#security).

**What you say to the agent** is kept by your server only in memory (its last
100 turns, so the desktop app's History can show them) and by the agent
itself, which keeps its own record of every conversation, as it does for any
chat. On the phone nothing of it is stored: the reply is on screen and in
memory until the panel closes. Spoken replies are held in memory while they
play.

## Hosted agents

With a hosted agent (**Another agent**, or your account's) in Settings → **Vox AI Agent** → **Connection**, agent turns go to the
address entered there instead of to your server. The requests are listed in
[Server Protocol](./protocol.md#hosted-agents). A setup link
([Setup links](./protocol.md#setup-links)) only fills in these settings, after
you agree; opening it sends nothing anywhere, and its key is never logged.
What goes to the service:

- your key for it, in `Authorization`, and the `voxctrl-keys` User-Agent; no
  client id and nothing else that identifies the phone;
- what you said to the agent, with the instructions the keyboard adds, and,
  when you ask it to write into or rewrite the field you are in, that field's
  text (never from a password field), exactly as with the server's agent;
- a random conversation id, kept in memory only, and the one local action the
  phone offers (copy to clipboard), by name;
- your yes or no to its approvals, and whether a local action you approved
  worked;
- your description of its personality (soul.md), only when you tap **Save** (from 0.19.0). The
  service keeps it with your account; the phone keeps no copy.
- your memory file, only when you tap **Save memory** (from 0.31.0). The
  service keeps it with your account (the agent also adds the facts you tell
  it to keep); the phone reads it to show it and keeps no copy.
- a skill's text, only when you tap **Save skill** (from 0.23.0). The
  service keeps your skills with your account; the phone reads the list and
  the skill you open, and keeps no copy.

The key is stored encrypted with a key held in the Android Keystore, like the
server's API key, and is not backed up. The service keeps the conversation
under its own policy.

When the service offers an end-to-end encrypted session (from 0.9.0; see
[Server Protocol](./protocol.md#sealed-transport)), the requests above, the
key included, are sealed on the phone for the service's enclave: whoever
carries or terminates the connection sees only ciphertext and the size and
timing of requests. Before it sends anything the phone checks the service's
Intel TDX proof (0.39.0) against the published and the signed, approved server builds (0.49.0). A service that proves itself only with a test attestation is not
sent anything, not even the key, unless you turn on **Trust a test
server** (off by default); then it is shown as **encrypted, not
attested**. A service
that offers no session gets plain requests protected only by HTTPS, and is
shown as **not end-to-end encrypted** when it says it is a test service; one
in production mode that offers none is not sent anything. An address without
`https://` on the public internet is warned about in the settings unless the
requests go sealed.

From 0.38.0 the phone holds the account's data key, encrypted under the
Android Keystore, and releases it to the enclave inside the sealed session only,
after that check. The enclave needs it to open what you have stored.

### Vox AI

What Settings → Privacy and about says about the Vox AI service, and its limits:

- **Encrypted end to end, in an enclave.** Agent requests are sealed on the
  phone and opened inside an Intel TDX machine whose memory its host and its
  operator cannot read.
- **Stored encrypted.** Conversations, memory and skills are encrypted with a
  key only your devices keep.
- **What goes further.** The enclave sends the request to a language model run
  by another provider (Chutes). From server build d9f474f on, Vox AI first checks
  that machine's hardware proof with Intel and NVIDIA and encrypts the request to
  it, and sends nothing if the check fails; on most of these machines, which
  software runs inside is still the provider's word. Older builds only relied on
  the provider listing it as an enclave. Web searches go to a search provider,
  which gets the words of the search. Neither gets your account details.
- **Not covered.** Your account's name, email, plan and usage counts, commands
  for your PC ([below](#voxctrl-account)), and dictation sent to a speech server,
  which is outside the enclave. Dictation on the phone leaves nothing to cover.

### Phone signals

With **What it can use → Location** on (0.40.0, off by default), Vox AI may ask
the phone where it is when a question needs it. The phone then sends the
hosted agent, and nothing else:

- the latitude and longitude rounded to two decimals (about 1 km);
- the city, region and two-letter country, when Android's geocoder can name
  them. On most phones that geocoder is a Google service, which is asked with
  the same rounded coordinates, never the exact fix.

The agent's service uses the answer for that one request: it passes the
rounded coordinates, city and country to its web search provider and the
coordinates to its weather provider, with no account or user id, and does not
store it. The model reads it, as it reads everything you ask. What the reply
says ("the café on Main Street") is kept with the conversation like any reply.
A reply that used your location says **Used your location** underneath.

With **What it can use → Phone's status** on (0.41.0), Vox AI may ask for the
battery level, whether it is charging, the kind of network (Wi-Fi, mobile,
wired or offline) and whether Do Not Disturb is on. Nothing else about the
phone, such as its name, carrier or network name, is sent.

With **What it can use → App and field type** on (0.41.0), every request from the
keyboard names the app you are typing in (its package, such as
`com.google.android.gm`, and its name) and the kind of field (a search box, a
chat message, an email body). It is part of the request's instructions, so
the service keeps it only as long as it keeps the request. The field's text is
never part of it, and nothing is sent for a password field.

With **What it can use → Calendar** on (0.42.0), Vox AI may ask for the events in
a range of up to seven days: each event's title, start and end, whether it
is all day, and its place, at most 30 events. Attendees, notes, reminders and
which account a calendar belongs to are never read. The service does not
store the answer, and because event titles can come from other people, a
request that read the calendar needs your yes before it saves anything to
memory.

With **What it can use → Contacts** on (0.42.0), Vox AI may ask for the contacts
matching a name it was given: at most five, each with its name, numbers and
email addresses and their labels. The phone never sends the address book,
and the service does not store the answer. The name looked up is sent to the
service, but its record of the request says only "checking your contacts".

### Phone actions

With a **Phone actions** switch on (0.43.0, each off by default), Vox AI may
ask the phone to start a call, start a text, add a calendar event or open
directions. What it asks is written by the service, so the phone checks it
and, for calls, texts and events, shows and reads out exactly what will
happen and does nothing without your yes. The number, the message, the
event and the destination are in the request from the service, because the
model wrote them; the service's record of the request names only the kind
("a phone call (asking you first)"), never the person, number, message or
place. What the phone sends back is a fixed note ("Calling now.").

The actions go to your phone's own apps: the call to the phone app, the text
to your messaging app (which you send it from; Keys never sends a text
itself), the event to your calendar, and directions to your maps app, which
then talks to its own service as it always does. Keys opens no connection
for any of them.

Every turn also carries the phone's language and region (`locale`, such as
`en-US`), so replies and search results fit where you are; it has no switch,
and says less than the time zone already sent.

**GitHub** hears from the app for updates: one request to
`api.github.com` per check, and the download when you press Install. See
[Updates](./updates.md#what-github-sees). From 0.49.0 it also hears from the
app when it checks a hosted agent's TDX proof: one request to
`raw.githubusercontent.com` for the public, signed list of approved server
builds, at most twice a day unless the server runs a build the app doesn't
know. It carries only a `User-Agent` with the app's name, and nothing about
you or your account. See [protocol.md](./protocol.md#sealed-transport),
"Signed approvals".

**Hugging Face** hears from the app only when it downloads a model: when you
press **Download** on the Where dictation runs page or for the reply voice, turn on
**Speak replies on this phone**, sign in to an account (which speaks replies
on the phone), pick Pocket TTS or NeuTTS as the voice model, or a reply first
uses a catalog voice (256 to 660 KB). Each file is
one request to `huggingface.co`, redirected
to its file storage (`*.hf.co`), carrying only a `User-Agent` with the app's
name and version. Redirects anywhere else, or over plain HTTP, are refused.
Dictation on the phone sends nothing anywhere. See
[On-device transcription](./on-device.md#downloading).

**Intel** hears from the app only when it checks a hosted agent's TDX
proof (0.39.0): four requests, to `api.trustedservices.intel.com` (the
revocation list for the platform's certificate authority, the TCB info for
the server's platform family, the quoting enclave's identity) and
`certificates.trustedservices.intel.com` (the root CA's revocation list),
carrying only a `User-Agent` with the app's name. They say which family of
Intel server the agent runs on, which the agent's own proof already says,
and nothing about you. The answers are kept in memory for up to 6 hours. See
[protocol.md](./protocol.md#sealed-transport), "Hardware attestation".

## VoxCtrl account

Signing in under Settings → Account is optional. The requests are listed in
[Server Protocol](./protocol.md#accounts). What goes to the account server:

- your username and password, **once**, when you press Sign in, and only over
  `https://` (or to this phone itself, for development). The password is not
  stored;
- a device name, `VoxCtrl Keys on <phone model>`, so the account's list of
  sessions can tell this phone apart;
- afterwards only the session token: about every 6 hours while you use the
  keyboard, to fetch a fresh agent token; the agent's name when you change it;
  the reply voice when you pick one; and your current and new password when
  you change it;
- with **Run commands on my PC** on: a request for the PC's command names
  and labels (at most every 30 seconds, during agent turns), and, for each
  command you approve, its name and the exact text. That text passes through
  the account server to your PC over HTTPS but is **not** end-to-end
  encrypted like agent turns; the account server keeps it only until the PC
  answers and does not log it;
- a recording of a voice, **only** when you make a voice of your own under
  Settings → Vox AI Agent → Reply voice and tick that it is your voice or the speaker agreed. The
  account sends it to Gradium, which makes it into a voice file; the account
  keeps the file (about 256 KB) and not the recording, and the phone downloads
  the file to speak in it.

With **Pocket TTS** picked as the voice model (Settings → Vox AI Agent → Reply voice), a voice of
your own is made on the phone instead: the recording or chosen file is not
sent anywhere, signed in or not. The first 10 seconds of it are kept on the
phone (`models/pocket-tts-en/own/`, not backed up) to speak in that voice,
until you remove the voice.

With **NeuTTS**, a voice of your own is made on the phone too, from the
recording and the words said in it. The words are filled in by your dictation
engine: with dictation on this phone nothing leaves it, and with a speech
server the recording (at most 10 seconds) is sent **there**, once, like any
dictation. The voice and the words are kept on the phone
(`models/neutts-mini-1/own/`, not backed up) until you remove it; the recording
is not kept. Picking a voice you made with Pocket TTS makes a NeuTTS voice from
the recording kept with it, in the same way: if its words have to come from a
speech server, the app says so and asks before sending it. The NeuTTS runtime's usage reports are compiled out.

Signed in, agent replies are spoken **on the phone** (docs/on-device.md,
"Reply voice on this phone"): the text of a reply is not sent anywhere to be
spoken, and no reply audio crosses the network, once the voice model is
downloaded.

The account answers with your name, email and plan, and the hosted speech
server's address and key and the hosted agent's address and token. From then
on dictation goes to that speech server (or stays on the phone, with This
phone chosen), replies are spoken on the phone, and agent turns go to that agent, exactly as described
above and under [Hosted agents](#hosted-agents). The session token and the
copy of your own settings kept for signing out are encrypted like the API key
and not backed up. Signing out tells the account server to end the session and
deletes both.

## The connection

Whether the audio is protected in transit depends on the address, and the
settings screen says which case you are in:

| Address | Protection |
|---|---|
| Paired with a server that has encryption on (`https://`, certificate pinned) | TLS. The keyboard accepts only the one certificate whose fingerprint came in the pairing code, and never falls back to `http://` for that server |
| A Tailscale address (`100.64.0.0/10`, `*.ts.net`, `fd7a:115c:a1e0::/48`) over `http://` | WireGuard, end to end between the phone and the server |
| A private or local address over `http://` | **None.** Fine on a network you trust; otherwise turn on the server's encryption |
| A public address over `http://` | **None, across the internet.** The settings screen shows a warning. Do not use this |
| Any other `https://` address (a reverse proxy) | TLS, verified against the phone's trusted certificate authorities |

The app permits plain HTTP (`usesCleartextTraffic`) because a tailnet or a
home network is the normal way to reach a VoxCtrl server, and on a tailnet a
second layer of TLS adds nothing.

**Pinning.** An encrypted VoxCtrl server makes its own certificate, which no
authority vouches for. Trust comes from the pairing code, which carries the
certificate's SHA-256 fingerprint. The keyboard compares the fingerprint of the
certificate the server presents and refuses anything else with *"The server's
certificate is not the one this keyboard was paired with."* The server's name
is not compared with the address, since a home server is reached by whatever
address it has that day; the TLS handshake still proves the server holds the
certificate's private key.

## What is stored on the phone

In the app's private preferences (`voxctrl_keys`), readable by this app only:

| | Stored as |
|---|---|
| Server address | Plain text |
| Certificate fingerprint (if paired with an encrypted server) | Plain text; it is not a secret |
| API key | **Encrypted** with AES-256-GCM under a key held in the Android Keystore, which never leaves the device's secure hardware where the phone has it |
| Account session token, and the copy of your own settings kept while signed in | **Encrypted**, the same way |
| Who is signed in (username, name, email, plan) | Plain text, while signed in |
| Live text on/off, language, names and jargon, microphone position | Plain text |
| Voice shortcuts: names and the text they type | Plain text, so not a place for passwords. Never sent anywhere: a shortcut's text goes only into the field you dictate into |
| Names and jargon as last synced, and with which account, while **Sync with my account** is on | Plain text |
| Where dictation runs, the chosen model, its thread count | Plain text |
| Reminders' alarms: the agent's task ids and due times, and which were shown | Plain text, in `reminder_alarms`. The reminder's words are held only by Android's alarm until it goes off |

Downloaded speech models are files in the app's no-backup folder; they hold
no data of yours.

Nothing is backed up: `allowBackup` is off and the data-extraction rules
exclude everything from both cloud backup and device-to-device transfer, so a
new phone has to be paired again. Uninstalling removes it all.

No audio, no transcript and nothing typed is ever stored. The typing
keyboard's word list and word pairs are read-only and part of the app;
nothing is added to them. A recording the server did not
answer for is kept **in memory** for the Retry button and is dropped when you
tap the X, when the keyboard is hidden, or when the app's process ends.

<a id="recording-notes"></a>

## Recording notes

Only when you tap **Record notes** (0.46.0), and until you tap Stop:

- **The audio** is held in memory in parts of under half a minute, turned into
  text where your dictation runs (this phone, or one `POST
  /v1/audio/transcriptions` per part to the speech server), and dropped. It is
  never written to storage.
- **The text** goes to your hosted agent, which writes the notes
  (`POST /v1/notes`) and stores neither the text nor the notes.
- **The transcript and the notes are kept on this phone**, as files private to
  the app and in no backup, until you delete them. Signing out does not delete
  them. A to-do is sent to the agent's list only when you tick it and tap Add.

A recording holds other people's words, so tell them. See
[Recording notes](./recording-notes.md).

<a id="daily"></a>

## Scheduled skills, to-dos and past conversations

Only with a hosted agent, and all of it goes to that agent alone (0.47.0):

- **Run on this phone** (off until you turn it on) sends one turn to your agent
  at the times you set, with nobody using the phone. The turn holds the skill's
  name. If **Calendar** or **Phone's status** is on, the agent may read those
  during it, as during any question. The reply is shown in a notification,
  which Android hides on the lock screen if you hide sensitive notifications
  there. The phone keeps each scheduled skill's id, name, schedule and last
  time, and not the replies.
- **To-dos** and **Past conversations** are read from the agent when you open
  the page and are not stored on the phone. Search happens on the phone.
- **Keep conversations for** and **Delete** remove messages from the agent's
  service.

See [Daily](./daily.md).

- **Sync with my account** (off until you turn it on) sends your names and
  jargon to your agent's service, which keeps the list encrypted with your
  account's key for your other devices. The agent's model is not shown it.

See [Synced words](./synced-words.md).

## Permissions

| Permission | Why |
|---|---|
| `RECORD_AUDIO` | To record a dictation, or a recording for notes |
| `INTERNET` | To reach your server (or your account's), a hosted agent, Intel to check its hardware proof, GitHub for updates and the approved server builds, and Hugging Face for model downloads. Android has no narrower permission |
| `SYSTEM_ALERT_WINDOW` ("Display over other apps") | Only for the floating reply bubble. Not granted until you turn that on and allow it on Android's own screen; without it replies show in the keyboard's panel |
| `REQUEST_INSTALL_PACKAGES` | To hand a downloaded, verified update to Android, which asks you before installing it |
| `VIBRATE` | The keys' touch feedback, which is a stronger click than Android's own key tap (see [The Typing Keyboard](./typing.md#touch-feedback)). Granted at install, with no prompt |
| `POST_NOTIFICATIONS` | Reminders and timers you asked the agent to set (0.21.0). Asked for once, on Android 13 and later, the first time the settings open with the agent on. Also the notification with Stop while recording for notes, and the one when they are ready (0.46.0), and what a scheduled skill has to say (0.47.0) |
| `USE_EXACT_ALARM`, `SCHEDULE_EXACT_ALARM` (Android 12 only) | So a reminder goes off, and a scheduled skill runs, on time rather than minutes late. Granted at install |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE` | Only while the phone-assistant sheet is listening (0.35.1): without a microphone service Android gives the sheet silence when no keyboard is up. It stops when the sheet stops listening (see [The phone assistant](./assistant.md#the-microphone)). Also from **Record notes** until its notes are done (0.46.0), so recording carries on with the screen off; and, without the microphone, while a scheduled skill runs (0.47.0). Granted at install |
| `WAKE_LOCK` | Only from **Record notes** until its notes are done (0.46.0), so the recording is turned into text with the screen off; and while a scheduled skill runs, under three minutes (0.47.0). Granted at install |
| `ACCESS_COARSE_LOCATION` | Only with **What it can use → Location** on (0.40.0): the phone's approximate location, read when Vox AI asks for it to answer a question, while the keyboard or assistant sheet is open. Asked for when you turn the switch on. No precise or background location is requested |
| `READ_CALENDAR` | Only with **What it can use → Calendar** on (0.42.0): the events in the range Vox AI asks for, read when a question needs them. Asked for when you turn the switch on. Nothing is written |
| `READ_CONTACTS` | Only with **What it can use → Contacts** on (0.42.0): the contacts matching a name Vox AI asks for. Asked for when you turn the switch on. Nothing is written |
| `CALL_PHONE` | Only with **Phone actions → Calls** on (0.43.0): to start a call Vox AI asked for, after you say yes. Asked for when you turn the switch on; without it the dialer opens with the number instead |
| `WRITE_CALENDAR` (with `READ_CALENDAR`) | Only with **Phone actions → Calendar events** on (0.43.0): to add an event Vox AI asked for to your main calendar, after you say yes, and to find which calendar that is. Asked for when you turn the switch on; without it the calendar app opens with the event filled in instead |
| `ACCESS_NETWORK_STATE` | Only for **What it can use → Phone's status** (0.41.0): whether the phone is on Wi-Fi, mobile data or offline. Granted at install |
| `RECEIVE_BOOT_COMPLETED` | Alarms do not survive a restart: after one, the app fetches the agent's reminders, and its skills if **Run on this phone** is on, and sets their alarms again. Nothing else runs at boot |

That is the whole list. There is no storage or contacts permission, and
location is approximate and only with its switch on. Besides the keyboard itself, which Android runs only while
it is the selected keyboard, the app has the phone-assistant services, which
are switched off until you turn on **Use as phone assistant** and run only
while its sheet is open.

**Android's warning when you turn the keyboard on** ("this input method may be
able to collect all the text you type") is shown for every third-party
keyboard. For this one: what you tap or swipe on its typing keyboard is
turned into text on the phone and typed into the field, and is not stored or
sent. The text crossing the network is the transcript coming back from your
server, what you say to the agent, and, while you talk to the agent, the text
already in the field you are in, and what you selected in it (so it can finish or rewrite it), going to
your server for the agent. It is never read from a password field, and is not kept on the
phone (see [Talking to the agent](./agent.md#putting-answers-in-your-text)).

## How to verify

- **Read the code.** Network access is in two classes in `core`:
  `ServerClient.kt` (your server, a hosted agent you entered, the
  account server you sign in to, and for a TDX proof Intel's collateral and
  the signed list of approved builds on GitHub; a
  hosted agent's sealed session, `SealedSession.kt`, posts through it too)
  and `UpdateCheck.kt` (GitHub, for updates), and one more for model
  downloads, `ModelDownload.kt` (Hugging Face, only on Download).
  Search the repository for `openConnection` to confirm there is no other. The manifest (`app/src/main/AndroidManifest.xml`)
  lists the permissions.
- **Watch the traffic.** With the phone on your tailnet, the server's log shows
  each request the keyboard makes (`Transcribed 1.4s of audio in … ms`).
  Tailscale's own app, or a firewall app, will show the keyboard connecting to
  that one address only.
- **Check the microphone indicator.** Android shows its green microphone dot
  whenever any app records. It should appear when you tap the microphone and
  disappear when you tap again or leave the app.

## Not yet done

- The app has not been through an independent security review.
- There is no option to require the screen to be unlocked before dictating
  from the lock screen's reply field; the keyboard behaves there as it does
  anywhere else.
