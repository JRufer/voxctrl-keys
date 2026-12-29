# Keeping in Sync with VoxCtrl

VoxCtrl Keys and VoxCtrl live in separate repositories and are released on
separate schedules. What joins them is small and specific. This page lists
every point of contact, who owns it, and what to do when one side changes.

The matching page in the VoxCtrl repository is
[`docs/clients.md`](https://github.com/JRufer/VoxCtrl/blob/master/docs/clients.md).
The two pages are meant to be read together, and a change to one usually means
a change to the other.

## Points of contact

| # | What | Owned by (VoxCtrl) | Mirrored here | Pinned by |
|---|---|---|---|---|
| 1 | The three endpoints the keyboard calls, and the shape of their answers | `crates/voxctrl-server/src/http.rs`; `docs/server.md` "API reference" | `core/.../ServerClient.kt`; [protocol.md](./protocol.md) | `ServerClientTest` |
| 2 | The error envelope and status codes | `http.rs` (`ApiError`) | `ServerClient.errorFor` | `ServerClientTest` |
| 3 | Accepted audio: WAV, 16 kHz mono 16-bit PCM | `crates/voxctrl-server/src/audio.rs` | `core/.../Wav.kt`, `app/.../Recorder.kt` | `WavTest` |
| 4 | The pairing-code format | `crates/voxctrl-pairing/src/lib.rs` | `core/.../PairingCode.kt` | `PairingCodeTest` |
| 5 | Certificate pinning: SHA-256 of the leaf certificate's DER, no name check, no downgrade | `voxctrl-pairing` (`PinnedCertificate`, `pin_for`) | `ServerClient.pinnedContext`, `requireUsable` | `ServerClientTest` (encrypted cases) |
| 6 | How a typed address is completed; the default port 8787 | `src/lib/Settings/server-setup.ts` (`normalizeServerAddress`); `voxctrl-inference` `remote_openai.rs` (`normalize_*_url`) | `core/.../Endpoint.kt` | `EndpointTest` |
| 7 | Connect timeout (4 s) | `remote_openai.rs` (`CONNECT_TIMEOUT`) | `ServerClient.CONNECT_TIMEOUT_MS` | — |
| 8 | Live text by re-sending the recording so far, each clip marked `X-VoxCtrl-Purpose: live`; a busy server answers a live clip, or a dictation past a full queue, with `503` | `docs/server.md` "Live text and server load"; `crates/voxctrl-server/src/engine.rs` (`Gate`); `http.rs` (`purpose`) | `core/.../LiveClips.kt`, `LiveTranscript.kt`; `ServerClient.transcribe(live = …)`, `Failure.BUSY` | `LiveClipsTest`, `LiveTranscriptTest`, `ServerClientTest` |
| 9 | The look: palette, icon | `VoxCtrl-Website` `base.css`; `src-tauri/icons/` | `app/src/main/res/values/colors.xml`, `drawable-nodpi/ic_voxctrl.png`, `mipmap-*` | — |
| 10 | Minimum server version | Release history | `Compatibility.MIN_SERVER_VERSION` | `CompatibilityTest` |
| 11 | The contract revision the server reports (`contract` in `/health`, from 0.9.19) | `http.rs` (`CONTRACT_REVISION`); `docs/clients.md` | `Compatibility.speaks`, `ServerInfo.contract` | `CompatibilityTest`, `ServerClientTest` |
| 12 | Voice isolation: `/v1/voice-sample` (GET/PUT/DELETE), `X-VoxCtrl-Client` on transcriptions, `voice_isolation` in `/health` (from 0.9.25) | `http.rs` (`voice_sample_*`, `CLIENT_HEADER`); `crates/voxctrl-server/src/isolation.rs`; `docs/voice-isolation.md` | `ServerClient.voiceSampleStatus/putVoiceSample/deleteVoiceSample`, `ServerConfig.clientId` | `ServerClientTest` |
| 13 | What makes a voice sample good enough: 20 s recorded, at least 8 s of speech above −42 dBFS, at most 0.2 % clipped | `crates/voxctrl-audio/src/voice_sample.rs` (`assess`) | `core/.../VoiceSample.kt` | `VoiceSampleTest` (the same cases) |

| 14 | Agent conversations: `/v1/agent`, `/v1/agent/turns` and its event stream, `…/stop`, `…/approval`, `/v1/agent/conversation`; `X-VoxCtrl-Client` and `source` on turns | `crates/voxctrl-server/src/http.rs` (`agent_*`); `crates/voxctrl-agent/src/lib.rs` (`TurnEvent`); `docs/agents.md` "Server API" | `ServerClient.agentStatus/agentTurn/agentStop/agentApproval/agentEnd`, `AgentEvent` | `ServerClientTest` |
| 15 | Which dictations are for the agent: "Hey <name>", "Vox Control", "Hey Vox" for an unnamed agent, the name's mishearings and "also heard as" spellings, send / reply / new / done / stop, yes and no, a garbled wake phrase | **Shared code**: `crates/voxctrl-commands` (`wake.rs`, `agent.rs`), built into the keyboard at `VOXCTRL_COMMANDS_COMMIT` (gradle.properties) | `native/voxcommands` (JNI); `core/.../VoxCommands.kt`, `AgentCommand.kt` (a wrapper) | The crate's own tests; `AgentCommandTest` checks the JNI layer |
| 16 | What is spoken of a reply: no markdown, code, links or `MEDIA:` lines; whole sentences as they complete | `crates/voxctrl-agent/src/speech.rs` | `core/.../Speakable.kt` | `SpeakableTest` (the same cases) |
| 17 | Speech for a reply: `POST /v1/audio/speech` with `"agent_voice": true` answers a 16-bit PCM WAV, in the voice shared with `PUT /v1/agent/voice` (VoxCtrl 1.0.2) | `http.rs` (`speech`); `docs/server.md` "API reference" | `ServerClient.speech`, `Wav.decode` | `ServerClientTest`, `CoreTest` |
| 19 | Typing the agent's words: `deliver` (`type`, `rewrite`) and `field` on `POST /v1/agent/turns`, `deliver` in `GET /v1/agent` (VoxCtrl 1.0.3) | `http.rs` (`agent_turn`, `deliver_of`); `voxctrl-agent` (`Deliver`, `TYPE_INSTRUCTIONS`, `REWRITE_INSTRUCTIONS`); `docs/agents.md` "Server API" | `ServerClient.agentTurn(delivery)`, `TurnDelivery`, `AgentStatus.deliver` | `ServerClientTest` |
| 20 | "Type that", "type …" and rewrite requests: which requests put the agent's words in the field, and how they are cleaned (wrapping quotes dropped) | **Shared code**: `crates/voxctrl-commands/src/field.rs`; `src-tauri/src/agent.rs` (`typeable`) | `core/.../FieldCommand.kt` (a wrapper over `VoxCommands`), `FieldText.typeable` | The crate's own tests; `FieldCommandTest`, `FieldTextTest` (the same cases) |
| 21 | The agent's own markers: `field_access` on a spoken turn (VoxCtrl 1.0.4), and a reply starting `[[type]]`, or being `[[rewrite]]` / `[[rewrite last]]` | `voxctrl-agent` (`FieldAccess`, `marker_state`, `marked`); `http.rs` (`TurnBody.field_access`) | `core/.../FieldMarker.kt`; `ServerClient.agentTurn(fieldAccess)` | `FieldMarkerTest` (the same cases), `ServerClientTest` |
| 22 | What a hosted agent is told: the default, type and rewrite instructions, the field-access instructions, how the field's text and cursor are shown, and how a rewrite's input is laid out | `voxctrl-agent` (`DEFAULT_INSTRUCTIONS`, `TYPE_INSTRUCTIONS`, `REWRITE_INSTRUCTIONS`, `FieldAccess::instructions`, `FieldContext::describe`, `Deliver::compose`) | `core/.../HostedPrompt.kt` | `HostedAgentTest` (the same texts, copied word for word) |
| 23 | The Runs API as a client uses it: `POST /v1/runs` with `Idempotency-Key`, its events and their translation, approvals as `once`/`deny`, a `voxctrl-<hex>` session id and the 30-minute idle rule | `voxctrl-agent` (`Agent::submit`, `translate`, `conversation_for_turn`) | `core/.../HostedAgent.kt` (`RunsApi`, `HostedSessions`) | `HostedAgentTest` |
| 24 | The reply voice: `GET /v1/audio/speech` (`engines`, `custom_voices`), `/v1/voices` and `/v1/voices/{name}` (multipart `audio`, `transcript`, `fingerprint`), `/v1/agent/voice` (GET/PUT/DELETE). A per-user key's reply voice is its own and kept across a rotated secret (VoxCtrl 1.0.16) | `http.rs` (`speech_status`, `list_voices`, `put_voice`, `delete_voice`, `share_agent_voice`, `agent_voice_of`, `user_route`); `keys.rs` (`agent_voice`, `rotate`); `docs/clients.md` | `core/.../ReplyVoice.kt`; `ServerClient.speechOffer/voices/putVoice/deleteVoice/agentVoice/setAgentVoice` | `ReplyVoiceTest` |
| 26 | The soul.md: `GET`/`PUT /v1/agent/soul` on the server (VoxCtrl 1.0.23), the same shape as the hosted agent's `/v1/me/soul` (`soul`, `default`, `updated_at`, `max_chars`); blank text resets. The desktop app's editor (`AgentTab.svelte`) works the same way: filled from the agent, Reload shown once edited | `http.rs` (`agent_soul`, `save_agent_soul`); `crates/voxctrl-agent/src/hosted.rs` (`Soul`); `docs/clients.md` row 21 | `core/.../AgentSoul.kt`; `ServerClient.soul/saveSoul/agentSoul/saveAgentSoul` | `HostedAgentTest`, `ServerClientTest` |
| 18 | The opening sentence of the recognition prompt (the wake phrases, "Hey <name>") and the 600 character cap on vocabulary | Opening: **shared code**, `crates/voxctrl-commands/src/prompt.rs` (`recognition_opening`); cap: `crates/voxctrl-inference/src/finalize.rs` (`VOCAB_PROMPT_BUDGET`) | `core/.../RecognitionPrompt.kt` | `RecognitionPromptTest` |
| 27 | Hands-free parts and the end word: when a lone "send" between pauses ends a part, the six checks, carrying a part that didn't end with it, the order parts are delivered in, the 180 s idle stop | **Shared code**: `crates/voxctrl-commands/src/segment_end.rs` (`EndPhrases`, `end_part`, `join_parts`), `crates/voxctrl-segments` (`Segmenter`, `InOrder`); the desktop's use of them is `src-tauri/src/hands_free.rs` | `native/voxcommands/src/hands_free.rs` (JNI); `core/.../HandsFree.kt`; `VoxKeyboardService` (parts, island check on the phone) | The crates' own tests and corpus; `HandsFreeTest` runs the corpus through the JNI layer |
| 28 | The memory file: `GET`/`PUT /v1/agent/memory` on the server (VoxCtrl 1.0.38), the same shape as the hosted agent's `/v1/me/memory` (`memory`, `updated_at`, `max_chars`); blank text empties it. The desktop app's card (`AgentMemory.svelte`) works the same way: filled from the agent, Save shown once edited | `crates/voxctrl-agent/src/hosted.rs` (`MemoryFile`, `memory_body`), `crates/voxctrl-server/src/http.rs` (`agent_memory`, `save_agent_memory`), VoxCtrl `docs/clients.md` row 26 | `core/.../AgentMemory.kt`; `ServerClient.memory/saveMemory/agentMemory/saveAgentMemory` | `HostedAgentTest`, `ServerClientTest` |
| 29 | Hands-free conversations with the agent: once a part goes to the agent the rest of the recording is for it, a pause ending a turn, "we're done"/"stop" said without the name, talking over an echo-cancelled reply (0.4 s, louder than the canceller's leftovers) | **Shared code**: `crates/voxctrl-segments` (`set_pause_end`, `Event::Paused`, `hear_over_reply`, `Event::Interrupt`), `crates/voxctrl-commands` (`parse_conversation_turn`); the desktop's use is `src-tauri/src/hands_free.rs` and `echo_cancel.rs` (PipeWire) | `native/voxcommands/src/hands_free.rs`; `core/.../HandsFree.kt`; `VoxKeyboardService` (conversation), `Recorder` (call microphone and `AcousticEchoCanceler`) | The crates' tests; `HandsFreeTest` |
| 33 | Editing selected text: which requests are plain edits, `field.selection` on a turn and how it is shown to the agent, and the spaces kept around the edit (VoxCtrl 1.0.73) | **Shared code**: `crates/voxctrl-commands/src/field.rs` (`is_selection_edit`); `voxctrl-agent` (`FieldContext`); `src-tauri/src/agent.rs` (`in_place_of`) | `FieldCommand.editsSelection`, `FieldContext.selection`, `HostedPrompt.describe`, `FieldText.inPlaceOf` | `FieldCommandTest`, `FieldTextTest`, `HostedAgentTest`, `ServerClientTest` (the same cases) |
| 30 | "Write …" (the rest typed exactly, never sent to the agent; "write that" is still the last reply) | **Shared code**: `crates/voxctrl-commands/src/field.rs` (`FieldCommand::Write`); neither app has the 0.35.0 / 1.0.50 "talk straight to the agent" switch any more (removed in Keys 0.36.0, VoxCtrl 1.0.52) | `native/voxcommands` (`field_json`, `nFieldCommandAfterWakeWord`); `core/.../FieldCommand.kt` (`Write`); `AgentConversation.write` | The crate's tests; `FieldCommandTest` |
| 25 | The agent's name: blank means "Vox"; the sentence that tells the agent its name, ahead of its instructions on every turn | **Shared code**: `crates/voxctrl-commands` (`WakeWords`, `identity_instructions`); `voxctrl-agent` (`turn_instructions`) | `VoxCommands.wakeName/identity`, `HostedPrompt.named`, `Prefs.DEFAULT_AGENT_NAME` | `AgentCommandTest`, `HostedAgentTest` |
| 31 | Skills that run by themselves: how a cron line is read, an hour's grace, once per time and at most hourly, a retry every five minutes, the `Scheduled: <skill>` input and its instructions, days and a time as a cron line | `voxctrl-agent` (`schedule.rs`), `src/lib/Notes/daily.ts` | `Cron`, `SkillSchedule`, `SchedulePlan`, `HostedPrompt.SCHEDULED_INSTRUCTIONS`, `HostedAgent.runScheduled` |
| 32 | One word list on all devices: how two lists are combined, what counts as removed, the limits, the retry after a `409` | `voxctrl-agent` (`words.rs`, `testdata/word-merge.json`) | `core/.../WordSync.kt`, the same `word-merge.json` in the test resources | `WordSyncTest` |

### Shared code: `voxctrl-commands`

Rows 15, 18, 20 and 25 are not mirrored: they are one piece of code. The
keyboard builds VoxCtrl's `crates/voxctrl-commands` crate (no dependencies)
behind a small JNI layer, `native/voxcommands`, so a phrase means the same on
the phone as on the desktop. It is pinned by commit in `gradle.properties`
(`VOXCTRL_COMMANDS_COMMIT`); `:core:fetchVoxctrlCommands` checks out only that
folder into `build/voxctrl-commands`. To take a change from VoxCtrl, raise the
commit to one on VoxCtrl's `master` and run the core tests. A change to the
crate's API also changes `native/voxcommands/src/lib.rs` and `VoxCommands.kt`.
See [Voice commands](./voice-commands.md).

Rows 22 and 23 also have a third side: the hosted agent service (voxagent, in
the private `JRufer/voxctrl-cloud` repository), which owns the Runs API's
additions the keyboard uses (`local_targets`, `local_action.request`,
`tool_result`, `usage.updated`, `GET /v1/me/usage`, `privacy_mode`). Its design
doc, Sections 6.2, 8.7 and 10, is the reference; the desktop app's hosted
provider uses the same shapes.

The sealed transport (0.9.0, `core/.../SealedSession.kt` and
`VoxagentCrypto.kt`) has no desktop side yet. Its reference is the public
`JRufer/voxagent-client` repository (the `voxagent-crypto` formats and the
Rust `SealedClient`), pinned at commit `ec5c042`, and voxagent's `/v2` routes.
`VoxagentCryptoTest` runs that crate's `vectors/v1.json`, copied to
`core/src/test/resources/voxagent/v1.json`: when the crate's formats change,
copy the new vectors, and the test says what no longer matches.
`SealedSessionTest` runs the handshake and sealed requests against a stand-in
enclave written from voxagent's `sealed.rs`.

Rows 15, 16 and 18 are rules kept twice, in Rust and in Kotlin, because the phone
decides for itself what a dictation means. A phrase added to one side is added
to the other in the same week, with the same test case.

## The client contract revision

`Compatibility.PROTOCOL_REVISION` (currently **1**) names the version of
points 1 to 5 that this keyboard was written against. It appears on the
settings screen's version line, so a bug report says which contract a build
speaks. VoxCtrl's `docs/clients.md` records the same number with the server
release that introduced it. From server 0.9.19, `/health` reports it as
`contract`, and a keyboard that finds a higher number than its own asks to be
updated rather than failing in some stranger way.

Raise the revision, in both repositories together, when the server changes
something in points 1 to 5 in a way an existing keyboard would notice. Do not
raise it for additions an old keyboard ignores (a new endpoint, a new optional
field, a new key in the pairing code).

## When VoxCtrl changes

Before merging a VoxCtrl change that touches any file in the "Owned by"
column, VoxCtrl's `docs/clients.md` asks the author to check it against the
contract. On this side:

1. Read the change against [protocol.md](./protocol.md). Does anything the
   keyboard sends stop being accepted? Does anything it reads change name,
   type or meaning?
2. If not, nothing to do here. Additive changes are invisible to the keyboard.
3. If so:
   - update `core` and the stand-in server in `ServerClientTest` to the new
     behaviour, keeping the old one working if servers in the field still
     have it;
   - update [protocol.md](./protocol.md) and, if needed,
     `Compatibility.MIN_SERVER_VERSION`;
   - raise `PROTOCOL_REVISION` here and the revision table in VoxCtrl's
     `docs/clients.md`;
   - release the keyboard **before or together with** the server change, never
     after, so no user is left with a server their keyboard cannot use.

### Changes that are safe for the keyboard

- New endpoints.
- New fields in `/health`, in a transcription answer, or in the error object.
- New keys in the pairing code's JSON.
- New optional request fields on `/v1/audio/transcriptions`.
- Accepting more audio formats.
- New server settings, engines, models.

### Changes that break the keyboard

- Renaming or removing `text` in the transcription answer.
- Requiring a request field the keyboard does not send (it sends `file`,
  `response_format`, and optionally `prompt` and `language`).
- Refusing 16 kHz mono 16-bit PCM WAV, or a `Content-Length` upload.
- Changing the `Authorization: Bearer` scheme, or requiring a new header on
  the three endpoints (such as `X-VoxCtrl-Client`).
- Moving `/health`, `/v1/models` or `/v1/audio/transcriptions`.
- Using a status other than 401 or 403 for a refused key.
- Changing the pairing code's prefix, its encoding, or the meaning of `h`,
  `p`, `k` or `f`.
- Changing what the fingerprint is computed over.

## When the keyboard changes

A keyboard change needs something from VoxCtrl only when it starts using more
of the server:

1. If it uses an endpoint or field already in the server, add it to
   [protocol.md](./protocol.md) and to the "What clients rely on" table in
   VoxCtrl's `docs/clients.md`, so the server's authors know it is now
   load-bearing. Raise `MIN_SERVER_VERSION` to the release that introduced it.
2. If it needs something the server does not have, the server change goes in a
   VoxCtrl pull request first. App changes stay in VoxCtrl; keyboard changes
   stay here.

## A manual end-to-end check

There is no automated test that runs this keyboard against a real server.
Until there is, run this before a keyboard release and after any server
release that touched the files above:

1. Start the server version in question and print a pairing code.
2. Pair a phone, or exercise the same requests with `curl` as below.
3. Dictate a sentence with live text on, and one with it off.
4. Turn the server's encryption on, pair again, dictate.
5. Stop the server, dictate, start it, tap **Retry**.

The requests, for checking a server without a phone:

```bash
KEY=vx_…; SERVER=http://homeserver:8787

curl -s $SERVER/health
curl -s -H "Authorization: Bearer $KEY" $SERVER/v1/models
curl -s -H "Authorization: Bearer $KEY" \
     -F response_format=json -F "file=@dictation.wav;type=audio/wav" \
     $SERVER/v1/audio/transcriptions
```

## Shared look

The bar uses VoxCtrl's palette and icon so it reads as part of the same
product. The values are copied, not linked: when the website's `base.css` or
the app icon changes, update `colors.xml` and the icon files here (point 9).
The typeface is the phone's own; the Geist fonts are not bundled.
