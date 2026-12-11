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
