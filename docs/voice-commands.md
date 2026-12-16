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
   phone** with an On this phone model and must be exactly the word. This is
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

Not hands-free: holding the mic for the agent, a reply in the agent's reply
window, and the phone-assistant sheet. A part that fails to transcribe stops
the recording and says why.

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
