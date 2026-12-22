# Recording notes

Record a meeting or a voice memo and get a title, a summary, what was decided
and suggested to-dos (0.46.0). Home → **Recording notes**. The row is there
once your agent says it writes notes (`features.recording_notes`, a hosted
agent such as Vox AI), and for as long as there are notes on the phone.

## Making one

1. Tell the people around you that you are recording. Many places require it.
2. Tap **Record notes**. The first time, Android asks for the microphone and
   for notifications. Recording carries on with the screen off or in another
   app, and a notification shows the time with a **Stop** button.
3. Tap **Stop**. What is left is turned into text, the agent writes the notes,
   and a notification says when they are ready if you have left the page.

Dictation has to be set up first, because the recording is turned into text
where your dictation runs: on this phone, or on the speech server.

**Limits.** Four hours at most. It hears this phone's microphone only, so not
the other side of a call, and does not say who said what. An hour of talking
takes about 5 of your plan's turns.

## Reading one

Tap a note for its summary, decisions, suggested to-dos and the full
transcript. Tick the to-dos you want and tap **Add to my to-dos**; the rest
are left out. **Copy** and **Share** give the whole note as Markdown text.
**Delete** removes it for good: notes are only on this phone.

If the notes could not be written (no connection, no turns left), the
transcript is kept and **Write the notes** tries again. Pieces already done
are not asked, or paid, for twice.

## What happens to the recording

- The audio is only ever in memory. It is cut into parts of 12 to 28 seconds,
  at a pause where there is one (`NoteCutter`), and each part is dropped as
  soon as it is text. A phone slower than speech catches up after Stop.
- The text is saved on the phone after every part, so if the phone dies the
  note still has everything up to then. Notes are in the app's no-backup
  folder (`noBackupFilesDir/notes`, one JSON file each) and go into no backup.
- The transcript goes to the agent in pieces of up to 15,000 characters, about
  17 minutes of speech, and the notes on the pieces are then combined
  (`NoteWriter`). The service stores neither, and gives the model no tools, so
  nothing said in a meeting can make the agent act. See
  [Server Protocol](./protocol.md#hosted-agents).
- A part that can't be turned into text is left out and the note says how many
  are missing. A server out of reach is tried again for 10 minutes first.
- With a speech server, voice isolation is not used for notes: it would leave
  out everyone but you.

If turning speech into text falls too far behind (the waiting audio would take
a quarter of the memory Android gives the app), the recording stops by itself
and says so.

## The code

| | |
|---|---|
| `RecordNotesService` | A foreground service of type microphone, from Record notes until the notes are done: records, cuts, transcribes, notifies. Holds a wake lock so it works with the screen off |
| `Notes` | The store shared by the service and the page, and the call that writes the notes |
| `NotesSection` | The page |
| `NoteCutter`, `NoteWriter`, `RecordedNote`, `NoteStore` (`core`) | Where to cut, the pieces and their order, a note as JSON and Markdown, the files |

The keyboard can be used while recording. Its dictation goes first when both
need the phone's speech model; the recording's part is tried again.
