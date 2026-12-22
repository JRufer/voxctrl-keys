# VoxCtrl Keys

A privacy-first voice keyboard for Android. It is a thin client for
[VoxCtrl](https://github.com/JRufer/VoxCtrl): the phone records, your own
VoxCtrl server transcribes, and the words are typed into whatever app you are
using. No cloud service is involved, and the keyboard talks to nothing but the
server you point it at.

The keyboard opens as a single short bar with one job:

<img src="docs/images/bar-idle.png" alt="The voice bar: keyboard button, the Tap to speak pill with Hold for Agent under it and a green online dot, and backspace" width="480">

Tap the microphone, speak, tap again. Your words appear in the text field as
you say them and are replaced by the final transcript when you stop.

<img src="docs/images/bar-listening.png" alt="Recording: the pill shows a stop button, a live waveform and the time, and the words so far appear underlined in the text field" width="480">

The button on the left shows a full QWERTY keyboard with swipe typing under
the bar, and hides it again; the keyboard always opens with it hidden. On a
wide screen, such as an unfolded phone, it sits under your right or left
thumb, as set in the settings.

| Next-word suggestions | Swipe typing | What the swipe typed |
|---|---|---|
| <img src="docs/images/keyboard-next-word.png" alt="The typing keyboard under the bar, suggesting next words after a space" width="260"> | <img src="docs/images/keyboard-swipe.png" alt="A swipe in progress, drawn as a trail fading from teal to bright cyan" width="260"> | <img src="docs/images/keyboard-swiped.png" alt="The swiped word Hello in the field, with Help and Hero offered beside it" width="260"> |

If your VoxCtrl server has an AI agent, its replies show above the bar, and
anything it wants to run waits for your spoken yes or no. Say "type that" and
its answer is typed for you, "type a shorter version" for a variant, or "make
it more formal" to have it rewrite your text, which it reads out for a yes
first ([docs/agent.md](docs/agent.md)):

| A reply | Asking before it runs something |
|---|---|
| <img src="docs/images/agent-reply.png" alt="The agent's reply above the bar, with the pill set to reply to it" width="360"> | <img src="docs/images/agent-approval.png" alt="The agent asking to run a command, waiting for yes or no" width="360"> |

<details>
<summary>The settings screen</summary>

<img src="docs/images/settings.png" alt="The VoxCtrl Keys settings screen: keyboard, microphone and server sections" width="320">

</details>

These are screenshots of the real keyboard on an Android emulator, with
sample text; [docs/development.md](docs/development.md#screenshots) says how
they are made.

With **voice isolation** (VoxCtrl 0.9.25 and newer), your server keeps only
your voice: someone talking nearby, or a TV, is not typed. Record a 20-second
voice sample in the settings and turn on **Only transcribe my voice**.

> **Status: 0.2.0.** Dictation has been seen working on a Galaxy Z Fold 8
> (0.1.0). The typing keyboard (0.2.0) builds and its logic is tested in CI,
> but it has not yet been run on a phone. See
> [what is and is not verified](docs/development.md#what-is-verified).

## What you need

- An Android 10 or newer phone.
- For dictation on the phone itself, nothing else. To use your own VoxCtrl
  server: version 0.9.0 or newer, that the phone can reach. The
  recommended way is [Tailscale](https://tailscale.com) on both, so the server
  is never exposed to the internet. See [docs/installation.md](docs/installation.md).

## Quick start

1. Install the APK from the [latest release](https://github.com/JRufer/voxctrl-keys/releases).
   (Before the first release is published: the `voxctrl-keys-debug-apk`
   artifact of a CI run.)
2. Open **VoxCtrl Keys**, turn the keyboard on in the system's keyboard list,
   and allow the microphone.
3. Open **Where dictation runs** and tap **Download** to dictate on the phone
   itself. Or choose **My own server**, run `voxctrl-server --pairing-code` on
   it, paste the code into the app and tap **Connect**.
4. In any app, switch to the VoxCtrl keyboard and tap the microphone.

## Documentation

Everything is in [`docs/`](docs/README.md):

| | |
|---|---|
| [Overview](docs/overview.md) | What it is, what it does and does not do |
| [Installation & setup](docs/installation.md) | Server, Tailscale, pairing, turning the keyboard on |
| [The keyboard bar](docs/ui.md) | States, layout, foldables and the Galaxy Z Fold 8 |
| [The typing keyboard](docs/typing.md) | Tapping, swiping, suggestions, the word list |
| [Privacy & security](docs/privacy.md) | Exactly what leaves the phone, and where it goes |
| [Configuration](docs/configuration.md) | Every setting and where it is stored |
| [Architecture](docs/architecture.md) | Modules, data flow, threading |
| [Server protocol](docs/protocol.md) | The contract with `voxctrl-server` |
| [Keeping in sync with VoxCtrl](docs/sync-with-voxctrl.md) | What to check, in which repository, when either side changes |
| [Development](docs/development.md) | Building, testing, releasing |
| [Building and signing releases](docs/release-signing.md) | The release APK, the signing key, verifying a download |

## Repository layout

```
voxctrl-keys/
├── app/      # The Android app: the keyboard service, the bar, the settings screen
├── core/     # Plain Kotlin, no Android: server client, pairing codes, layout rules, swipe decoding. Unit-tested on the JVM
├── docs/     # Documentation (kept accurate with the code; see docs/development.md)
├── assets/   # The VoxCtrl icon
├── scripts/  # build-release.sh: the signed release APK; build-wordlist.py: the typing keyboard's word list
└── .github/  # CI (tests, debug APK, lint) and the Release workflow
```

## Reporting a problem

Open an issue on [GitHub](https://github.com/JRufer/voxctrl-keys/issues).
Problems with the server itself belong in
[VoxCtrl's issues](https://github.com/JRufer/VoxCtrl/issues).

## License

MIT, the same as VoxCtrl. See [LICENSE](LICENSE).
