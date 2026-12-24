# The phone assistant

VoxCtrl Keys can be the phone's digital assistant. The phone's assistant
shortcut then opens a small sheet where **everything you say goes to the AI
agent** behind your VoxCtrl server: no "Hey" and no name.

It is off until you turn it on, and Android asks you to choose it as well.
Like the agent itself, it needs no account with your own agent; with Vox AI
(the agent your VoxCtrl account hands out) the account must be a subscriber,
otherwise this page is locked and the sheet only says so (see
[Who can use the agent](./agent.md#who-can-use-the-agent)).

## Turning it on

1. Settings → **Phone assistant** → **Use as phone assistant**. This only
   makes the app selectable; until then Android does not list it.
2. Android's assistant settings open. Under **Digital assistant app** (on
   some phones: Default apps → Digital assistant app), choose **VoxCtrl
   Keys**.
3. Call it up the way your phone calls up its assistant: a long press on the
   side or home button, or a swipe in from a bottom corner.

**Samsung phones** (including the Galaxy Z Fold 8): the side button's long
press is set under Settings → Advanced features → Side button. Choose the
digital assistant there. Double press is a separate setting and is usually the
camera; whether it can be given to the assistant depends on the One UI
version.

Turning the switch off stops the app answering as the assistant. If it was the
chosen one, Android's assistant settings open so you can choose another.

## Using it

The sheet opens at the bottom of the screen, over whatever app is open, and
listens straight away. It is the keyboard's voice bar with only the pill (no
keyboard button and no backspace), always in the agent's green, since
everything said there goes to the agent: "Talk to <agent>" when it waits for a
tap, the green waveform while it listens, and the agent's panel above it.

- Speak, and tap the button when you are done. It keeps listening through
  pauses until you tap (or for at most five minutes), so you can stop and
  think mid-sentence. With **Send after a pause** on (Settings → Vox AI
  Agent → Conversation, off by default), stopping talking for 2 seconds sends it too, so a
  question needs no tap: see
  [Sending after a pause](./agent.md#sending-after-a-pause).
- The agent's panel shows the message going out, the agent working, and the
  reply, which is read aloud.
- When the reply has been spoken the sheet listens again for your answer, so
  a conversation needs no more taps; tap the button when you have answered.
  If you say nothing at all for seven seconds it stops listening, so the
  microphone is not left open; tap the bar to speak again.
- An approval is read out, and then the sheet listens for "yes" or "no".
- Tap above the sheet, or go back, to put it away. That stops the speech. The
  conversation stays on the server, and the keyboard or the desktop app can
  carry it on.

Your voice is turned into words where your dictation is (Settings → **Where
dictation runs**): on this phone, or by your server. Before 0.49.1 the sheet
always used the server.

If dictation is not set up, the microphone is not allowed, or there is no
agent, the sheet says which.

## What it needs

- An agent, as for [Talking to the agent](./agent.md).
- Dictation set up: a model on this phone, or a VoxCtrl server.
- The microphone permission, which the keyboard already asks for. The sheet
  cannot ask for it itself; it tells you to open the app.

## The microphone

Android lets an app hear the microphone only while it is in use: an activity
on screen, the keyboard showing in some app, or a foreground service of type
microphone. The sheet on its own is none of these, so before 0.35.1 it heard
nothing unless a text field somewhere had the keyboard up: the counter ran
and every sample was silence.

So while the sheet listens it runs `AssistantMicService`, a foreground
service of type microphone, and stops it as soon as it stops listening.
Android shows its microphone indicator and a quiet "Listening for your agent"
notification for that time; the service itself records nothing. If a
recording still comes back as pure silence (some phone that refuses the
service), the sheet says "Android gave the microphone no sound" instead of
sending it.

## How it is built

Android's standard assistant hooks, in `AssistantService.kt` and
`AssistantSession.kt`:

| Class | What it is |
|---|---|
| `AssistantService` | A `VoiceInteractionService`: what makes the app selectable. It does nothing itself |
| `AssistantSessionService` | Makes one `AssistantSession` each time the assistant is called up |
| `AssistantSession` | The sheet: records, gets the words from the phone's model or the server (`ModelStore.forDictation`), and gives them to an `AgentConversation` with `"source": "assistant"` |
| `AssistantMicService` | A foreground service of type microphone, run only while the sheet listens, so Android gives the sheet real sound (see [The microphone](#the-microphone)) |
| `AssistantRecognitionService` | Android only lists an assistant that names a speech recognition service. This one tells any other app that asks that it has none: recognition here is the sheet's own |

All three services are `android:enabled="false"` in the manifest. The
settings switch enables and disables them with
`PackageManager.setComponentEnabledSetting`.

The sheet uses the same `Recorder`, `ServerClient`, `KeyboardBar` (the
voice bar, through `assistantBar`), `AgentPanel` and `ReplyPlayer` as the
keyboard, and the same rules: the microphone is open only
while the sheet shows it is listening, recordings are held in memory, and
they stay on the phone or go to your server, and nowhere else.
