# One word list on all your devices

New in 0.48.0, for a hosted agent such as Vox AI. **Names and jargon** (Settings
→ Dictation) can be the same on this phone, on your other phones and in the
VoxCtrl desktop app (1.0.67, *Custom Dictionary*).

Turn on **Sync with my account** under the list, on each device that should
share it. It is off until you do, and shows once the agent's
`GET /v1/capabilities` says it keeps a list (`words_api`). An agent behind a
VoxCtrl server has none.

- **The first time**, this phone's list and your account's are combined.
  Nothing is removed.
- **After that**, a word you add, remove or respell on one device changes the
  others.
- A change made here goes out when you leave the field. Changes from other
  devices are fetched when the keyboard or Settings opens, at most every five
  minutes.
- Turned off, the phone keeps its list and stops following. Turned on again, the
  lists are combined as the first time. Signing out turns it off.
- At most 500 words are synced. With more, nothing is changed and the page says
  so. A word or phrase longer than 60 characters stays on this phone.

A comma always separates words, and capitals do not make a different word.

## A long list

While commands for the agent are on, only the first 600 characters of the list
go to the speech model, because it reads no more than that. The page then says
how many words that is. Put the ones you need most first; the order is synced
too. Which models use the list at all is in
[Configuration](./configuration.md#dictation).

## How it works

The phone remembers the list it last agreed on with the service. What was added
or removed on each side is told by comparing with it, so two devices that both
changed the list lose nothing. When another device saved first (`409`), the list
is read again and combined again. If the account's list is new or was reset,
nothing counts as removed. The two calls are in
[Protocol](./protocol.md).

| | |
|---|---|
| `core` `WordSync.kt` | Combining the lists (`merge`) and one sync. The same rules as `words.rs` in VoxCtrl's `voxctrl-agent`; both are tested with the same `word-merge.json` |
| `ServerClient.words`, `saveWords` | The two calls |
| `SyncedWords` | When to sync, and keeping what you type while a sync runs |
| `SettingsActivity` | The field, the switch and the notes under it |
