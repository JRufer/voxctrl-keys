# Voice commands

Which dictations are commands, and for what: the wake phrases ("Hey Carl",
"Vox Control", "Hey Vox" for an agent with no name), the agent's commands
(send, new conversation, stop, done), "type that" and the other requests for
the text field, yes and no to an approval, and the recognition prompt's
opening sentence. What each one does is in [Talking to the agent](./agent.md).

## One set of rules for the phone and the desktop

These rules are not written here. They are VoxCtrl's
[`crates/voxctrl-commands`](https://github.com/JRufer/VoxCtrl/tree/master/crates/voxctrl-commands),
the code the desktop app runs, built into the keyboard. A phrase that works
on one works on the other, and a fix on either side is a fix for both.

```
VoxCtrl repository                          This repository
crates/voxctrl-commands  ──(git, pinned)──▶ build/voxctrl-commands
  (Rust, no dependencies)                         │
                                                  ▼
                                   native/voxcommands (Rust, JNI)
                                                  │ libvoxcommands.so
                                                  ▼
                                   core: VoxCommands.kt
                                     AgentCommand, FieldCommand,
                                     RecognitionPrompt, HostedPrompt
```

- **The pin.** `VOXCTRL_COMMANDS_COMMIT` in `gradle.properties` names the
  VoxCtrl commit. `:core:fetchVoxctrlCommands` checks out only that folder,
  shallow, into `build/voxctrl-commands`, and checks the commit.
- **The JNI layer.** `native/voxcommands/src/lib.rs` exports one function
  per call in `VoxCommands.kt` (`Java_ai_voxctrl_keys_core_VoxCommands_n…`).
  Arguments and answers are plain strings: a command comes back as a small
  JSON object read with `Json`, "no command" as `null`. "Also heard as"
  spellings go in one per line. No call can unwind into the JVM: a panic
  answers "no command".
- **Builds.** The core tests build the library for the computer running them
  (`:core:buildVoxcommandsHost`) and load it through `java.library.path`. The
  app builds it for `arm64-v8a` and `x86_64` with cargo and the NDK's clang
  (`:app:buildVoxcommands`) and packages it as a JNI library.
- **If it cannot be loaded**, `VoxCommands.available` is false and every
  dictation is ordinary dictation: nothing goes to the agent unless the mic
  is held or the keyboard is in agent mode.

## Hands-free: "send"

With **Keep listening after "send"** on (Settings → Dictation, off by
default), a tap recording no longer has to end for its words to be typed. Say
something, pause, say "send" on its own, and pause again: what you said up to
"send" is typed (or goes to the agent, if it starts "Hey Carl") and the mic
stays on for the next part. Tap the mic to stop; what is left is typed
without saying "send". After three minutes with nothing said the recording
stops by itself.

"Send" must never fire where it isn't meant as the command, so six checks
all have to pass, and when any fails the words are kept and typed with the
next part:

1. **An island of sound.** The audio holds a short burst (0.2 to 1.0 s) with
   at least 0.35 s of quiet before it and 0.7 s after, and something said
   before it in the same part. Speaking again inside the 0.7 s cancels it;
   the bar shows "Sending…" in that window.
2. **The island alone says "send".** The burst is transcribed **on the
   phone** with a downloaded model and must be exactly the word. This is
   why the switch needs a downloaded model; nothing extra leaves the phone.
3. **Something comes before it.** A "send" said again on its own after a
   part went has nothing to send and is dropped, not typed.
4. **No dangling word before it** ("I will send", "the big send", "if you
   send", "did u send", "pls send", a comma or "um" before it).
5. **No quoting word** in the four words before it, in its own sentence
   ("say send", "the word send", quote marks; "Write to my notes. Send." does
   send).
6. **The part's own transcript agrees**: the part, transcribed where
   dictation already goes (once, as usual), ends with "send" and passes 3 to 5.

These rules are VoxCtrl's shared code, like the rest of this page:
`crates/voxctrl-commands/src/segment_end.rs` (`EndPhrases`, `end_part`,
`join_parts`) decides what a part's transcript means, and
`crates/voxctrl-segments` (`Segmenter`, `InOrder`) finds the islands and
cuts the parts and keeps them in order. `native/voxcommands/src/hands_free.rs`
exports them and `core/.../HandsFree.kt` wraps them; `HandsFreeTest` runs the
whole corpus (`crates/voxctrl-commands/tests/hands_free_corpus.txt`, hundreds
of sentences that must never send and the ones that must) through the JNI
layer.

While the recording goes on, the field shows all of it as live
(underlined) text: the words carried from earlier parts, any part still being
transcribed, then the part being spoken (`core/.../PartsOnScreen.kt`, 0.39.2).
Before 0.39.2 each new part's live text replaced the earlier parts on screen,
so a pause looked like it wiped the dictation, although the typed result was
whole. Live text's 45 s limit counts from the start of each part.

Not hands-free: holding the mic for the agent, a reply in the agent's reply
window, and the phone-assistant sheet. A part that fails to transcribe stops
the recording and says why.

### Talking with the agent hands-free

One tap can hold a whole conversation with the agent (0.32.0, the same as
VoxCtrl 1.0.42 on the desktop). Once a part of a hands-free recording goes to
the agent ("Hey Carl, what's on tomorrow? Send."), the rest of the recording
is a conversation: the bar shows the agent as the target, each reply is heard
with the mic still on, and what is said next goes to the agent without its
name, even while it is still working or speaking.

- **Ending a turn.** "Send", as always. With **Send after a pause** on
  (Settings → Vox AI Agent → Conversation, off by default), a pause of 0.5 to
  5 s (2 by default) after something was said ends the turn too; a "send" said before
  it is taken off. That includes the turn that starts the conversation, when
  it was said to the agent ("Hey Carl, what's on tomorrow?" and a pause).
  Plain hands-free dictation still needs "send": a pause in it is carried
  (`HandsFree.afterPause`).
- **Ending the conversation.** "We're done", "goodbye", "that's all, thanks"
  said as the whole turn (or "Hey Carl, we're done") end it and stop the mic;
  anything still being said is dropped. "Stop" or "be quiet" on its own stops
  the reply. Tapping the mic stops the recording as usual, and its last part
  still goes to the agent.
- **The agent's voice.** With **Let me talk over the agent** on (the
  default, on the same page), the conversation is recorded from the microphone Android uses for
  calls (`VOICE_COMMUNICATION`) with the phone's echo canceller
  (`AcousticEchoCanceler`), so the reply is taken out of the mic. Talking over
  a reply for about 0.4 s stops it, and the rest of it isn't spoken. The first
  second of each reply stays muted even so, while the canceller learns it
  (`ReplySettle`), so its own opening words can't stop it. Off, or
  on a phone without an echo canceller, the mic records silence while the
  agent speaks, so the reply is never transcribed as your next turn.

The rules are shared with the desktop: `Segmenter.set_pause_end`,
`hear_over_reply` and their `paused` and `interrupt` events in
`voxctrl-segments`, and `parse_conversation_turn` in `voxctrl-commands`
(JNI: `nSegmenterSetPauseEnd`, `nSegmenterHearOverReply`,
`nConversationTurn`). Nothing new leaves the phone: the echo canceller is the
phone's own, and parts go where dictation already goes.

## "Scratch that"

Say "scratch that" as a dictation of its own and the last dictation comes back
out of the field (0.51.0). Say it again for the one before, up to 20. Text the
agent typed for you counts too, and after an
[edit of selected text](./agent.md#editing-the-text-you-selected) your old text
comes back (0.52.0).

- It must be the whole dictation. "I had to scratch that itch" is typed.
- Nothing is deleted unless the field still has exactly that text right before
  the cursor. If you typed something after it, moved the cursor or went to
  another field, the bar says **Nothing to scratch**. A few apps don't tell
  keyboards what they hold, and there it never works.
- In hands-free dictation, say "scratch that", then "send". A failed one says
  nothing there, as the mic is still on.
- Said to the agent (a hold, the reply window), it goes to the agent.

What was typed is remembered in memory only, until you leave the field.
`core/.../ScratchThat.kt` has the rules. The desktop app has "scratch that" too
(VoxCtrl 1.0.72), with its own code: it cannot see the field it typed into.

## Voice shortcuts

Settings → **Voice shortcuts** holds names and the text each one types (0.51.0).
With one called "my address":

| Say | Typed |
|---|---|
| "Send it to my address" | Send it to my address |
| "Send it to insert my address" | Send it to 12 Main Street, Springfield |
| "Insert my address" | 12 Main Street, Springfield (just that: a full stop or question mark after it is dropped, a new line is kept) |

The word "insert" is what makes it a shortcut, so a name can be words you also
use. Live text shows the words as you said them until the dictation ends. To
type "insert my address" itself, when you have an agent, hold the mic and say "write insert my
address" ([Writing exactly what you say](./agent.md#writing-exactly-what-you-say)).

Shortcuts work wherever dictation runs and are kept on this phone only. They
are not used in what you say to the agent. The desktop app's snippets are
separate, and also follow "insert" (VoxCtrl 1.0.72). `core/.../Shortcuts.kt` has the rules.

## The agent's name

The name comes from the agent: the VoxCtrl server's agent name, or for a
hosted agent **What you call it**. A blank name is **Vox**. The same crate
writes the sentence that tells the agent its name at the start of every
turn's instructions ("Your name is Carl. … When asked your name, say Carl.");
for a hosted agent the keyboard adds it (`HostedPrompt.named`), and a VoxCtrl
server adds it for its own agent.

## Changing a rule

1. Change `crates/voxctrl-commands` in the VoxCtrl repository, with a test
   there, and merge it.
2. Raise `VOXCTRL_COMMANDS_COMMIT` here to that commit on VoxCtrl's `master`.
3. If the crate's API changed, change `native/voxcommands/src/lib.rs` and
   `VoxCommands.kt` to match.
4. Run `./gradlew :core:test`.

See [Keeping in Sync with VoxCtrl](./sync-with-voxctrl.md#shared-code-voxctrl-commands).
