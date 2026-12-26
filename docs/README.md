# VoxCtrl Keys documentation

VoxCtrl Keys is a voice keyboard for Android and a thin client for a
[VoxCtrl](https://github.com/JRufer/VoxCtrl) server. The phone records, the
server transcribes, the keyboard types. The server is yours; nothing else is
contacted.

---

## Index

| Document | Description |
|---|---|
| [Overview](./overview.md) | What the keyboard does, what it leaves to other keyboards, design principles |
| [Installation & Setup](./installation.md) | Preparing the server, Tailscale, installing the APK, pairing, turning the keyboard on |
| [The Keyboard Bar](./ui.md) | The bar's parts and states, layout rules, where the typing keyboard goes, foldables, the Galaxy Z Fold 8 in every posture |
| [The Typing Keyboard](./typing.md) | The QWERTY keyboard under the bar: tapping, swiping, suggestions, the word list and its licence |
| [Talking to the agent](./agent.md) | "Hey Carl, …": what to say, the reply panel and bubble, the reply window, approvals |
| [Voice commands](./voice-commands.md) | The rules for wake phrases and commands: VoxCtrl's own code (`voxctrl-commands`), built into the keyboard |
| [The phone assistant](./assistant.md) | Using VoxCtrl Keys as Android's digital assistant, so the assistant shortcut goes straight to the agent |
| [Recording notes](./recording-notes.md) | Recording a meeting or memo for a summary, decisions and to-dos: how it works, what is kept, limits |
| [Daily briefing, to-dos and past conversations](./daily.md) | Skills that run by themselves at a set time, the to-do list with repeats, reading and continuing past conversations |
| [Synced words](./synced-words.md) | One list of names and jargon on all your devices, through your account |
| [On-device transcription and reply voice](./on-device.md) | Transcribing on the phone with a downloaded model (Moonshine Streaming, Cohere Nano), speaking replies on the phone (Phonon, or Pocket TTS or the experimental NeuTTS with voices made on the phone) and your own voice, downloads, the Model test page |
| [Updates](./updates.md) | Checking GitHub for a newer release and installing it, what is verified, what GitHub sees |
| [Privacy & Security](./privacy.md) | What leaves the phone and where it goes, permissions, how to verify it |
| [Configuration](./configuration.md) | Every setting, its default, and where it is stored |
| [Architecture](./architecture.md) | Modules, classes, the life of a dictation, threading |
| [Server Protocol](./protocol.md) | The exact requests the keyboard makes to `voxctrl-server`, and what it expects back |
| [Keeping in Sync with VoxCtrl](./sync-with-voxctrl.md) | Which changes in either repository affect the other, and the checklist for each |
| [Development Guide](./development.md) | Building, testing, CI, versioning, releasing, what is and is not verified |
| [Building and Signing Releases](./release-signing.md) | How the installable APK is built and signed, the one-time key setup, making a release, verifying a download |
| [Release notes](./release-notes/) | One file per released version |

---

## Quick summary

```
        Phone                                        Your server
┌──────────────────────┐                      ┌──────────────────────┐
│ Microphone           │                      │                      │
│   │ 16 kHz mono PCM  │   WAV over HTTP(S)   │   voxctrl-server     │
│   ▼ (memory only)    │ ───────────────────▶ │   whisper.cpp /      │
│ VoxCtrl Keys         │   through a tailnet  │   Moonshine /        │
│   ▲                  │ ◀─────────────────── │   Parakeet           │
│   │ text             │        {"text"}      │                      │
│ Text field of the    │                      │                      │
│ app you are using    │                      │                      │
└──────────────────────┘                      └──────────────────────┘
```

**Tech stack**

- **Language:** Kotlin, JDK 17
- **App:** Android `InputMethodService` with plain Views (no Compose, no
  support library beyond `androidx.window` for fold awareness)
- **Core:** a pure Kotlin/JVM module with no dependencies: HTTP client
  (`HttpURLConnection`), certificate pinning, pairing codes, WAV encoding,
  layout rules, the typing keyboard's keys, swipe decoder and editing rules
- **Build:** Gradle 8.14 (wrapper), Android Gradle Plugin 8.11, min SDK 29
  (Android 10), target SDK 36
- **Server:** VoxCtrl server 0.9.0 or newer, over its OpenAI-compatible API
