# Server Protocol

This is the keyboard's side of the contract with `voxctrl-server`: every
request it makes and everything it relies on in the answers. It is **client
contract revision 1** (`Compatibility.PROTOCOL_REVISION`).

The server's side is documented in the VoxCtrl repository:

- [`docs/server.md`, "API reference"](https://github.com/JRufer/VoxCtrl/blob/master/docs/server.md#api-reference):
  the full API.
- [`docs/clients.md`](https://github.com/JRufer/VoxCtrl/blob/master/docs/clients.md):
  the part of it that clients outside that repository depend on, and the rules
  for changing it.

If this page and the server disagree, the server's behaviour is the truth and
this page (and probably the code) has a bug. See
[Keeping in Sync with VoxCtrl](./sync-with-voxctrl.md).

**Contents**

1. [Summary](#summary)
2. [Addresses](#addresses)
3. [Authentication](#authentication)
4. [`GET /health`](#get-health)
5. [`GET /v1/models`](#get-v1models)
6. [`POST /v1/audio/transcriptions`](#post-v1audiotranscriptions)
7. [Errors](#errors)
8. [Live text](#live-text)
9. [Pairing codes](#pairing-codes)
10. [Encryption and pinning](#encryption-and-pinning)
11. [Agent conversations](#agent-conversations)
12. [Reply voice](#reply-voice)
13. [Hosted agents](#hosted-agents)
14. [Setup links](#setup-links)
15. [Accounts](#accounts)
16. [What the keyboard does not use](#what-the-keyboard-does-not-use)
17. [Differences from the desktop client](#differences-from-the-desktop-client)
18. [Not the server: GitHub](#not-the-server-github)

---

## Summary

| Request | Key | Used for | Relies on |
|---|---|---|---|
| `GET /health` | No | Status dot; version check | JSON object. `version` (string), `model` (string), `cleanup`, `tts` (booleans), `contract` (number, from server 0.9.19). All optional to the keyboard |
| `GET /v1/models` | Yes | Proving the key is accepted | Status 200 means accepted; 401 means refused. `data[0].id` is used as the model name if `/health` gave none |
| `POST /v1/audio/transcriptions` | Yes | Live text and the final transcript | Status 200 with a JSON object whose `text` is a string. Live clips carry `X-VoxCtrl-Purpose: live`; with voice isolation on, every request carries `X-VoxCtrl-Client` |
| `GET /v1/voice-sample` | Yes, plus client id | Voice isolation status in the settings | `available`, `enrolled` (booleans), `seconds` (number). 404 from a server before 0.9.25 means "not available" |
| `PUT /v1/voice-sample` | Yes, plus client id | Turning voice isolation on | Multipart part `audio`: the 20 s voice sample as a WAV. 200 means enrolled; otherwise the server's message is shown |
| `DELETE /v1/voice-sample` | Yes, plus client id | Turning voice isolation off | 200; 404 or 501 (no voice isolation on the server) are not errors |
| `GET /v1/agent` | Yes, plus client id | Whether the server has an AI agent, and its name | `available` (boolean), `name` (string). 404 from a server before agent conversations means "not available" |
| `POST /v1/agent/turns` | Yes, plus client id | One turn with the agent | A server-sent event stream; see [Agent conversations](#agent-conversations) |
| `POST /v1/agent/turns/{run}/stop` | Yes, plus client id | Stopping a run | 200 |
| `POST /v1/agent/turns/{run}/approval` | Yes, plus client id | Answering an approval | 200 |
| `DELETE /v1/agent/conversation` | Yes, plus client id | "Done with" the agent | 200; 404 or 501 are not errors |
| `POST /v1/audio/speech` | Yes | Reading a reply aloud | 200 with a 16-bit PCM WAV file |
| `GET /v1/audio/speech` | Yes | The reply voice picker | `available`, `custom_voices` (booleans), `engines` (`id`, `name`, `voices`, `custom_voices`). 404 means no speech |
| `GET /v1/voices` | Yes, plus client id | Voices this keyboard uploaded | `voices`: `[{name, fingerprint}]` |
| `PUT /v1/voices/{name}` | Yes, plus client id | Adding a reply voice | Multipart `audio` (a WAV), `transcript`, `fingerprint`. 200 means stored |
| `DELETE /v1/voices/{name}` | Yes, plus client id | Removing one | 200; 404 is not an error |
| `GET /v1/agent/voice` | Yes | Which reply voice is set | `shared` (boolean), `engine`, `voice` (strings or null) |
| `PUT` / `DELETE /v1/agent/voice` | Yes (plus client id for an uploaded voice) | Picking a reply voice, or going back to the default | 200. With a per-user key, 403 from a server before 1.0.16 |
| `GET` / `PUT /v1/agent/memory` | Yes | The Memory page in Settings → **Vox AI Agent**, for the hosted agent behind the server (VoxCtrl 1.0.38) | `memory` (string, Markdown, empty when nothing is saved), `updated_at` (null until saved), `max_chars`. `PUT` sends `{"memory"}` (blank empties it). 404 or 405: "too old"; a Hermes agent's `502` and a per-user key's `403` show their `error.message` |
| `GET` / `PUT /v1/agent/soul` | Yes | The Personality (soul.md) page in Settings → **Vox AI Agent**, for the hosted agent behind the server (VoxCtrl 1.0.23) | `soul` (string), `default` (boolean), `updated_at`, `max_chars`. `PUT` sends `{"soul"}` (blank: the default). 404 or 405: "too old"; a Hermes agent's `502` and a per-user key's `403` show their `error.message` |
| `DELETE /v1/agent/skills/{id}` | Yes | Delete skill (0.26.0) | 2xx. Not served by VoxCtrl 1.0.28: 404 or 405 shows "can't delete skills yet. Update it"; the agent's refusals come as `502` as above |
| `GET` / `POST /v1/agent/skills`, `GET` / `PUT /v1/agent/skills/{id}` | Yes | The Skills page in Settings → **Vox AI Agent**, for the hosted agent behind the server (VoxCtrl 1.0.28) | The same shapes as the hosted agent's `/v1/skills` (below). 404 or 405: "too old"; the agent's refusals come as `502` with its `error.message`, shown as it is; a per-user key's `403` likewise |
| `POST /v1/agent/export`, `POST /v1/agent/import` | Yes | Backup in Settings → **Vox AI Agent** → **Devices and backup** (0.30.0), for the hosted agent behind the server (VoxCtrl 1.0.37) | The same shapes as the hosted agent's `/v1/me/export` and `/v1/me/import` (below). 404 or 405: "too old"; a body that is not an export is refused on the phone; the agent's refusals come as `502` with its `error.message` |

With a hosted agent chosen, agent turns go to that service instead, and the
`/v1/agent/*` routes are not used; see [Hosted agents](#hosted-agents).
Dictation and speech stay on the VoxCtrl server.

Minimum server version: **0.9.0** (`Compatibility.MIN_SERVER_VERSION`), the
first release with `voxctrl-server`. A server whose `/health` reports an older
version is refused in the settings; one that reports no readable version is
accepted.

**Contract revision.** From 0.9.19 a server's `/health` also reports
`contract`, the [client contract revision](https://github.com/JRufer/VoxCtrl/blob/master/docs/clients.md#client-contract-revisions)
it speaks. One higher than `Compatibility.PROTOCOL_REVISION` means the server
has changed something the keyboard relies on: the settings say to update the
keyboard, and the bar shows **Update VoxCtrl Keys** (`INCOMPATIBLE`). No
`contract` means revision 1.

## Addresses

The keyboard stores one address, the server's `/v1` base, for example
`http://homeserver:8787/v1`. What a user types is completed by the same rules
as the desktop app's `normalizeServerAddress`:

| Typed | Stored |
|---|---|
| `homeserver` | `http://homeserver:8787/v1` |
| `homeserver:9000` | `http://homeserver:9000/v1` |
| `https://voxctrl.example.com` | `https://voxctrl.example.com/v1` |
| `http://10.0.0.2:8787/v1/` | `http://10.0.0.2:8787/v1` |

Only an address typed without a scheme gets the default port 8787. With a
certificate fingerprint saved, a bare host is completed with `https://`.

URLs are built from the stored address as in the desktop app's
`normalize_transcription_url` and `normalize_models_url`:
`…/v1/audio/transcriptions` and `…/v1/models`. `/health` is at the root of the
same scheme, host and port.

## Authentication

`Authorization: Bearer <api key>` on every request except `/health`. A server
started with `require_api_key = false` hands out no key in its pairing code;
the keyboard then sends no `Authorization` header.

Every request also carries `Accept: application/json` and
`User-Agent: voxctrl-keys`. `X-VoxCtrl-Client` (a random id made once and
kept) goes only where the table above says "plus client id", and on
transcriptions while voice isolation is on.

## `GET /health`

```http
GET /health
```

```json
{"status":"ok","version":"0.9.20","contract":1,"min_client":"0.9.0","model":"parakeet/tdt-0.6b-v3","cleanup":false,"tts":true,"llm":false}
```

The keyboard reads `version` and `model` for the settings screen, and
`contract` for the compatibility check above. `min_client` names the oldest
VoxCtrl *desktop app* the server works with; the keyboard has its own version
numbers and does not read it. A non-200
answer or a body that is not a JSON object is not an error by itself: the
check goes on to `/v1/models`, so an OpenAI-compatible server without
`/health` still passes.

## `GET /v1/models`

```http
GET /v1/models
Authorization: Bearer vx_…
```

```json
{"object":"list","data":[{"id":"parakeet/tdt-0.6b-v3","object":"model","owned_by":"voxctrl"}]}
```

Anything other than 200 fails the check; see [Errors](#errors).

## `POST /v1/audio/transcriptions`

A `multipart/form-data` request with a fixed `Content-Length`, or, for a
dictation going to the server, the same request streamed while it is recorded
(see [Streamed dictation](#streamed-dictation) below).

| Field | Sent | Value |
|---|---|---|
| `response_format` | Always | `json` |
| `prompt` | When **Names and jargon** is not empty, and always while commands for the agent are on | Without an agent: that setting, as typed. With one: the desktop app's sentence naming the wake phrases ("Vox Control" and "Hey" with the agent's name, "Hey Vox" for an agent with no name; `voxctrl-commands` `recognition_opening`), then `Vocabulary:` and the setting's words, capped at 600 characters (`RecognitionPrompt`). The assistant sheet sends the setting as typed |
| `language` | When **Language** is not empty | That setting |
| `file` | Always, last | The recording. `filename="dictation.wav"`, `Content-Type: audio/wav` |

`model` is not sent; the server ignores it.

**Headers.** A live-text clip carries `X-VoxCtrl-Purpose: live`; the final
upload carries no such header. See [Live text](#live-text). While voice
isolation is on, every request also carries `X-VoxCtrl-Client`; see
[Voice isolation](#voice-isolation).

**Audio.** A complete WAV file: RIFF header, PCM format tag 1, **16 kHz, mono,
16-bit**, little-endian. This is what the desktop app sends and what the
server accepts without converting. At most five minutes, about 9.6 MB, against
the server's default `max_upload_mb` of 256.

**Answer.**

```json
{"text":"Hello from the server.","language":"en","duration":2.4}
```

The keyboard uses `text` only, trimmed of surrounding whitespace, with the
tags some engines write for what is not speech taken out (`SoundTags`):
anything in square brackets, such as whisper.cpp's `[BLANK_AUDIO]` or
`[MUSIC]`, `♪`, and round brackets or asterisks around a short description of
a sound, such as `(silence)` or `*coughs*`. Other round brackets are kept. An
empty `text`, or one with nothing left once tags are out, is a valid answer
meaning nothing was recognised: nothing is typed and the bar says "Didn't
catch that".

**Timeouts.** 4 s to connect. 90 s for the answer to a finished dictation
(`ServerClient.DICTATION_READ_TIMEOUT_MS`): a server isolating a long
dictation on its CPU can take a while, and this is the answer the user is
waiting for. 30 s for everything else. A server that took the request and did
not answer in time is `TIMEOUT`, not `UNREACHABLE`: the bar says **Server too
slow** and keeps the recording for Retry.

### Streamed dictation

From 0.33.0 a dictation for the server (not one transcribed on the phone, and
not a hands-free recording, which goes in parts) is sent while the user
speaks, as the desktop app's streamed upload is
(`ServerClient.transcribeStreaming`):

- The request starts when recording starts, with `Transfer-Encoding:
  chunked` and the same fields as above. The `file` part begins with a 44-byte
  WAV header whose RIFF and data sizes are `0xFFFFFFFF` (the length is not
  known yet), then each 100 ms chunk of samples as it is recorded, and the
  closing boundary when recording stops.
- A VoxCtrl server with voice isolation isolates such a dictation as it
  arrives (VoxCtrl 1.0.43), so after the user stops only the last moment is
  left to isolate; sent whole, all of it was isolated after the stop. A
  VoxCtrl server of any version takes it: it has read the desktop app's
  streamed uploads for a long time.
- An answer of 400, 411, 415, 501 or 505 (a server or proxy that will not
  take chunked requests; the desktop app's `streaming_rejected`), a stream
  that breaks, or one that sends nothing for `AudioFeed.STALL_MS` (8 s) after
  recording stops: the finished recording is sent whole, as above, with
  Retry if the server can't be reached. Any other answer (a wrong key, a busy
  server) is handled as for a whole upload, without sending again.
- A recording too short to be a dictation, one thrown away, and the keyboard
  closing all end the stream unfinished; the server drops a request it did
  not receive in full.
- On the JVM a streamed request answered 401 loses its error body, so a wrong
  key shows the keyboard's own words rather than the server's.
- The 90 s for the answer counts from when the recording stops: the request
  is open for as long as the user talks.

These are additions the server already accepted; the contract revision stays 1.

## Errors

The keyboard relies on OpenAI's error envelope, which the server uses for all
its errors:

```json
{"error":{"message":"The API key was not accepted. Check it against the api_key in the server's server.toml.","type":"authentication_error"}}
```

| Status | The keyboard treats it as | Shown |
|---|---|---|
| 401, 403 | `UNAUTHORIZED` | `error.message`, or a default asking to pair again |
| — (no answer in time) | `TIMEOUT` | On the final upload, **Server too slow** with Retry: the recording is kept. On a live clip, ignored |
| 503 | `BUSY` | On the final upload, **Server busy** with Retry: the recording is kept and nothing was run. On a live clip, ignored |
| 426 | `SERVER_ERROR` | `error.message`: an encrypted server asked over plain HTTP says to paste its pairing code |
| 400 without the error envelope, to an `http://` address | `WRONG_SCHEME` | Change the address to start with `https://`. This is what a TLS proxy (Tailscale, Caddy, nginx) answers to plain HTTP; used for hosted agents, where it is the first thing a mistyped address hits |
| Any other non-200 | `SERVER_ERROR` | `error.message`, or "The server answered with an error (HTTP *n*)" |
| No answer, refused connection, timeout | `UNREACHABLE` | "Can't reach *server*" with Retry |
| TLS failure caused by a certificate other than the pinned one | `CERTIFICATE_MISMATCH` | An explanation and a request to pair again |
| Any other TLS failure | `UNREACHABLE` | As above |

`error.type` is not read. `error.message` is shown to the user unchanged, so
the server's practice of writing each message to say what to do carries
through to the phone.

## Live text

There is no separate live endpoint. While recording, the keyboard sends the
recording **so far** to `POST /v1/audio/transcriptions`, exactly as above, and
shows the answer as composing text. This is the same approach as the desktop
app's live text with a remote engine.

- The first clip is sent after 0.8 s of audio.
- A clip is the recording from its start up to the latest pause between
  words in the last 1.2 s (a quiet stretch of at least 80 ms), or up to the
  newest audio when there was no pause. A clip with no speech in it is not
  sent.
- Each later clip needs at least 0.6 s of new audio.
- One request at a time: the next clip is not sent until the previous answer
  (or failure) has arrived, so the rate follows the server's speed.
- After 45 s of continuous recording no more live clips are sent.
- A failed live request is ignored. Only the final upload reports errors.
- What is shown is steadied on the phone: words that two answers in a row
  agree on stay, and only the words after them change. Sound tags such as
  `[BLANK_AUDIO]`, and answers that are only a stock phrase models give for
  silence ("Thank you."), are not shown. The final transcript replaces the
  live text when the user stops.
- Each live clip carries `X-VoxCtrl-Purpose: live`. A VoxCtrl server 0.9.20
  or newer runs it only when its model is free and no dictation is waiting,
  and otherwise answers `503` at once without running it. The keyboard
  ignores that like any failed live clip and sends the next one when it is
  due, so a live clip never delays anyone's dictation.
- The final upload is sent the moment the user stops, even while a live clip
  is still waiting for its answer (live clips have a connection of their own).
  A VoxCtrl server 0.9.20 or newer stops that clip to run the dictation, so
  the final answer does not wait for one more transcription of the recording
  so far. The late clip's answer is ignored.
- Servers before 0.9.20 ignore the header and treat live clips as ordinary
  transcriptions, so the final upload may queue on the server behind a clip
  still running.

## Pairing codes

Defined by the `voxctrl-pairing` crate. A code is the text `vxpair_` followed
by unpadded URL-safe base64 of a JSON object:

| Key | Type | Meaning |
|---|---|---|
| `h` | string, optional | The server's address, when it knows one clients can use |
| `p` | number | The port, 1 to 65535 |
| `k` | string, optional | The API key, when the server requires one |
| `f` | string, optional | SHA-256 of the server certificate's DER bytes, 64 hex digits. Present exactly when the server encrypts |

```
vxpair_eyJoIjoiaG9tZXNlcnZlciIsInAiOjg3ODcsImsiOiJ2eF9leGFtcGxlIn0
        └─ {"h":"homeserver","p":8787,"k":"vx_example"}
```

The keyboard refuses a code without the prefix, with a body that is not
base64 or not a JSON object, without a valid `p`, or with an `f` that is not
64 hex digits. Unknown keys are ignored, so the server can add to the code
without breaking older keyboards.

The resulting address is `https://` when `f` is present and `http://`
otherwise, with the port from `p`. An IPv6 host is put in brackets.

## Encryption and pinning

For a server paired with a fingerprint:

- The connection must be `https://`. With a fingerprint saved and an `http://`
  address, the keyboard sends nothing and reports `REFUSED_DOWNGRADE`.
- The server's leaf certificate is accepted if and only if the SHA-256 of its
  DER encoding equals the saved fingerprint (compared without regard to
  letter case). The chain, the validity dates and the name in the certificate
  are not checked, matching the desktop app's `PinnedCertificate` verifier.
- The TLS handshake itself is unchanged, so the server must hold the
  certificate's private key.

For an `https://` address without a fingerprint (a reverse proxy), the
platform's ordinary certificate checks apply.

## Voice isolation

From VoxCtrl 0.9.25 a server can keep only an enrolled user's voice in a
recording (VoxCtrl's
[docs/voice-isolation.md](https://github.com/JRufer/VoxCtrl/blob/master/docs/voice-isolation.md)).
The server does all the work; the keyboard records the voice sample and names
itself.

- **Client id.** 32 random hex digits, made the first time it is needed and
  kept in the app's preferences (`client_id`). It is random, not derived from
  the device, so it identifies nothing; it keeps this keyboard's sample apart
  from other clients' on the server. It is sent as `X-VoxCtrl-Client` only
  while voice isolation is on (and on the three `/v1/voice-sample` calls).
- **Enrolling.** The settings record 20 seconds, check the sample on the
  phone (`VoiceSample.assess`: at least 8 s of speech above −42 dBFS, at most
  0.2 % clipped samples; the same thresholds as the desktop app), and send it
  with `PUT /v1/voice-sample` when the switch is turned on.
- **Turning off** sends `DELETE /v1/voice-sample`; the sample is gone from
  the server and a new one has to be recorded to turn it on again.
- **Every transcription** from then on carries `X-VoxCtrl-Client`. The server
  answers as usual, with an `X-VoxCtrl-Isolation` header the keyboard does not
  read; a recording where only someone else spoke comes back with empty
  `text`, which the bar treats as "Didn't catch that".
- **The server is the record.** Each time the settings open, `GET
  /v1/voice-sample` decides the switch: no sample on the server (reinstalled,
  removed) turns it off here too.

These are additions: a server before 0.9.25 ignores the header and answers
404 to the new route, so the contract revision stays 1.

## Agent conversations

From 0.5.0, when the server has an agent ([Talking to the agent](./agent.md)).
The server's side is
[`docs/agents.md`, "Server API"](https://github.com/JRufer/VoxCtrl/blob/master/docs/agents.md#server-api).
These routes are additions: a server without them answers 404 to
`GET /v1/agent`, which the keyboard reads as "no agent", so the contract
revision stays 1.

Every agent request carries `X-VoxCtrl-Client` (the keyboard's random client
id), whether or not voice isolation is on: the server uses it to tell this
phone's turns from another device's.

**`GET /v1/agent`** is asked after each successful check of the server. The
keyboard keeps `name` and whether an agent is `available`, and from 0.7.0
`deliver` (`["speak", "type", "rewrite"]` from VoxCtrl 1.0.3; missing before).

**`POST /v1/agent/turns`** sends

```json
{"input": "check whether the backup ran", "new_conversation": false, "source": "keys"}
```

`source` is `keys` from the keyboard and `assistant` from the phone-assistant
sheet. The answer is `text/event-stream`. The keyboard reads the `data:` line
of each event as a JSON object and goes by its `type`; `event:` lines, `id:`
lines and `:` comments (the server's keep-alive every 10 seconds) are ignored.

| `type` | Fields the keyboard reads |
|---|---|
| `started` | `run_id` (string), `new_conversation` (boolean) |
| `tool` | `tool`, `preview` (strings) |
| `delta` | `text` (string): more of the reply |
| `approval` | `request_id` (string or null), `generation` (number or null), `command`, `description` (strings) |
| `done` | `status` (`completed`, `failed`, `cancelled`, `timeout`), `text` (the whole reply), `error` (string, optional) |

An unknown `type` is skipped. `done` is always last; a stream that ends
without it is shown as a dropped connection. The read timeout is 35 seconds,
so three missed keep-alives end the wait.

From 0.7.0, a turn for the text field adds `"deliver"` (VoxCtrl 1.0.3, and
only when `GET /v1/agent` listed it in `deliver`):

```json
{"input": "type a shorter version", "new_conversation": false, "source": "keys", "deliver": "type"}
{"input": "make it more formal", "new_conversation": false, "source": "keys",
 "deliver": "rewrite", "field": {"text": "<everything in the field>", "target": "<the part to rewrite>"}}
```

From 0.7.1 every spoken turn also sends `"field_access": ["type", "rewrite"]`
(`rewrite` only when the field can be read and the server lists `rewrite` in
`deliver`). A server from 1.0.4 tells the agent; a reply that starts with
`[[type]]` is text to type, and one that is `[[rewrite]]` or `[[rewrite last]]`
asks the keyboard to send the field's text as a `rewrite` turn. When the field
has text, a spoken or `type` turn also sends `"field": {"text", "cursor"}`
(the cursor in characters), so the agent can write what goes at the cursor.
From 0.52.0 it also has `"selection"` when text is selected, which a server from
1.0.73 shows the agent; `[[rewrite]]` then means only that text, sent as the
`target` of a `rewrite` turn. Speech waits
until the reply's start rules a marker out (`FieldMarker`). An older server
ignores the field.

The server adds an instruction for the agent: reply with only the text to
type, or only the replacement for `target`. The events are the same; `done`'s
`text` is what goes into the field (a rewrite only after a spoken yes, unless
it is of the selected text). The
field's text is sent only for a rewrite, never from a password field, and is
not kept by the keyboard. "Type that" sends nothing: it types the last reply.

From 0.20.0 every turn also sends the phone's time zone,
`"time_zone": "America/Chicago", "utc_offset_minutes": -360` (see [The current
time](#the-current-time)). A server from 1.0.25 tells the agent the time there,
not the server's own; an older one ignores both.

**`POST /v1/agent/turns/{run}/approval`** sends
`{"approve": true, "request_id": "…", "generation": 3}`, with `request_id` and
`generation` exactly as the `approval` event gave them and left out when they
were null. **`…/stop`** sends `{}`. `run` is the `run_id` from `started`; the
keyboard only puts it in a path when it is letters, digits, `-` and `_`.

**`POST /v1/audio/speech`** sends `{"input": "<one sentence>", "response_format": "wav", "agent_voice": true}`
and plays the WAV that comes back. `agent_voice` (VoxCtrl 1.0.2) asks for the
reply voice set with `PUT /v1/agent/voice` (by the VoxCtrl desktop app, or by
the keyboard's own [Reply voice](#reply-voice) picker); with none set, or on an
older server that ignores the field, they are the server's defaults. With a
per-user key the reply voice is that key's own (server 1.0.16); before 1.0.16 a
per-user key always got the defaults. The keyboard names no engine or voice in
the request itself. Only 16-bit PCM, mono or stereo, is
played; anything else is skipped and the reply stays on screen.

## Reminders

From 0.21.0 the keyboard fetches the agent's reminders and timers and shows a
notification when one is due (`ReminderAlarms`; `Reminder` in `core`):

- **Hosted agent**: `GET /v1/tasks?status=open`. Every open task with a
  `due_at` is a reminder; `created_from: "timer"` marks a countdown timer.
- **VoxCtrl server**: `GET /v1/agent/reminders` (VoxCtrl 1.0.26), answering
  `{"name", "reminders": [{"id", "title", "due_at", "timer"}]}`, the server's
  own key only (VoxCtrl `docs/clients.md`, row 23). A `404` is an older server.

Only reminders still to come or at most 15 minutes late are kept. Titles are
reduced to plain text before they are shown.

## The current time

From 0.20.0 every agent turn, to a VoxCtrl server or to a hosted agent, carries
the phone's time zone (`Clock` in `core`): `time_zone`, its IANA name, and
`utc_offset_minutes`, minutes east of UTC at that moment (so summer time is
already counted). The agent is told the date and time there, and can answer
"what time is it?" and set due times. A name that is not a plain IANA name
(letters, digits, `/`, `_`, `+`, `-`, at most 64 characters) or an offset
beyond ±14 hours is left out. These are the same two fields the VoxCtrl
desktop app sends (VoxCtrl `docs/clients.md`, row 22). Additive: the
protocol revision stays 1.

## Reply voice

Replies spoken on the phone (0.18.0, docs/on-device.md) make no speech
request to the server. What follows is for replies the server speaks.

From 0.11.0, Settings → **Vox AI Agent** → **Reply voice** (under Settings → Voice from 0.12.0 to 0.44.0) picks the voice agent
replies are spoken in, and adds new voices, without the VoxCtrl desktop app.
It is for hosted subscribers above all, who have a per-user key (`vxu_…`) and
no VoxCtrl server of their own to set a voice on. Everything is kept on the
VoxCtrl server; the keyboard keeps nothing but the client id.

- **The picker** is filled from `GET /v1/audio/speech` (engines and their
  ready voices), `GET /v1/voices` (this keyboard's uploads; asked only when the
  server says `custom_voices`) and `GET /v1/agent/voice` (what is set). Its
  entries are the server's default, then each uploaded voice with each engine
  whose `custom_voices` is true (as `custom:<name>`), then every engine's own
  voices (`ReplyVoice.choices`). Picking one sends `PUT /v1/agent/voice` with
  `{"engine", "voice"}`; picking the default sends `DELETE`. While the
  server is being asked, or when it offers no voices, the box says so
  ("Checking…", "No voices to pick from") instead of standing empty.
- **Play a sample** (0.14.2), under the picker, speaks one sentence with
  `POST /v1/audio/speech` and `"agent_voice": true`, the same request an agent
  reply makes, so it plays the voice just picked (each pick is saved on the
  server at once). It is held in memory only while it plays. Speech that
  comes back with nothing to hear (under 0.2 s, or no sample louder than
  about -40 dBFS, `Wav.isEmptySpeech`) is not played: the keyboard says the
  engine made no sound in that voice (0.14.3). This applies to agent replies
  too.
- **Adding a voice** records 20 seconds on the phone (checked with the same
  `VoiceSample.assess` as voice isolation) or reads a WAV file the user picks
  (at most 8 MB; the first bytes must be `RIFF…WAVE`, since the server takes
  nothing else). The clip is sent once to `POST /v1/audio/transcriptions` for
  its transcript (some engines need it; a failure sends none), never with
  `X-VoxCtrl-Client` (0.14.3): with voice isolation on, the server would keep
  only the voice this phone enrolled, so a clip of anyone else came back as
  fragments or nothing, and a transcript that does not match the clip spoils
  cloning for engines that read it. Then
  `PUT /v1/voices/{name}` with parts `audio`, `transcript` and `fingerprint`
  (16 hex digits of the clip's SHA-256), then `PUT /v1/agent/voice` with the
  engine set now if it can clone, else the first that can
  (`ReplyVoice.engineFor`). A name is cleaned to what the server accepts
  (letters, digits, spaces, `-`, `_`, at most 64) and spaces go in the path as
  `%20`.
- **Remove this voice** shows for an uploaded voice: it goes back to the
  default first if that voice is set, then `DELETE /v1/voices/{name}`.

With a per-user key, the server files uploads under the key and the client id
together, and the pick under the key alone. So the pick follows the account to
every device using that key, and survives a new secret for the key
(`POST /admin/v1/keys/{id}/rotate`, server 1.0.16, which voxops uses for
**New token**). A server before 1.0.16 refuses `PUT /v1/agent/voice` from a
per-user key with 403; the keyboard then says the server needs updating
(`ServerClient.REPLY_VOICE_UNSUPPORTED`). With the server's own key, the pick is
the server-wide one the desktop app also sets, and the last to set it wins.

## Hosted agents

From 0.8.0, Settings → **Vox AI Agent** → **Connection** can send agent turns straight to a hosted
agent service instead of the agent behind the VoxCtrl server: VoxCtrl's hosted
agent (voxagent, in the private `JRufer/voxctrl-cloud` repository, design doc
Sections 6.2, 8.7 and 10), or any service that speaks the same **Runs API**
that Hermes and the desktop app's direct agent connection use. This is a
second host, entered in the settings with its own key; nothing about it goes
through or to the VoxCtrl server. All multi-user logic (accounts, plans,
metering, isolation) is the service's; the keyboard is only a client.

`HostedAgent` (core) makes these calls through `ServerClient`, with
`Authorization: Bearer <key>` and no client id, or inside an end-to-end
encrypted session when the service offers one ("Sealed transport", below). The address is tidied by
`Endpoint.normalizeHosted`: `https://` unless a scheme is typed, and `/v1`
when there is no path.

| Request | Used for | Relies on |
|---|---|---|
| `GET /v1/capabilities` | Settings check, and each status check | `features.run_submission`, `run_events_sse`, `run_stop`, `run_approval` all true. `privacy_mode` (`dev` or `prod`), `features.sealed_transport`, `features.local_actions`. 401/403 means the key was refused (also when the plan cannot be read: `error.type` `entitlement`) |
| `POST /v1/runs` | Starting a turn | `202 {"run_id"}`; the id must be letters, digits, `-` and `_` |
| `GET /v1/runs/{run}/events` | Following it | Server-sent events, below |
| `GET /v1/runs/{run}` | When the stream closed without an end | `status`, `output`, `error` |
| `POST /v1/runs/{run}/stop` | Stopping it | 2xx |
| `POST /v1/runs/{run}/approval` | Answering an approval | 2xx |
| `POST /v1/runs/{run}/tool_result` | Reporting a local action | 2xx |
| `GET /v1/me/usage` | The usage meter in the settings | Any of `plan`, `period_start`, `period_end`, `turns`/`searches`/`fetches` as `{used, limit, remaining}`, `skills_max`; missing parts are left out |
| `GET /v1/me/soul` | Filling the soul.md editor (0.19.0) | `soul` (string, the service's default while `default` is true), `updated_at`, `max_chars` (4,000 if missing). 404 or 405: "too old to keep a soul.md" |
| `PUT /v1/me/soul` | Save on Personality | Body `{"soul": "…"}` (Windows line ends sent as `\n`; blank goes back to the default); answers the same shape. Longer than `max_chars` (trimmed, in code points) is refused on the phone, before sending |
| `GET /v1/me/memory` | Filling the Memory card (0.31.0) | `memory` (string, empty when nothing is saved), `updated_at` (null until saved), `max_chars` (6,000 if missing). 404 or 405: "too old to keep a memory file" |
| `PUT /v1/me/memory` | Save memory | Body `{"memory": "…"}` (Windows line ends sent as `\n`; blank empties it); answers the same shape. Longer than `max_chars` (trimmed, in code points) is refused on the phone, before sending |
| `GET /v1/skills` | The Skills list in Settings (0.23.0) | `skills` (array of `id`, `name`, `description`, `enabled`, `version`, `gallery_slug`), `limit` (the plan's `skills_max`, or null). 404 or 405: "too old to keep your skills" |
| `GET /v1/skills/{id}` | Edit | `{"skill": {…}, "skill_md"}`. 404: the skill was deleted elsewhere. The id must be a UUID; anything else is not sent |
| Skill schedules (0.47.0), when `features.skill_schedules` is true | Set a schedule, Run on this phone | Each skill's `schedule` in `GET /v1/skills` (a five-field cron line, or null) and the list's `scheduled_limit`. Set through the `schedule` line of `skill_md` with `PUT`. 429 (too many scheduled) shows `error.message`. The phone runs it as a turn: `input` `Scheduled: <skill name>`, a `session_id` of its own, `phone_context` at most `calendar` and `device`, no local targets or phone actions; approvals are answered `deny` |
| `POST /v1/skills` | Save skill, for a new one | Body `{"skill_md"}` (Windows line ends sent as `\n`); answers the saved skill. Refusals (400 invalid, 409 name taken, 429 plan limit) show `error.message`. Empty or over 16 KB (UTF-8) is refused on the phone, before sending |
| `DELETE /v1/skills/{id}` | Delete skill (0.26.0), after the user confirms | 204. 404 (already deleted elsewhere) counts as done; 405: "too old to delete skills" |
| `PUT /v1/skills/{id}` | Save skill, for an edited one | Body `{"skill_md", "expected_version"}`, the version it was opened at; answers the saved skill. 409 when it changed since |
| `GET /v1/gallery` | Browse skills (0.46.0) | `skills` (array of `slug`, `name`, `description`; `version`, `schedule` and `skill_md` are not read). The button shows when it is not empty. 404 or 405: none. A slug that is not lowercase letters, digits and dashes is left out |
| `POST /v1/gallery/{slug}/copy` | Add, on a ready-made skill (0.46.0) | Body `{}`; answers the new skill, with `gallery_slug`. 409 (name taken) and 429 (plan limit) show `error.message`; 404: "no longer offered" |
| `POST /v1/notes` | Recording notes (0.46.0), when `features.recording_notes` is true | Body `{"transcript"}` (at most 15,000 characters) or, to combine the pieces of a longer recording, `{"notes": [{"title", "summary", "decisions", "todos"}, …]}`. Answers `title`, `summary` (required), `decisions` and `todos` (arrays of strings). One turn each. Waited for up to 100 s |
| `POST /v1/tasks` | Add to my to-dos (0.46.0), when `features.task_create` is true | Body `{"title"}`; 2xx |
| `GET /v1/tasks?status=open` | Reminders; To-dos (0.47.0), when `features.task_create` is true | `tasks` (array of `id`, `title`, `notes`, `status`, `due_at`, `repeat`, `created_from`; `timer` ones are not listed as to-dos) |
| `POST /v1/tasks`, `PATCH /v1/tasks/{id}` | Save on To-dos (0.47.0) | Body `title` (at most 300 characters), `notes` (2,000), `due_at`; when `features.task_repeat` is true also `repeat` (`daily`, `weekdays`, `weekly`, `monthly`, or null in a `PATCH` to stop) and, with it, `time_zone`. `{"status": "done"}` ticks one; one that repeats moves to its next time |
| `DELETE /v1/tasks/{id}` | Delete on To-dos (0.47.0) | 2xx; 404 counts as done |
| `GET /v1/conversations` | Past conversations (0.47.0), when `features.conversation_messages` is true | `conversations` (array of `session_id`, `preview`, `last_used_at`), newest first |
| `GET /v1/conversations/{id}/messages` | Reading one | `messages` (array of `role`, `content`), oldest first, and `before`: pass it as `?before=` for the ones before them, null when there are none |
| `DELETE /v1/conversations/{id}` | Deleting one | 2xx; 404 counts as done |
| `GET /v1/me/settings`, `PUT /v1/me/settings` | Keep conversations for (0.47.0) | `message_retention_days`, `max_message_retention_days`; `PUT` sends the first |
| `GET /v1/me/words` | Sync with my account (0.48.0), when `features.words_api` is true | `words` (array of strings), `version` (0 when none was saved), `max_words` (500 if missing) |
| `PUT /v1/me/words` | The same, when this phone's list differs | Body `{"words", "expected_version"}`, the version it was read at; answers the same shape. 409 when another device saved since: read again, combined and retried, four times at most. Words over 60 characters are not sent, and nothing is when there are more than `max_words` |
| `POST /v1/me/export` | Export all (0.30.0) | The export JSON (`format` starting `voxagent-export-`, with `soul`, `memory`, `memories`, `tasks`, `skills` with `skill_md`, `settings`, `conversations`), saved to the file the user chose as it came. Anything else is "not an export". 404 or 405: "too old to export the agent" |
| `POST /v1/me/import` | Import (0.30.0) | Body: the chosen file's export without `conversations` (at most 1 MB, else refused on the phone; a file that is not an export is never sent). Answers `{"imported": {"soul", "settings", "memory", "memories", "tasks", "skills_added", "skills_updated"}, "skipped": ["…"]}`; each `skipped` reason is shown. 404 or 405: "too old to import" |

"Done with …" does not call the service: the next turn simply starts a new
`session_id`.

**soul.md.** The service keeps one soul.md per account (voxagent design doc
Section 7.3.1) and reads it on every turn, so a saved change shapes the very
next reply; the keyboard keeps no copy. It is shared with the VoxCtrl desktop
app, which edits the same one.

**Memory.** The service keeps one memory file per account (voxagent design
doc Section 8.3): the facts the user told the agent to keep, in Markdown. The
agent adds to it with its own tools and reads all of it on every turn; the
keyboard only shows and replaces it and keeps no copy. It is shared with the
VoxCtrl desktop app.

**Starting a turn.** `POST /v1/runs` with an `Idempotency-Key: voxctrl-<32 hex>`
header (a retry never runs a turn twice) and

```json
{"input": "…", "session_id": "voxctrl-<32 hex>", "instructions": "…",
 "local_targets": [{"name": "clipboard", "description": "Copy text to the clipboard on the user's phone"}]}
```

- `session_id` is the conversation (`HostedSessions`): made by the phone,
  shared by the keyboard and the assistant sheet, kept in memory only, and
  replaced on "new conversation", "done with …", or after 30 minutes without
  a turn, as the desktop app does.
- `input` and `instructions` are composed by `HostedPrompt` in the desktop
  app's words (`voxctrl-agent`'s `DEFAULT_INSTRUCTIONS`, `TYPE_INSTRUCTIONS`,
  `REWRITE_INSTRUCTIONS`, field-access instructions and field context), so
  typing into the field, `[[type]]`, `[[rewrite]]` and "finish this for me"
  work exactly as through a VoxCtrl server.
- `instructions` open with the sentence that tells the agent its name
  ("Your name is Carl. … When asked your name, say Carl."; `voxctrl-commands`
  `identity_instructions`), as the desktop app's `turn_instructions` does:
  **What you call it**, or Vox when that is empty (0.17.0).
- `local_targets` (names and descriptions, never commands) is sent only when
  the service lists `local_actions`.
- `time_zone` and `utc_offset_minutes`, the phone's time zone (0.20.0; see
  [The current time](#the-current-time)). The agent puts the current time
  with the input, so `instructions` stay the same from turn to turn.
- `locale`, the phone's language and region as a BCP 47 tag such as `en-US`
  (0.40.0). voxagent shows it to the model with the current time and gives
  web search its country.
- With **What it can use → App and field type** on (0.41.0), keyboard turns end
  `instructions` with one sentence naming the app and the kind of field
  (`FieldInfo` in `core`): "The user is typing in Gmail
  (com.google.android.gm), in a long message, such as an email body; its
  action key is Send. …". It comes from the field's `EditorInfo` (package,
  input type, action), never its text, and is left out for password fields
  and for the assistant sheet, which has no field.
- `phone_context`, the phone signals the agent may ask for on this turn
  (0.40.0; see [Phone signals](#phone-signals)): only those switched on in
  Settings → Vox AI Agent → **What it can use**, allowed by Android, and listed by
  the service in `features.phone_context`. Left out when there are none.
- `phone_actions`, the phone actions the agent may ask for on this turn
  (0.43.0; see [Phone actions](#phone-actions)): only those switched on in
  Settings → Vox AI Agent → **What it can use** and listed by the service in
  `features.phone_actions`. Left out when there are none.

**Events.** Each `data:` line is a JSON object with `event` and `seq`. The
keyboard keeps the last `seq` and, if the stream drops, reconnects up to twice
with `Last-Event-ID`; after that it asks `GET /v1/runs/{run}` once a second
(for up to two minutes) until the run has ended. The read timeout is 35
seconds (voxagent sends a keep-alive every 15).

| `event` | Becomes |
|---|---|
| `run.started` | `Started`; `dev_mode: true` shows "Test service: not end-to-end encrypted" on the panel, or "Test service: encrypted, not attested" through a sealed session |
| `message.delta` | `Delta` (`delta`; empty ones are skipped) |
| `tool.started` | `Tool` (`tool`, `preview` cut to 160 characters) |
| `approval.request` | `Approval` (`request_id`, `execution_generation`, `command`, `description`) |
| `local_action.request` | `LocalAction` (`request_id`, `target`, `text`); see below |
| `phone_context.request` | Answered by `HostedAgent` itself, then `PhoneUsed` for the reply's "Used your location"; see [Phone signals](#phone-signals) |
| `phone_action.request` | `PhoneActionRequest` for calls, texts and events (paired with the approval that follows); directions are opened by `HostedAgent` itself; see [Phone actions](#phone-actions) |
| `usage.updated` | `Usage`: `turns_used`, `turns_limit`, `grace_turns_left`, `remaining.{turns,searches,fetches}` |
| `run.completed` | `Done` completed, with `output` (or the deltas) |
| `run.failed` | `Done` failed, with `error` (string or `{message}`) |
| `run.cancelled`, `run.interrupted` | `Done` cancelled |

Anything else (`tool.completed`, `memory.updated`, `task.updated`) is skipped.

**Approvals and local actions.** Approvals send
`{"request_id", "execution_generation", "choice": "once" | "deny"}`, never
anything broader. A local action shares its `request_id` with the approval
asked for it. The keyboard answers the approval first; only after a yes has
been accepted does it run the action, once, then sends
`{"request_id", "ok", "output"}` to `…/tool_result` (`output` at most 4,096
UTF-8 bytes). A no sends no tool result. The phone's one target is
`clipboard`: the text is copied to the clipboard.

**Limits and errors.** `429` with `error.message` (a used-up plan, or too many
runs) shows that message; without one, "The agent is busy". `503` is the
service being busy. `usage.updated` puts "N turns left this month", or the
grace turns left, under the reply.

**Encryption.** From 0.9.0, a service that offers end-to-end encrypted
sessions (voxagent milestone M6, design doc Sections 6.4 and 11.5) gets every
call above through one; see "Sealed transport" below. A service without them
gets the plain `/v1` routes. A `dev` service is accepted either way, and the
settings and panel say it is a test service.

### Phone signals

From 0.40.0 a hosted agent can ask the phone for one piece of context when a
question needs it, such as its approximate location for "coffee near me"
(voxagent `phone_context`, design doc Section 8.8). The phone decides what it
gives:

1. The run lists the signals it offers in `phone_context` (above):
   `location`, offered when **What it can use → Location** is on and the
   approximate location permission is granted, `device` (0.41.0), offered
   when **Phone's status** is on, and `calendar` and `contacts` (0.42.0),
   offered when their switches are on and Android's calendar or contacts
   permission is granted. Each only when the service's capabilities list it
   (`"phone_context": ["location", "device", "calendar", "contacts"]`, saved
   after each check).
2. The service sends `phone_context.request {request_id, kind, query?}`.
   `query` is `{"date"?: "2026-12-22", "days": 1-7}` for `calendar` (no date
   means today on the phone) and `{"name": "Sarah"}` for `contacts`. There is
   no approval: the switch is the consent.
3. `HostedAgent` reads the signal on the turn's thread and sends
   `{"request_id", "ok", "output"}` to `…/tool_result`. A kind that was not
   offered is answered `ok: false` with "Calendar is off on this phone",
   whatever the service asks.
4. For `location`, `output` is
   `{"lat":34.73,"lon":-86.59,"city":"Huntsville","region":"Alabama","country":"US"}`:
   coordinates rounded to two decimals (about 1 km) on the phone, and the
   place's name from Android's geocoder, asked with those rounded
   coordinates, when it gives one. A fix up to 10 minutes old is used as it
   is; otherwise the phone waits up to 8 seconds for a new one. A failure
   (`ok: false`) says why in a few words ("Location is turned off on this
   phone"), and the agent asks you instead.

5. For `device`, `output` is
   `{"battery":42,"charging":true,"network":"wifi","dnd":false}`: the
   battery level, whether it is charging, `wifi`, `mobile`, `ethernet` or
   `offline`, and whether Do Not Disturb is on. A part the phone cannot tell
   is left out.

6. For `calendar`, `output` is
   `{"events":[{"title":"Dentist","start":"2026-12-22T09:30","end":"2026-12-22T10:15","location":"Main St"},{"title":"Holiday","start":"2026-12-25","end":"2026-12-25","all_day":true}],"more"?:true}`:
   the events of every calendar synced to the phone
   (`CalendarContract.Instances`, visible calendars only) from local midnight
   of `date` for `days` days, in local time, all-day events as dates. Titles
   and places are cut to 120 characters; attendees, notes and the calendar's
   account are never read. At most 30 events, and fewer when needed to stay
   under 4,000 bytes; `more` says some were left out.

7. For `contacts`, `output` is
   `{"contacts":[{"name":"Sarah Lee","phones":[{"label":"Mobile","value":"+1 256 555 0100"}],"emails":[{"value":"sarah@example.com"}]}]}`:
   up to 5 contacts whose name Android's own contacts filter matches, with up
   to 4 numbers and 4 addresses each and their labels. Nothing else from the
   address book is read or sent.

The reply then shows **Used your location** (or **Used your phone's
status**, **Used your calendar**, **Used your contacts**) under it. The service keeps the
answer for that run only (it biases search and `weather` for "here") and does
not store it.

### Phone actions

From 0.43.0 a hosted agent can ask the phone to start a call, start a text,
add a calendar event, or open directions in the phone's maps app (voxagent
`phone_action`, design doc Section 8.9). Each has its own switch under
Settings → Vox AI Agent → **What it can use**, off by default, and the phone
refuses an action whose switch is off whatever the service asks.

1. The run lists the actions it offers in `phone_actions` (above): `call`,
   `text`, `event`, `directions`, each when its switch is on and the
   service's capabilities list it (`"phone_actions": ["call", "text",
   "event", "directions"]`, saved after each check).
2. The service sends `phone_action.request {request_id, kind, action}`:
   - `call`: `{"number": "+1 256 555 0100", "name"?: "Sarah Chen"}`
   - `text`: `{"number", "name"?, "message"}` (at most 1,000 characters)
   - `event`: `{"title", "start", "end"?, "all_day", "location"?}`, with
     `start`/`end` as local `YYYY-MM-DDTHH:MM`, or `YYYY-MM-DD` for all day
   - `directions`: `{"destination", "mode"}` (`driving`, `walking`,
     `transit` or `bicycling`)

   The phone checks the fields again (`PhoneAction.of` in `core`: 3 to 20
   digits in a number, real times, an end not before the start, one-line
   titles and places); an unusable request is not done.
3. **Calls, texts and events are confirmed.** The `phone_action.request`
   comes just before an `approval.request` with the same `request_id`. The
   keyboard asks in its own words, built from `action` and not from the
   approval's `command` ("Call Sarah Chen (+1 256 555 0100)?", "Text 555
   0100: “On my way”?", "Add “Lunch” to your calendar, Saturday 26 December,
   12:00?"), shown and spoken. A yes is sent first; only once it is accepted
   is the action done, once, and its note sent to `…/tool_result`. A no, or
   silence, sends `deny` and nothing happens. An action whose switch is off
   is denied without asking.
4. **Directions are not asked about**: `HostedAgent` opens them on the turn's
   thread and answers at once. The phone finds the app that opens `geo:`
   places: Google Maps gets `google.navigation:` (or a transit directions
   link), Waze its `navigate=yes` link for driving, any other maps app a
   `geo:0,0?q=` search for the place.
5. What happens (`PhoneActionRunner` in `app`):
   - `call`: with the phone permission, the call starts (`TelecomManager.placeCall`);
     without it, the dialer opens with the number.
   - `text`: the messaging app opens (`smsto:`) with the message filled in;
     the user sends it there. The keyboard never sends a text itself.
   - `event`: with calendar permission, the event is added to the primary
     visible calendar the phone may write to (default length one hour, or
     one day); without it, the calendar app opens with the event filled in.
   - The note sent back says which ("Calling now.", "The messaging app is
     open with the text ready; the user sends it.", "Added to the calendar
     “Personal”.").

None of this opens a network connection from the phone: the intents go to
the phone's own apps.

### Sealed transport

`SealedSession` (core) speaks voxagent's `/v2` routes. The formats are
voxagent-crypto's (the public `JRufer/voxagent-client` repository, pinned at
commit `61f3686`), checked byte for byte against its
`crates/voxagent-crypto/vectors/v1.json` by `VoxagentCryptoTest`; a copy of
the vectors is in `core/src/test/resources/voxagent/`. Public-key encryption
is HPKE (RFC 9180, base mode) with the X-Wing KEM (ML-KEM-768 + X25519),
HKDF-SHA256 and ChaCha20-Poly1305, from Bouncy Castle (`bcprov-jdk18on`,
lightweight API, no JCA provider). Frames are XChaCha20-Poly1305.

**Device codes.** `DeviceCodes` (core) makes and reads the codes that get a
data key to a new device without the service holding it, as
`voxagent_crypto::devices` does (checked against the `devices` vectors by
`DeviceCodesTest`): a recovery code (128 random bits, 26 Crockford base32
characters; HKDF-SHA256 with salt `voxagent/v1/recovery` and info `recovery
key pair` gives the seed of the `recovery` X-Wing key pair) and a pairing code
(the first 60 bits of SHA-256(`voxagent/v1/pairing` ‖ public key), 12
characters). The service side is `GET`/`PUT`/`DELETE /v1/devices/pending`.
`AccountKeys` (core) uses them (0.38.0): with the phone's device key (an
X-Wing key pair from a 32-byte seed the app keeps encrypted with the Android
Keystore, holder `device:<16 hex>`), the first sealed call lists `/v1/keys`
and unwraps this phone's copy; with no keys at all it makes the data key and
stores it wrapped to itself; when another device holds it, it posts
`PUT /v1/devices/pending/{holder}` `{"public_key"}` and the call fails with
the pairing code to enter elsewhere (`NeedsApproval`). Approving wraps every
key version to the waiting key whose code matches; a recovery code wraps them
to holder `recovery`.

**Which transport.** The first call to a service (per app process) tries a
session first, so a service that offers one never sees the key outside it:

1. `POST /v2/session`. A 404 means the service has none: the plain routes are
   used from then on, as before 0.9.0.
2. Otherwise the session is opened (below) and `GET /v1/capabilities` is asked
   inside it. Every later call goes sealed.

**Handshake.**

1. `POST /v2/session` `{"nonce": base64(32 random bytes)}` →
   `{"sid", "enclave_public_key", "build_id", "measurement", "quote": {"type", "quote"}, "expires_in"}`.
2. The quote must bind the session: report data =
   SHA-256(nonce ‖ enclave public key ‖ build id), followed by 32 zero bytes.
   - `type: "tdx"` (a production service, 0.39.0): an Intel TDX quote,
     checked in full before the key is sent; see "Hardware attestation"
     below. `quote.event_log`, when present, is dstack's RTMR3 event log
     (JSON text).
   - `type: "test"`: the development quote, the bytes
     `VOXAGENT-TEST-QUOTE-V1` followed by the report data and 32 zero bytes.
     Anyone in the middle could make one, so it is refused, before the key is
     sent, unless Settings → Vox AI Agent → Connection → **Trust a test server** is on
     (off by default, as in the desktop app). The service's own `dev`/`prod`
     claim is not used to decide this: whoever faked the quote could fake
     that too.
   - Any other type is reported as needing a newer VoxCtrl Keys, and nothing
     more is sent. A quote that does not check out is refused before the key
     is sent.
3. `POST /v2/session/{sid}/open` `{"msg": base64(enc ‖ ct)}`: HPKE-sealed to
   the enclave key with info =
   `"voxagent/v1/session" ‖ u16 len(sid) ‖ sid ‖ nonce ‖ report data`, the
   plaintext `{"access_token": "<the key>", "keys": [{"key_version", "dek"}]}`.
   The keys are the data keys this phone holds (see "Device codes"); a first
   session without them reads `/v1/keys`, then a new one is opened with them
   (0.38.0; before, `keys` was always empty).
4. The session keys are HPKE exports `voxagent/v1/c2s` and `voxagent/v1/s2c`
   (32 bytes each). The answer is a sealed frame (below) that must open to
   `{"status": "open", "user_id", "idle_timeout_s", "max_age_s"}`.

**Requests.** Each call is `POST /v2/sealed` with
`{"sid", "n", "ct": base64}`, `ct` sealing
`{"method", "path": "/v1/…", "headers": [[name, value]], "body"}` (headers:
`content-type`, `idempotency-key`, `last-event-id`). The answer is a sealed
frame of `{"status", "headers", "body"}`, read exactly as the plain answer
would be: a 429 inside is the same used-up plan message. An event stream
answers `text/event-stream` whose `data:` lines are `{"n", "ct"}`, each
opening to `{"id", "event", "data"}`; `data` is the plain event above.

- Nonce (24 bytes): direction (1 = to the service, 2 = to the phone),
  15 zero bytes, `n` as u64 big-endian. Associated data:
  `"voxagent/v1/sealed" ‖ direction ‖ u16 len(sid) ‖ sid ‖ n`.
- Counters start at 0 in each direction. The service's answers and stream
  events share one counter; the phone opens each `n` at most once, within a
  window of 1,024 below the highest seen.
- No `Authorization` header goes on the outside: the key travels only inside
  the session.
- `401` with `error.type: "session_unknown"` (the service restarted, or
  forgot an idle session): a new handshake and one retry. A second one is an
  error. The phone also starts a new session itself just before
  `idle_timeout_s` or `max_age_s` runs out.
- The session is kept in memory for the app's process (`SealedSessions`),
  shared by the keyboard and the assistant sheet, and replaced when the
  address or key changes.

**Refused.** A service that says `privacy_mode: "prod"` but proved itself only
with a test quote is refused (a production voxagent never runs the test
attester). A service that says `prod` and offers no session is refused too:
nothing is sent to either.

**Hardware attestation** (0.39.0, `core/Tdx.kt`, the same rules as the
desktop app's `voxagent_client::tdx`). A TDX quote is trusted when:

1. Intel's signature chain verifies to Intel's SGX root CA (pinned in the
   app), with revocation checked at every step, using collateral fetched
   from Intel's PCS (`https://api.trustedservices.intel.com`:
   `/sgx/certification/v4/pckcrl?ca=<platform|processor>&encoding=der`,
   `/tdx/certification/v4/tcb?fmspc=<FMSPC>&update=standard`,
   `/tdx/certification/v4/qe/identity?update=standard`) and the root CA's
   CRL (`https://certificates.trustedservices.intel.com/IntelSGXRootCA.der`).
   These are public documents; nothing about the phone, the user or the
   service is sent. They are kept in memory until the earliest of them runs
   out, at most 6 hours.
2. The platform's TCB status is `UpToDate` (TDX module and quoting enclave
   levels converged as Intel's verification library does).
3. The TD is not a debug TD, cannot be migrated and sets SEPT_VE_DISABLE.
4. MRTD and RTMR0-2 (and RTMR3 when given) match an entry of
   `core/src/main/resources/voxagent/measurements.json`, the list published
   with the app (a copy of the `voxagent-client` crate's), or of the signed
   list below. The server never supplies either.
5. When that entry has a `compose_hash` (dstack, Phala Cloud): the event log
   replays to the quote's RTMR3, each digest recomputed from the event's name
   and payload, and the `compose-hash` event logged before `system-ready` is
   the entry's.
6. The report data is this session's.

The session is then marked attested. Only version 4 quotes (TDX 1.0 report
bodies) are read.

**Signed approvals** (0.49.0, `core/Approvals.kt`, the same rules as the
desktop app's `voxagent_client::approvals`). Builds newer than the app are
approved in one public file,
`https://raw.githubusercontent.com/JRufer/voxagent-client/main/approvals/current.txt`,
so a server update needs no new VoxCtrl Keys:

- The file is JSON followed by an SSH signature (`ssh-keygen -Y sign`,
  namespace `voxagent-approvals`, SHA-512) over its exact text. The JSON:
  `{"version": 1, "serial", "issued", "expires", "builds": [...],
  "withdrawn": [...]}`. `builds` are entries as in `measurements.json`, each
  with a `compose_hash`; `withdrawn` are compose hashes.
- It counts only when signed by a key in
  `core/src/main/resources/voxagent/approval_keys.txt` (a copy of the crate's):
  `ssh-ed25519`, or `sk-ssh-ed25519@openssh.com` (a security key) with its
  touch flag set. With no key in that file nothing is fetched or approved.
- It approves its builds until `expires`, at most 120 days after `issued`.
- A withdrawn build is refused, also when it is in the app, and also after the
  list has expired.
- The newest list is kept in the app's private files (`voxagent-approvals.txt`)
  and only replaced by one with a higher `serial`. One issued more than a day
  in the future is ignored.
- It is fetched during a hardware check: when the last one is over 12 hours
  old (after a failure, an hour later), and at once when a quote fails, at most
  every 30 seconds; the quote is then checked again. Without an answer within a
  few seconds, the builds in the app and the kept list decide.

The file must stay at that address: apps already installed look only there.
How a list is made and signed:
[voxagent-client, approvals](https://github.com/JRufer/voxagent-client/tree/main/approvals).

Device keys and wrapped
content keys (`wrapped_keys_api`): the formats are implemented and pass the
vectors (`VoxagentCrypto.wrap`/`unwrap`, `contentSeal`/`contentOpen`), but the
phone does not register a device key or release content keys yet.

## Setup links

From 0.10.0, one link can set up the keyboard: the hosted agent's address and
key, and optionally a VoxCtrl server. The VoxCtrl dashboard (voxops, in the
private `JRufer/voxctrl-cloud` repository) makes one for each tester or
subscriber, as a link and a QR code, so nobody has to type addresses or keys.
`SetupLink` (core) reads it. It is not part of the server contract and does
not change `Compatibility.PROTOCOL_REVISION`.

```
voxkeys://setup#vxsetup_<unpadded URL-safe base64 of a JSON object>
```

The app also takes any link whose fragment is `vxsetup_…`, and the bare
`vxsetup_…` code pasted into the pairing box or the hosted agent's address
box. The code is always in the fragment (after `#`), so a browser or link
preview that fetches the page never sends it to a web server.

| Key | Type | Meaning |
|---|---|---|
| `v` | number | Format version, `1`. A higher version asks the user to update the app |
| `agent` | object, optional | `{"url", "token", "name"?}`: the hosted agent's address, its key, and the name to call it |
| `server` | object or string, optional | The VoxCtrl server for dictation and speech (the object form from 0.10.1; 0.10.0 reads only a pairing code): `{"url", "key"?, "fingerprint"?}`, or its [pairing code](#pairing-codes) with an address (`h`). `url` is read like the Endpoint URL setting (`https://` when a fingerprint is given); without a fingerprint an `https://` address is checked against the phone's trusted certificates, as behind Tailscale or Caddy |
| `trust_test_attestation` | boolean, optional | Turns on "Trust a test server" ([Sealed transport](#sealed-transport)), for a test service. Default false |
| `label` | string, optional | What the link is for, shown when asking (at most 80 characters are shown) |

At least one of `agent` and `server` is present. Unknown keys are ignored. The
keyboard refuses a link whose agent address or key Save and test would refuse,
an agent reached over plain `http://` to a public address, a key over 4 KB, a
name over 40 characters, a server without an address, a fingerprint that is
not 64 hex digits or comes with an `http://` address, and a server key that
would cross the internet over plain `http://`.

Opening a link never changes anything by itself. Settings shows what it would
set up (the label, the agent's name and host, the server's host, whether it
trusts test attestation, a note when dictation still needs a VoxCtrl server)
and applies it only after **Set up**: a link from someone else could otherwise
point the keyboard at their agent. Then it fills in the fields, switches the
agent on and to the hosted agent, and runs Save and test, so the green or red
result shows at once. The link is cleared from the activity's intent after
reading, and neither the link nor the key is logged.

## Accounts

From 0.16.0, **Settings → Account** signs in to a VoxCtrl account on the
hosted service. It is the same API the VoxCtrl desktop app uses (VoxCtrl's
[docs/account.md](https://github.com/JRufer/VoxCtrl/blob/master/docs/account.md)),
served by the service's `voxops` under `/account` on the agent's public
address. It is not part of the speech server's contract and does not change
`Compatibility.PROTOCOL_REVISION`. `ServerClient.forAccount` makes these calls
and `Account.kt` (core) reads them; `Accounts` (app) keeps the settings in step.

| Request | Answer |
|---|---|
| `POST /account/v1/login` `{username, password, device}` | `{session_token, account, hosted}` |
| `GET /account/v1/me` with `Authorization: Bearer vxs_…` | `{account, hosted}`, with a fresh agent token |
| `PUT /account/v1/me/agent-name` `{name}` | `{agent_name}` |
| `POST /account/v1/me/password` `{current, new}` | `{changed: true}`; the account's other sessions end |
| `GET /account/v1/me/voices` | `{reply_voice, cloning, max, voices: [{id, name, setting, created_at, sha256, bytes}]}` |
| `POST /account/v1/me/voices?name=…&consent=true`, body: the recording (`audio/wav`) | `201 {id, name, setting, …}`; Gradium makes the voice, which can take a minute |
| `GET /account/v1/me/voices/{id}/file` | The Phonon voice file (`.safetensors`, about 256 KB) |
| `DELETE /account/v1/me/voices/{id}` | The `GET …/voices` answer; a reply voice set to it goes back to the default |
| `PUT /account/v1/me/reply-voice` `{voice}` | `{reply_voice}`: `""` (the model's own), a Phonon voice name, or `custom:<id>` |
| `POST /account/v1/logout` | `{}` |
| `GET /account/v1/me/remote/pc` | `{pc: {name, targets: [{name, description}]} \| null}`: the account's PC taking remote agent commands, if one is connected |
| `POST /account/v1/me/remote/commands` `{target, text}` | `{ok, output, pc}` once the PC has run it (the server waits up to 40 s); `409` no PC connected, `404` a target the PC doesn't offer, `504` no answer in time |

- `account` is `{username, name, email, plan, status, subscriber,
  agent_name, reply_voice, voice_cloning}`; `status` is `active` or `paused`.
  `reply_voice` is the voice replies are spoken in on the phone (0.18.0,
  docs/on-device.md "Reply voice on this phone"); `voice_cloning` says
  whether the account can make a voice from a recording.
- `hosted` is `null` unless the account is a subscriber. Otherwise it is
  `{agent: {url, token, expires_at, trust_test_attestation}, speech: {url,
  key, fingerprint}}`; either part may be `null`, and `speech_error` says why
  speech is missing for now.
- Errors are `{"error": {"message"}}`, shown as they are. `401` to a call made
  with a session token means the session is over: the keyboard signs out and
  says why. A server that answers `404` without that envelope "doesn't offer
  VoxCtrl accounts".
- `device` is `VoxCtrl Keys on <phone model>`.

**The address.** What is typed is reduced to `scheme://host[:port]`; no scheme
means `https://`. The password is only sent over `https://`, or plain `http://`
to `127.0.0.1`, `localhost`, `[::1]` or `10.0.2.2` (the emulator's host), for
development. Before one is typed, the box shows the origin of the hosted
agent's address, if one is set up.

**What signing in changes.** For a subscriber, `HostedMode.reconcile` (core):

| Setting | Becomes |
|---|---|
| Speech server address, key, certificate pin | `speech.url` (completed like the Address setting, `/v1` added), `speech.key`, `speech.fingerprint` |
| Agent | The hosted agent: `agent.url` as its address, `agent.token` as its key, `trust_test_attestation` |
| Agent's name | `account.agent_name`, when set; otherwise the phone's stays |
| Agent commands | Turned on, once, when signing in brings an agent |

A copy of the replaced settings is kept first (encrypted, `account_backup_sealed`).
Signing out, a `401`, or the account no longer offering hosted settings (access
paused, no longer a subscriber) puts the copy back. A part the account stops
offering for now (`speech: null` with `speech_error`) gets the user's own
setting back until it returns. The agent's name is not put back: it is the
user's on every device. **Where dictation runs** is left as it is: with This phone,
dictation stays on the phone and the service runs the agent and reply voices.

**Renewal.** Agent tokens last a day (7 days before the service's change of
December 2026), and changing the account's password cuts every older one off.
When the keyboard opens and the last renewal is 6 hours old, or the token runs
out within 18 hours, `GET /me` fetches fresh credentials in the background;
after a failure it tries again 15 minutes later. Settings → Account → **Check
now** asks at once. When the account's agent refuses the token (401 or 403)
before it has taken a turn, the keyboard renews at once, waiting up to 15
seconds, and sends the turn once more with the fresh token; a session that has
ended signs out as a renewal does.

**The reply voice.** Signed in, replies are spoken on the phone (Phonon), in
the account's `reply_voice`; Settings → Vox AI Agent → Reply voice picks it with `PUT
/me/reply-voice`, so the desktop app speaks in it too, and the server's reply
voice cards are hidden. Making a voice sends the recording with
`consent=true` only after the user ticks that it is their voice or the
speaker agreed; the call waits up to 3 minutes.

**Commands on your PC (0.27.0).** With **Run commands on my PC** on (and
signed in to an account that provides the agent), each hosted turn asks `GET
/me/remote/pc` (at most every 30 s, `RemotePcCache`) and declares the PC's
targets in `local_targets` after the phone's own, as `PC: <label>` (the
target's `description` from the PC, which is its label there; from 0.27.1)
with the description "On the user's PC, not this phone: …". A label that is
empty, repeated or too long for the agent's 64 characters gives `PC: <name>`
(the PC's id) instead, and a name still over 64 characters is left out. At
most as many as the agent takes on a turn go: `features.local_targets_max` in its
capabilities (512 at most, from 0.52.3), or 32 when it doesn't say, since such an
agent refuses the turn for more. Refused all the same (400 or 413), the turn is sent
once more with the first 32. A `local_action.request` for a `PC: …` target is approved
like any other; on a yes, `POST /me/remote/commands` sends the PC's id for it
(`RemotePc.idFor`, from the targets last fetched) and the text, and its `{ok, output}` (or the refusal
message) becomes the `tool_result`. The call has its own 50 s timeout and
thread. The PC side is VoxCtrl's docs/agents.md, "Remote agent commands".

**The agent's name, both ways.** The account's `agent_name` is taken at each
renewal. A name changed under Settings → **Vox AI Agent** while signed in is sent with
`PUT /me/agent-name` when the field is left, so the desktop app answers to it too.

While signed in, the server (when the account runs speech) and the agent's address, key and test
switch are the account's and hidden, and setup links are refused (signing out
first is asked for).

## What the keyboard does not use

`/v1/cleanup`, `/v1/chat/completions` and `/v1/agent/history`.
The keyboard reads the `cleanup` and `tts` flags from `/health` but does
nothing with them in this version.

## Differences from the desktop client

Deliberate, and the reason for each:

| | Desktop app | Keyboard | Why |
|---|---|---|---|
| Upload | Streams a recording with chunked transfer while the user speaks | The same for a dictation to the server (0.33.0); a complete file with `Content-Length` for a hands-free part, a live clip, Retry and the fallback | Hands-free parts are cut after they are said; live clips repeat the recording so far |
| Address when pairing | The code's `h` wins over a typed address | When the saved address and the code's `h` differ, the user picks | The code's `h` is usually the server's LAN address; a phone reaches it over a tailnet |
| Fallback engine | A local model can take over when the server is down | None; the recording is held for Retry | No model on the phone |
| Vocabulary | Sent as `prompt` after the wake phrases, always; corrections applied to the result | Sent as `prompt` only, with the wake phrases in front only while the agent is in use. Corrections are applied only to what the phone itself transcribes ([On-device](./on-device.md#the-models)) | The server's models may use the prompt, the phone's can't; without an agent the keyboard has no voice commands for the wake phrases to start |
| Cleanup, AI processing | Used when enabled | Not used | Out of scope for a dictation bar |
| Speech | Its own TTS engine, or the server's with a chosen engine and voice | The server's, in the reply voice set on the server, for agent replies only | No speech model on the phone |
| Uploaded voices | Kept on the computer and uploaded to the server | Recorded or picked, sent to the server, not kept on the phone | The keyboard never writes audio to storage |
| Agent | Through the server, or straight to the agent | Through the server, or straight to a hosted agent | A self-hosted agent's key stays on the server; a hosted agent's key is the user's own, kept encrypted on the phone |
| Client id | A hash of the machine id and user name, sent on every request | Random, sent while voice isolation is on, and on agent requests | A phone has no stable machine id to hash, and the keyboard sends as little as it can |
| Voice sample | Kept on the computer as well as on the server | Kept on the server only; recorded again to turn isolation back on | The keyboard never writes audio to storage |
| Account | Signing in, then a **Use the VoxCtrl service** switch; an optional offline fallback (Parakeet); signing out restores the agent's name too | Signing in as a subscriber switches to the service at once; **This phone** is the offline choice; the agent's name stays after signing out | Fewer steps on a phone (Josh, 2026-12-11); the phone already has its own on-device switch; the name is the user's on every device |

## Not the server: GitHub

The updater ([Updates](./updates.md)) contacts GitHub only when asked to. The
hardware check of a hosted agent also fetches one public file from it
("Signed approvals" above):

| Request | When | Sends |
|---|---|---|
| `GET https://api.github.com/repos/JRufer/voxctrl-keys/releases/latest` | "Check for updates", or once a day with automatic checks on | `User-Agent: VoxCtrlKeys/<version>` |
| The release's `.apk` and `.apk.sha256` from `https://github.com/JRufer/voxctrl-keys/…`, following GitHub's redirect to its file store | "Install" | The same |
| `GET https://raw.githubusercontent.com/JRufer/voxagent-client/main/approvals/current.txt` | Checking a hosted agent's hardware proof, at most twice a day unless it runs an unknown build | `User-Agent: voxctrl-keys` |

The updater relies on `tag_name`, `draft`, `prerelease`, `body`, `html_url` and each
asset's `name`, `size` and `browser_download_url`.
