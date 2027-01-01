# Talking to the agent

The keyboard can send what you say to an AI agent instead of typing it, read
its reply aloud and show it, and let you answer by voice. The agent can be
either of two kinds (Settings → **Vox AI Agent** → **Connection**):

- **The agent on your VoxCtrl server.** Any agent harness your server is set
  up with (Hermes was the first). Its address and key are entered on the
  server, never on the phone, and the conversation lives there too: the
  phone, the desktop app and the phone-assistant sheet all continue the same
  one. Server setup is in the VoxCtrl repository:
  [Talking to an AI agent](https://github.com/JRufer/VoxCtrl/blob/master/docs/agents.md).
- **A hosted agent** ("Another agent" on that page). A hosted agent service
  the phone talks to directly, such as VoxCtrl's hosted agent: see
  [Hosted agents](#hosted-agents).

Your own agent (the one on your VoxCtrl server, or a hosted agent address
you entered yourself) needs no account. Only **Vox AI**, the agent a VoxCtrl
account hands out when you sign in, needs that account to be a subscriber.
See [Who can use the agent](#who-can-use-the-agent).

Everything below works the same with either. The examples call the agent
Carl; say whatever your agent is called. An agent with no name is **Vox**.

- [Who can use the agent](#who-can-use-the-agent)
- [What to say](#what-to-say)
- [Putting answers in your text](#putting-answers-in-your-text)
- [What you see](#what-you-see)
- [Replying](#replying)
- [Approvals](#approvals)
- [Settings](#settings)
- [Hosted agents](#hosted-agents)
- [How it works](#how-it-works)

## Who can use the agent

**Your own agent needs no account.** Signed out, Settings → **Vox AI Agent**
is yours to set up: the agent on your VoxCtrl server, or a hosted agent whose
address and key you entered. The same holds while signed in to an account
that does not hand out an agent.

**Vox AI needs a subscription.** Signing in to a VoxCtrl account that hands
out an agent makes the agent Vox AI, the account's own (see
[Accounts](./protocol.md#accounts)), and that is for subscribers:
`AccountRules.agentUnlocked` in core, from whether the account manages the
agent and what the account server last said. Signing out gives you back the
agent you had before. A paused account stops handing out the agent at its
next check, which also gives your own agent back.

While Vox AI is locked (signed in, the account's agent in place, but the
account is not, or no longer, a subscriber):

- Settings → **Vox AI Agent** and **Phone assistant** say why at the top, with an
  **Account** button, and every control under that is off, the rows to the
  pages under Vox AI Agent included. Their home rows read "Needs a
  subscription". Your settings are kept.
- Nothing is sent to the agent: "Hey Carl, …" is typed like anything else,
  the mic offers no "Hold for Carl", reminders are not fetched, and the agent
  is not asked whether it is there.
- The phone assistant sheet says "Vox AI is for VoxCtrl subscribers"
  instead of listening.

From 0.29.0 to 0.36.0 every agent, your own included, needed a signed-in
subscriber; 0.37.0 put back the own-agent use earlier versions allowed.

The keyboard learns whether you are a subscriber when you sign in and at each
account check (when the keyboard opens, at most every 6 hours). This is the
app's own gate: a hosted agent also refuses anyone without a valid account
token. The desktop app has the same rule.

## What to say

Dictate as usual: tap the microphone, speak, tap again. A dictation that
starts with "Hey" and the agent's name is sent to it and **not typed**.

| Say | What happens |
|---|---|
| "Hey Carl, …" | Sends the rest, continuing the conversation or starting one |
| Anything, while the button is green | A reply in the same conversation |
| "Hey Carl, new conversation …" | Starts fresh with the rest of the phrase |
| "Yes" / "no" | Answers when the agent asks to approve a command |
| "Hey Carl, stop" | Stops the speech, the rest of the reply included; said again, stops the agent's run |
| "Hey Carl, we're done" (also "goodbye", "end the conversation") | Closes the reply window and ends the conversation |
| "Vox Control, tell Carl …", "reply to Carl …", "done with Carl" | The long form: works for any name, as a backup |

"Hey Carl" counts only at the start of what you say (after "okay" or "so" at
most), so "I said hey Carl to him" is typed, and so is a bare "Carl, …"
without the "Hey". "Vox Control" (or "VoxCtrl") always works. "Hey Vox" wakes
the agent only while it has no name: once it is called Carl, "Hey Vox" is
typed like any other words.

Names of five letters or more are still recognised with one letter misheard;
a shorter name must come back spelled exactly. If your speech engine writes
the name another way ("Karl"), add that spelling to **Other
spellings it answers to** in Settings → **Vox AI Agent**. Common mishearings of "Vox" ("hey box") are recognised
too. Without a wake phrase nothing is sent to the agent, so a sentence that
merely mentions it is typed.

The keyboard has no output targets of its own, so after "Hey Carl" everything
that is not a command for the agent goes to the agent (on the desktop, "Hey
Carl, notes, …" still goes to a notes target).

### Writing exactly what you say

When you are talking to the agent ("Hey Carl, …", holding the microphone, or
in the reply window), start with **"Write"** to type something instead:

| Say | What happens |
|---|---|
| "Hey Carl, write I'll be there at five." | "I'll be there at five." is typed in the field exactly as you said it, like a dictation. Nothing is sent to the agent |
| "Write …" while holding the microphone or in the reply window | The same |

"Write" must be the first word (after "okay", "can you" or the agent's name at
most), so "how do I write a cover letter?" is a question for the agent. For
text the agent should compose, say "draft …" or "compose …" ("draft Sam a reply
saying I'm running late"). "Write that" and "write that down" still type the
agent's last reply. The rule is VoxCtrl's `voxctrl-commands` crate, so the
desktop app understands the same words.

The keyboard has no switch to send every dictation to the agent without "Hey
Carl" (0.35.0 had one; 0.36.0 removed it). A tap of the microphone is a
dictation; hold it to talk to the agent.

### Hold for the agent

The microphone button has two gestures: **tap to dictate, hold to talk to the
agent.** Under "Tap to speak" the button says "Hold for Carl" (the agent's
name, or "Vox" when it has none) whenever an agent is set up. Once the finger
has been down for 0.4 s the press counts as a hold: the button clicks and
turns green, and it records for as long as your finger stays down. Lifting the
finger sends what you said to the agent; nothing is typed. A quicker press is
a tap and dictates as usual. There is no double tap and no agent mode: each
message to the agent is its own hold (or starts with "Hey Carl").

**With no agent set up, holding does nothing.** An agent is set up when you
are signed in to an account that provides one, or a VoxCtrl server or hosted
agent is entered in Settings, and it says it is there. Without one there is no
"Hold for …" hint, a press longer than 0.4 s gives no click, records nothing
and does not dictate when lifted (only a tap dictates), and "Hey Vox, …" is
typed as plain text. Signing out turns this off at once.

Afterwards the button is back to typing: there is no reply window, so your
next tap types as usual. The reply stays on the panel for the reply window's
length so it can be read, marked "Hold the mic to reply to Carl"; hold again
to answer it. When a reply came from "Hey Carl" instead, the green "Reply to
Carl" button stays up for the reply window and a plain tap answers it. An
approval waits for a tapped yes or no. A hold too short to record anything
(under a third of a second of sound) is dropped.

**A press while the button is grey is never a tap.** While the button is
finishing a recording, or shows a notice such as "Didn't catch that" for a
moment, a finger that goes down on it is not taken for a tap when it lifts,
since by then the button would be ready and the tap would start a dictation
nobody asked for. If the finger stays down, the press becomes a hold as soon
as the button is ready (and has been held for 0.4 s): it clicks and records
for the agent. A quick press in the grey moment does nothing.

With a screen reader, a long press starts the recording, and since there is
no finger to lift, a tap on the button sends it.

### Sending after a pause

With **Send after a pause** on (Settings → Vox AI Agent → Conversation, off by default), a
recording for the agent ends by itself once you have asked something and then
stopped talking for 2 seconds (a setting, 0.5 to 5 s): ask, wait, and the
agent answers. It covers every recording that goes to the agent: a hold (even
with the finger still down; lifting it afterwards does nothing), a tap in the
reply window, the "yes" or "no" for an approval, and the
[phone assistant](./assistant.md#using-it), where it makes a whole
conversation hands-free.

- A tap (or lifting the finger) still sends at once, as before.
- A pause only counts after at least 0.3 s of speech, so a click or a cough
  before you start does not send an empty question.
- "Stopped talking" means the microphone level dropped below what counts as
  speech (`PauseSend.SPEECH_LEVEL` in core, the level the assistant sheet
  already used). Background noise as loud as speech keeps the recording
  going; tap to send then.
- Ordinary dictation is unchanged: a pause never ends a tap that types.
- The same setting ends your turn in a hands-free conversation (see
  [Voice commands](./voice-commands.md#talking-with-the-agent-hands-free)).
  Until 0.45.0 that was a setting of its own, **End my turn after a pause**.
  An update makes one of the two: on if either was, with the length of the
  one that was on, or the longer when both were (`PauseSend.merge` in core).

Before 0.27.2 the assistant sheet always stopped after a 1.6 s pause, which
cut people off while they thought; that is why this is a setting and is off
unless you turn it on.

### Putting answers in your text

The keyboard owns the text field you are writing in, so it can type the
agent's answer for you, or have the agent rewrite what is there. The agent
itself never touches the field: it only writes text, which works with any
agent behind the server. While talking to the agent (agent mode, the reply
window, or after "Hey Carl, …"):

| Say | What happens |
|---|---|
| "Write …" | The rest is typed exactly as you said it, not sent to the agent: see [Writing exactly what you say](#writing-exactly-what-you-say) |
| "Type that", "paste that", "type your answer", "write that down" | The last reply is typed at the cursor, as it is. Nothing is sent to the agent |
| "Type a shorter version", "type just the engine names", "type it in Spanish" | The agent is asked for text to type. It is shown as it arrives, not spoken, then typed at the cursor |
| "Make it shorter", "rephrase that", "change Tuesday to Wednesday in it" | After the agent has typed something: a rewrite of what it typed |
| "Rewrite my text to sound more formal", "fix the spelling", "clean up everything I wrote" | A rewrite of everything in the field |

"Hey Carl, type that" also works from typing mode, right after an answer.

**In any other words, the agent decides.** Every spoken turn tells the agent
(through the server, VoxCtrl 1.0.4) that this keyboard can type into the
field and, unless it is a password field, rewrite it. So "draft Sam a reply
saying I'm running late", "draft a two-line bio for this box" or "put my
address in here" work too: the agent starts its reply with `[[type]]`, and
the keyboard types the rest instead of speaking it. Nothing is spoken until
the reply's first characters show which kind it is. Asked to change text
already in the field in words the table misses, the agent answers
`[[rewrite]]` (everything in it) or `[[rewrite last]]` (what it typed last),
and the keyboard sends the field's text with your request, as a rewrite that
waits for your yes. With a server before 1.0.4 only the phrases in the table
work.

**Finishing what you started.** When the field already has text, the keyboard
sends it along with each request to the agent, with where the cursor is. So
"finish this for me" or "add a closing line" gets a completion that carries on
from your words, typed at the cursor; with an empty field the agent writes
from your request alone.

**After text is typed, the mic goes back to typing**, so you can carry on
dictating the sentence. The panel shows **TYPED FROM CARL** with the text
and a draining line for the reply-window time (at least 5 seconds):
**hold the mic** within it, or any time later, to go back to the agent
and ask it to change what it wrote, or to rewrite the whole field.

**A rewrite is read out before it goes in.** The agent is given the text to
change (and, for a part, the rest of the field for context), and its rewrite
is spoken and shown as **REWRITE FROM CARL** (amber). Tap the mic and say
**yes** to put it in place of the old text, or **no** to keep yours; the reply
window then opens to ask for something else. Silence for about half a minute,
or **Close** keeps your text. If the text it
would replace has changed meanwhile, nothing is replaced and the panel says
so.

The field's text, and what is selected in it, goes to your server, and on to the agent, with what you say
to the agent while the field has text in it, and for a rewrite; never from a
password field, and it is not kept on the phone. "Type a shorter version" and rewrites need a
VoxCtrl server 1.0.3 or newer; "type that" works with any. The phone-assistant
sheet has no text field, so there these are ordinary messages.

#### Editing the text you selected

Since 0.52.0. Select text in the field, **hold the mic** and say what to do with
it. "Hey Carl, …" with a tap works too.

| Say | What happens |
|---|---|
| "Make this shorter", "fix the grammar", "translate this to Spanish", "turn this into bullet points" | The new version is shown as it arrives, not spoken, and replaces the selected text |
| "Scratch that" (a tap, not a hold) | Your old text comes back, while nothing has changed since |
| "What does this mean?" | The agent sees the selected text and answers as usual |

- **It isn't read out for a yes first**, unlike a rewrite of the whole field:
  you pointed at exactly the text to change, and "scratch that" undoes it.
- Plain requests are recognised on the phone (`is_selection_edit` in
  `voxctrl-commands`). In other words the agent decides: it answers
  `[[rewrite]]`, and the keyboard sends the selected text with your request.
  That second step is one more turn.
- **If the text changed** while the agent worked, or it can't be told which of
  several copies was meant, nothing is replaced and the panel says so. Hold the
  mic and say "type that" to put the new version at the cursor.
- Only the text is replaced: formatting inside the selection is lost.
- Some apps don't tell keyboards what is selected. There it works as if nothing
  was.

While text is selected, the field shows no live text, which would replace the
selection before you had finished speaking. An ordinary dictation replaces it
at the end.

"Type that", "type …" and which requests are rewrites are decided by VoxCtrl's
`voxctrl-commands` crate, the desktop app's own code, which the keyboard runs
([Voice commands](./voice-commands.md)); acting on a rewrite is the keyboard's
own. The desktop app cannot read another app's text field, but it can edit
selected text (VoxCtrl 1.0.73).

### When the wake phrase comes back as other words

A name like "Carl" or "Vox" is not always spelled the way you mean it, so
three things help it through:

- **A hint to the server.** While commands for the agent are on, every
  dictation carries a recognition prompt naming "Vox Control" and "Hey Carl"
  ("Hey Vox" for an agent with no name), ahead of your **Names and jargon**.
  whisper.cpp models use it. Parakeet and Moonshine ignore prompts altogether.
- **Other spellings it answers to.** The spellings your engine writes for the name, which
  you add in Settings → **Vox AI Agent**.
- **A looser match for "Vox".** At the start of a dictation the keyboard
  also accepts a garbled "Hey Vox" or "Vox Control": "hey" (or "hay") and
  any one word, a short word that sounds like "vox" before "control", and
  run-together forms such as "Hayvox" or "Boxcontrol". Because that is loose,
  it only counts when a sending word and the agent's name follow at once:
  "Hey Vaughn, tell Carl …" is sent, "Hey Sam, Carl is down" and "Hey Sam,
  stop" are typed.

The name is the server's when the agent is behind your server: if the server
calls its agent something else, that is the name to say. The keyboard learns
a new name the next time it asks the server (when it opens, at most every 15
seconds). A hosted agent is called what you type in **What you call it**.

All of these rules are VoxCtrl's `voxctrl-commands` crate: the same code the
desktop app runs, built into the keyboard. See
[Voice commands](./voice-commands.md).

## What you see

A panel appears above the bar:

| Panel | Means |
|---|---|
| **SENT TO HERMES** | The server has the message |
| **HERMES IS WORKING**, with a line such as `terminal: ls /backups` | The agent is using a tool |
| **HERMES** and text | The reply, as it arrives. It is spoken a sentence at a time |
| **HERMES ASKS TO RUN** (amber), a command | An approval: see below |
| **CARL** (green), "Your reply goes to Carl", a draining line | The reply window is open |
| **HERMES · PROBLEM** (amber) | What went wrong, for a few seconds |
| **HERMES IS WRITING** and text | Text for the field, as it arrives. It is not spoken |
| **TYPED FROM HERMES** (green), a draining line | The text went into the field; hold the mic to change it |
| **REWRITE FROM HERMES** (amber) | A rewrite waiting for your yes or no |

The panel's button is **Stop** while the agent works or speaks, **Type
normally** while the reply window is open, and **Close** otherwise.

While the agent works or speaks there is also a **×** beside **Stop**. It
silences the reply at once and puts the panel (or the floating bubble) away,
but does not stop the turn: the agent finishes out of sight and unspoken, so
the reply is in the conversation, "type that" can type it, and your next
message carries on from it. An approval the agent asks for after that still
shows and is spoken. Putting the phone-assistant sheet away does the same.

**Stop** silences the rest of the reply too, not only the sentence being
spoken, and keeps the panel: the reply keeps arriving on screen, silently,
and the reply window opens when it is in. A tap on the reply itself puts the
panel away and silences it, like **×** (not while an approval or a rewrite
waits for a yes or no).

While a turn is running the microphone button reads "Carl is replying" with
`Stop`. The first tap only silences the turn, even when it falls before the
first sentence or between two; a second tap stops the agent's run. With
nothing to hear (replies not read aloud, text for the field, an approval
already read out) the first tap stops the run. Starting a dictation, by a
tap or a hold, also silences whatever the agent is saying, so the microphone
does not record it. This works the same for the phone's own voice and the
server's.

With **Show replies in a floating bubble** on, the same panel floats near the
top of the screen over whatever app is open, and stays after the keyboard
closes. It never takes the focus. If Android's "Display over other apps"
permission is missing or taken away, the keyboard's own panel is used instead.

A long reply shows its last few lines; the whole reply is spoken, and is in
the desktop app's History.

Replies are spoken **on the phone**: each sentence is sent to your VoxCtrl
server's text-to-speech (`POST /v1/audio/speech` with `"agent_voice": true`)
and the audio is played here. The voice is the one picked in the VoxCtrl
desktop app (Settings → Text-to-speech, the VoxCtrl server's engine and voice,
an uploaded custom voice included), which the app shares with the server.
Until it has, or with a server before VoxCtrl 1.0.2, it is the server's
default voice. Nothing is played on the server or on another
device. If a sentence cannot be spoken, "Not spoken: …" appears under the
reply with the reason, and the reply window still opens.

## Replying

When the reply has been spoken, the **reply window** opens for 15 seconds (a
setting). So that it cannot be mistaken for ordinary dictation:

- the microphone button turns green, with a microphone on a green disc, and
  reads **Reply to Carl**;
- the panel reads **Your reply goes to Carl**, with a line that drains as
  the window runs out;
- while you record a reply the button stays green, and nothing is shown in the
  text field, not even live text.

Tap the microphone and speak: it goes to the agent. Starting to record holds
the window open until that recording is dealt with. **Type normally** closes
the window at once; so does letting it run out. After that, dictation is typed
again, and "Hey Carl, …" or "Vox Control, reply to Carl …" still reaches the conversation.

Outside the reply window and agent mode, a dictation that starts with the wake
word and is not for the agent is typed (with the wake word, since the keyboard
has no other voice commands). While the button is green, everything said goes
to the agent, including a wake word that led nowhere.

## Approvals

If the agent is set to ask before risky commands, the panel shows what the
command is for and the exact command, and the question is read aloud. Tap the
microphone and say **yes** or **no**. The keyboard only ever answers "once" or
"deny", and an approval that gets no answer within about half a minute is
denied: silence never approves anything.

## Settings

Settings → **Vox AI Agent** (locked while Vox AI needs a subscription, see
[Who can use the agent](#who-can-use-the-agent)) turns the agent on, names it
and says how it replies. Everything else is on a page of its own, opened from
a row there (0.45.0); Back returns to it. Each setting has one line of help,
and **Learn more** opens the rest.

| Setting | Default | |
|---|---|---|
| Vox AI Agent | On | Only matters when there is an agent. Off, "Hey Carl, …" is typed like anything else. The line under it says **Ready**, or what is missing |
| What you call it | Vox | Shown for a hosted agent: see [Hosted agents](#hosted-agents). The agent on your server is named there |
| Other spellings it answers to | Empty | Other spellings your speech engine writes for the agent's name, separated by commas ("Karl" for Carl); "Hey" and any of them wakes the agent too. Saved as you type |
| Read replies aloud | On | In the voice on **Reply voice**. With the server's voice, text-to-speech must be on on the server |
| Show replies in a floating bubble | Off | Asks for "Display over other apps" when turned on |

| Page | Holds |
|---|---|
| Reply voice | The voice replies are spoken in, on this phone ([On-device](./on-device.md#reply-voice-on-this-phone)) or on the server ([Server Protocol](./protocol.md#reply-voice)), and adding a voice of your own |
| Conversation | **Send after a pause** (off, 2 s: see [Sending after a pause](#sending-after-a-pause)), **Reply window (seconds)** (15; 0 turns it off) and **Let me talk over the agent** (on: see [Voice commands](./voice-commands.md#talking-with-the-agent-hands-free)) |
| What it knows about you | [Memory](#memory), [Personality](#personality) and [Skills](#skills), a page each |
| What it can use | [Phone info](#phone-info), [Phone actions](#phone-actions) and [Commands on your PC](#commands-on-your-pc), each off until you turn it on. Shown for a hosted agent |
| Devices and backup | [Devices](#devices), for a hosted agent with end-to-end encryption, and [Backup](#backup) |
| Connection | Which agent: Vox AI through your account, the agent on your VoxCtrl server, or another with its address and key. Also what a hosted agent has been used for this month |

Memory, Personality, Skills and Devices and backup are filled in by the
agent. While it has not answered they say why, with a button to
**Connection**.

## Phone info

Settings → **Vox AI Agent** → **What it can use** → **It can look up** lists
things Vox AI may ask this phone for when a question needs them, and only then (0.40.0, hosted agents).
Each is off until you turn it on.

- **Location**: your approximate location, about 1 km, for questions such as
  "coffee near me", "what's open around here" or "what's the weather here".
  Turning it on asks for Android's approximate location permission; refusing
  it leaves the switch off, and revoking it later in Android's settings turns
  it off here too. The phone reads it only while the agent waits for it, with
  the keyboard or the assistant sheet open.

- **Phone's status** (0.41.0): your battery level and whether it is
  charging, whether you are on Wi-Fi, mobile data or offline, and whether Do
  Not Disturb is on, for questions such as "how much battery do I have?". No
  permission is needed.
- **App and field type** (0.41.0): with each request from the keyboard, which
  app you are typing in and what kind of field it is (a search box, a chat
  message, an email body), so a reply meant for the field fits it. Never the
  field's text, and nothing for a password field. Unlike the others it goes
  with every keyboard request while on, because the agent cannot know to ask
  for it. The assistant sheet has no field, so it sends nothing.
- **Calendar** (0.42.0): the events on your phone's calendars (title, time and
  place) for up to a week at a time, for questions such as "what's on
  tomorrow?", "am I free Friday afternoon?" or "when is my dentist?". Never
  attendees or notes. Because titles and places can come from other people's
  invitations, Vox AI asks before saving anything to memory in a request that
  read your calendar. Turning it on asks for Android's calendar permission.
- **Contacts** (0.42.0): the numbers and email addresses of up to five
  contacts matching a name you say, for questions such as "what's Sarah's
  number?". The address book is never sent whole. Turning it on asks for
  Android's contacts permission.

Both are read only here; adding an event or texting someone is under
[Phone actions](#phone-actions).
Allowing a permission when Android asks leaves its switch on (before 0.42.1
the switch went back off as the dialog opened, so the signal was never
offered). Refusing it leaves its switch off, and revoking it later in
Android's settings turns it off here too.

A reply that used a signal says so underneath (**Used your location**, **Used your calendar and contacts**). The agent
asks only when the question needs it, and a saved home in your memory is
still where you live: the phone's location answers "here" and "near me".
What is sent, and where it goes, is in [Privacy](./privacy.md#phone-signals)
and [protocol.md](./protocol.md#phone-signals). An agent that does not ask
for phone info yet says so under the switch.

## Phone actions

Settings → **Vox AI Agent** → **What it can use** → **It can do** lists things
Vox AI may do on this phone when you ask (0.43.0, hosted agents). Each is off until you turn it
on.

- **Calls**: "call Sarah", "call the dentist back". With **Contacts** on, Vox
  AI looks the number up first; otherwise say the number. Turning it on asks
  for Android's phone permission: with it, the call starts when you say yes;
  without it, the dialer opens with the number and you press call.
- **Texts**: "text Sarah I'm running ten minutes late". When you say yes, your
  messaging app opens with the message ready, and you send it there. Keys
  never sends a text by itself, and needs no permission for this.
- **Calendar events**: "add lunch with Sarah Friday at noon at the deli".
  Turning it on asks for Android's calendar permission: with it, the event is
  added to your main calendar when you say yes (an hour long unless you say
  otherwise, or the whole day); without it, your calendar app opens with the
  event filled in and you save it.
- **Directions**: "directions to Huntsville Hospital", "walk me to the
  library". Directions open in your own maps app straight away, without
  asking, because nothing happens until you start the trip there. Google Maps
  starts navigation, Waze does for driving, and other maps apps open the
  place.

**Calls, texts and events are always asked about first.** The keyboard reads
out and shows exactly what will happen, in its own words from the request
("Call Sarah Chen (+1 256 555 0100)?", "Text Sarah: “On my way”?", "Add
“Lunch with Sarah” to your calendar, Friday 26 December, 12:00?"), and it
happens only when you say yes or tap yes. A no, or no answer, does nothing.
Refusing a permission leaves the switch on; the note under it says the app
will open for you to finish instead. What is sent is in
[protocol.md](./protocol.md#phone-actions) and
[Privacy](./privacy.md#phone-actions).

## Commands on your PC

Signed in to the same VoxCtrl account here and in the VoxCtrl desktop app,
the agent you talk to on the phone can use the PC's output commands: "Hey
Carl, add buy milk to my journal" adds it to the journal on the PC, as if
you had said it at the PC (0.27.0, VoxCtrl 1.0.34).

- **Turn it on in both places.** Here, Settings → **Vox AI Agent** → **What it can
  use** → **Run commands on my PC** (shown while signed in to an account that provides the agent;
  off at first). On the PC, Settings → AI Agent → Connection → **Remote agent
  commands**, and tick the commands the agent may use under **Targets … may
  use on this computer**. Only those are offered, by name and label; what they
  run never leaves the PC.
- **Only commands go to the PC.** Dictation is typed on the phone as usual,
  and the agent answers everything else here. Each turn, the agent is offered
  the PC's commands next to the phone's own (copy to the clipboard), by the
  names they have on the PC ("PC: Journal"; from 0.27.1, not the PC's
  internal ids), and decides when one fits. All of them from 0.52.3, up to
  512, when the service takes that many; an older service gets the first 31.
- **You approve here.** The usual approval shows "PC: Journal: buy milk", the
  exact text; only a yes sends it, through the account, to the PC, which
  checks the command is still allowed, runs it, shows a "From your phone" card
  and says how it went. The agent's reply is spoken here as usual.
- **No PC connected** (switched off, asleep, VoxCtrl not running): the agent
  is told, and says "Your PC isn't connected". With several PCs signed in,
  the one most recently in touch with the service gets the command.
- The PC's commands are asked for at most every 30 seconds, and a turn goes
  ahead without them when the account server can't be reached.

## Reminders and timers

Ask the hosted VoxCtrl agent to "remind me at 5 to call mum" or to "set a 10
minute timer for the pasta". If you don't say when, it asks. It keeps these as
tasks with a due time. The phone shows a notification when one is due, with
the alarm sound, and tapping it opens the settings (0.21.0). A reminder can
repeat; ticking it on the [To-dos page](./daily.md#to-dos) moves it to its next
time (0.47.0).

- The phone fetches the list after every turn, when the keyboard or the
  settings open, and every 15 minutes. Each reminder gets its own alarm, so it
  goes off on time even when the phone is idle. A reminder set from the
  desktop app reaches the phone at the next fetch.
- **Through your VoxCtrl server** the server passes on its hosted agent's
  reminders (VoxCtrl 1.0.26). **Direct** to a hosted agent, the phone reads
  its open tasks. Hermes sets none.
- Android 13 and later asks once whether the app may show notifications.
  Without that permission reminders are fetched but not shown; turn it on in
  Android's settings for VoxCtrl Keys.
- A reminder that came due while the phone was off is shown if it is at most
  15 minutes late, otherwise not. The desktop app notifies too, so a reminder
  can show on both.

## Devices

A hosted agent with end-to-end encryption keeps what you tell it encrypted
with a data key that only your devices hold (0.38.0, VoxCtrl 1.0.55). This
phone keeps its own device key encrypted with the Android Keystore; the
service stores the data key only wrapped to each device's key.

- **The first device** of an account makes the data key.
- **A new device** shows a 12-character code under Settings → **Vox AI
  Agent** → **Devices and backup** (and in the error a question gets until then). Enter it
  on a computer or phone that already has the key: under **Approve a new
  device** on the same page here, or Settings → Account → Devices in the desktop app. Only the
  device showing that code receives the key; the request lasts 15 minutes and
  is made again when the agent is opened.
- **Recovery code.** **Make a recovery code** shows a 26-character code once.
  On a new phone with no other device at hand, **Use recovery code** there
  gives it the key, and the personality, memory and skills are read
  again with it. Making a new one replaces the old one. Only what the agent
  keeps comes back this way; the keyboard's own switches and preferences
  are kept on each phone and are not stored with the agent.

Lose every device and the recovery code, and the data can't be opened again.
Clearing the app's data or the Keystore losing its key counts as a new device.
The formats are in [protocol.md](protocol.md#sealed-transport) ("Device codes").

<a id="soulmd"></a>

## Personality

The agent's personality is a text, its soul.md, that tells it how to sound:
its tone and style, in plain words or Markdown. The hosted VoxCtrl agent keeps
one per account, so the VoxCtrl desktop app (which calls it soul.md, as the
keyboard did before 0.45.0) and the phone edit the same one, and reads it on
every turn.

Settings → **Vox AI Agent** → **What it knows about you** → **Personality**
opens with the one the agent uses now: its default ("The agent's default"
under the box) until you write your own. Edit it in the box, or tap **Open
file** to fill the box from a `.md` or text file. As soon as the box differs
from the one in use, **Save** and **Discard** appear, with "Not in use yet"
under them. Tap **Save** and the next question you ask uses it ("Saved. Your
next question to Carl uses it."). **Discard** puts the one in use back. **Use
default** empties the box, and Save then goes back to the agent's default.

It may be up to 4,000 characters (the count is under the box; Save is off
while it is longer). It cannot change the agent's name (that is **What you
call it**), its tools or its safety rules, and replies still fit being
spoken or typed into a field. With the agent behind your VoxCtrl server, the
server passes it on (VoxCtrl 1.0.23 or later); a Hermes there keeps no
soul.md, and the box shows the server's reason instead. Nothing of it is kept
on the phone.

## Memory

The hosted VoxCtrl agent keeps a memory file for you: the facts you tell it
to keep ("remember our home is Huntsville, Alabama", "my birthday is 3 May"),
one line each under headings such as Places and Important dates. It reads the
whole file with every question (agent rules v10, voxctrl-cloud PR 37), so a
saved home is where you are even when the phone's time zone names another
city, and an important date in the next week gets mentioned. Your open tasks
are its to-do list, sent with every question as before. One file per account,
so the VoxCtrl desktop app (1.0.38) shows the same one.

Settings → **Vox AI Agent** → **What it knows about you** → **Memory** shows
the file (0.31.0).
Edit it in the box; **Save memory** and **Discard** appear, with "Not in use
yet" under them. Tap **Save memory** and the next question uses it.
**Discard** puts the saved one back; **Fetch again** reads it from the agent
again, for facts it saved since. Up to 6,000 characters (the count is under
the box; Save is off while it is longer). With the agent behind your VoxCtrl
server, the server passes it on (VoxCtrl 1.0.38 or later); a Hermes there
keeps none, and the box shows the server's reason. Nothing of it is kept on
the phone.

## Skills

A skill tells the hosted VoxCtrl agent how to do something your way: a
morning summary, a shopping list, how you like a reply laid out. The agent
keeps your skills with your account, so the VoxCtrl desktop app and the phone
show the same list, and it picks the ones that fit each question.

Settings → **Vox AI Agent** → **What it knows about you** → **Skills** (0.23.0;
a dropdown from 0.23.1, the same layout as the VoxCtrl desktop app) shows how many skills you have out of
your plan's limit, and a dropdown of their names (a skill turned off reads
"(off)"). The picked skill's `SKILL.md` fills the box below, with its
description, "Turned off" or "From the gallery" above the buttons.

- The part between the `---` lines is the skill's name (lowercase letters,
  digits and dashes) and a one-line description of when to use it; the rest
  is what the agent should do.
- Once you change the text, **Save skill** and **Discard** appear and the
  dropdown is locked until you tap one, so nothing typed is lost.
- **New skill** puts a template in the box ("New skill (not saved)" in the
  dropdown); Discard goes back to the skill shown before. It is off once you
  reach your plan's limit.
- **Browse skills** (0.46.0) lists the agent's ready-made skills, with what
  each does. **Add** copies one into your own, where you can change it like
  any other; it counts toward your plan's limit. The button shows when the
  agent has some. An agent behind your VoxCtrl server has none.
- **Save skill** sends it, and the agent can use it from your next question.
  The agent checks it first and its reason is shown when it refuses one (a
  name already taken, an unknown tool, the plan's limit). An empty skill, or
  one over 16 KB (the count is under the box), is not sent. At the plan's
  limit, delete one to make room.
- **Delete skill** (0.26.0) sits under the box while nothing is changed. It
  asks first, naming the skill, then the agent forgets it and its earlier
  versions for good, on every device. A skill already deleted elsewhere
  counts as deleted. With the agent behind your VoxCtrl server, the server
  has to pass deletes on; one that can't yet says so.
- A save names the version you opened, so a skill changed from the desktop
  app in the meantime is refused ("The skill changed since you loaded it")
  instead of overwritten: tap **Fetch again**.

You can also ask the agent to learn a skill by voice. With the agent behind
your VoxCtrl server, the server passes your skills on (VoxCtrl 1.0.28 or
later); a Hermes there keeps its own and the card shows the server's reason
instead. Nothing of them is kept on the phone.

<a id="back-up-your-agent"></a>

A skill can also run by itself, at a time you pick (0.47.0): see
[Skills that run by themselves](./daily.md#skills-that-run-by-themselves).

## Backup

Settings → **Vox AI Agent** → **Devices and backup** → **Backup** (0.30.0; "Back
up your agent" in the VoxCtrl desktop app 1.0.37):

- **Export all…** asks where to save (the name is suggested as
  `<agent>-export-<date>.json`) and writes everything the hosted agent keeps
  for you to that file: soul.md, memory, skills (each one's full `SKILL.md`
  and whether it is on), to-dos, settings and past conversations. Keep it
  somewhere safe: it holds your memories and to-dos in plain text.
- **Import…** opens such a file and sends it to the agent, into this account
  or a new one, to rebuild the agent if its data is ever lost. Import only
  adds: facts and to-dos the agent already has are not doubled, a skill with
  the same name gets the file's text as a new version (the old text stays in
  its history), and soul.md and settings are replaced when the file has them.
  Conversations stay in the file but are not sent: the agent does not restore
  them. A file that is not an export is refused on the phone.
- Afterwards the card says what came back ("Imported personality, memory and
  3 new skills.") and lists anything the agent left out, with its reason (a
  skill over your plan's limit, a memory file that is full). The
  personality, skills and memory are read again.

With the agent behind your VoxCtrl server, the server passes both on (VoxCtrl
1.0.37 or later; an older one says it is too old). Files written by the
desktop app and the phone are the same, so either can read the other's. The
file is written only where you choose; nothing else is kept on the phone.

## Hosted agents

**With a setup link.** If you were given a VoxCtrl Keys setup link or QR code
(the VoxCtrl dashboard makes one for each tester and subscriber), open it on
the phone, or paste it into the pairing box or the hosted agent's address box.
Settings shows what it will set up and, after **Set up**, fills in everything
below, switches the agent on and runs Save and test. Nothing changes until you
tap Set up. The format is in
[Server Protocol](./protocol.md#setup-links).

**By hand.** Choose **A hosted agent** and enter:

| Field | |
|---|---|
| Address | The service's address. `https://` is added when no scheme is typed, and `/v1` when there is no path |
| Key | Your key for the service: a static key, or an access token such as a tester's from the VoxCtrl dashboard. Kept encrypted on the phone, like the server's API key |
| What you call it | The name you wake it with ("Hey Carl, …"), the name it answers to when asked, and the name the panel shows. Empty means **Vox**, so "Hey Vox, …" works. (Before 0.17.0 the default was **Agent**; that saved default is cleared once.) Each turn tells the agent this name. Saved as you type: the keyboard's "Hold for …" and the agent's replies use the new name at once, even with the keyboard already open |

**Save and test** first checks what can be checked on the phone (an address
and a key are there, the address is a web address, the key has no spaces),
then asks the service about itself. Under the button it shows a green
**✓ Working** with the agent's name (and "Requests are end-to-end encrypted"
when they are), or a red **✕ Not working** with one plain reason: the
address could not be reached, the key was refused (with the service's own
message), an `http://` address for a server that only speaks `https://`, a
test attestation not trusted, or the service's own error. The result is
announced to screen readers. Below it is the **usage meter**: the
plan, and this month's turns, web searches and pages read against the plan's
allowance, with the renewal date. Nothing of this is shown for the agent on a
VoxCtrl server, which has no plan.

What changes with a hosted agent:

- **Turns go straight to the service**, not through your VoxCtrl server.
  Dictation and the spoken replies still use the VoxCtrl server, so it still
  needs to be set up.
- **The conversation is the phone's own.** The keyboard and the
  phone-assistant sheet continue the same one; the desktop app has its own.
  It starts afresh after 30 minutes without a turn, on "new … conversation",
  "done with …", and when the app restarts.
- **Typing into the field works as before.** The keyboard tells the agent
  what the VoxCtrl server would have told it, in the same words.
- **Limits.** When the plan's turns are used up, the service's own message is
  shown and spoken (for example when the allowance renews). Near the limit,
  the panel shows how many turns are left under each reply, and the grace
  turns left in the conversation once it is reached.
- **End-to-end encryption.** From 0.9.0, when the service offers an
  encrypted session (VoxCtrl's hosted agent does), everything said to it,
  and the key, is sealed for the service's enclave on the phone and opened
  only there: the network and anything in front of the service see
  ciphertext. The session is set up on the first turn or settings check and
  kept while the app runs.
- **Attestation.** From 0.39.0 a production service proves with Intel TDX
  hardware what code it runs, and the phone checks that proof before it
  sends anything: Intel's signatures (with Intel's public certificates and
  revocation lists, fetched from Intel), an up-to-date platform, and a server
  build this app trusts: one published with this app version, or from 0.49.0
  one approved since on a signed public list
  ([protocol.md](protocol.md#sealed-transport), "Hardware attestation"). A
  service that fails any of it is not sent anything, and the reason is shown;
  neither the service nor GitHub, where the list is, can add a build to it. A development service proves itself only with a test proof,
  which anyone between the phone and the service could fake. So it is not
  sent anything unless **Trust a test server** is turned on in Settings →
  **Vox AI Agent** → **Connection** → **Advanced** (off by default, as in the desktop app; only for a test
  service you run). Then it shows "Test service: encrypted, not attested" on
  the panel at the start of every turn, and the settings say whoever runs it
  could still read what is said.
- **Test services without encryption.** A test service that offers no
  encrypted session shows "Test service: not end-to-end encrypted" instead.
  A service in production mode that offers none is not sent anything.
- **Local actions.** A hosted agent may ask to do something on the phone. The
  one thing it can ask for is **copy text to the clipboard**. It is asked like
  any approval (the panel shows it, it is read out, and you say yes or no),
  runs once after a yes, and the agent is told it worked. A no, or silence,
  does nothing.

The wire details are in [Server Protocol](./protocol.md#hosted-agents).

## How it works

```
 tap … tap
    │
    ▼
 POST /v1/audio/transcriptions ──▶ "Hey Carl, what's on my calendar?"
    │
    ▼  AgentCommand.parse (core) → libvoxcommands (voxctrl-commands)
 POST /v1/agent/turns ──▶ events: started, tool, delta, approval, done
    │                                    │
    │ each whole sentence                ▼
    ▼                              AgentPanel / ReplyBubble
 POST /v1/audio/speech ──▶ WAV ──▶ AudioTrack
```

- `AgentConversation` (app) owns a conversation's state: the turn in
  progress, the approval waiting, the reply window. The keyboard has one and
  the assistant sheet has one; the conversation itself is the agent's.
- `AgentBackend` (core) is where turns go: `ServerAgent` for the agent behind
  the VoxCtrl server, `HostedAgent` for a hosted one (`POST /v1/runs` and its
  event stream, with `HostedPrompt` composing what the agent is told).
- `ServerClient` (core) makes every call. The turn's answer is a stream of
  server-sent events, read line by line as they arrive.
- `Speakable` (core) cuts the reply into sentences and leaves markdown, code
  blocks and links out of what is spoken.
- `ReplyPlayer` (app) fetches speech for each sentence and plays them in
  order, asking other audio to lower itself meanwhile.
- Every request carries the keyboard's client id (`X-VoxCtrl-Client`) and
  `"source": "keys"`, so the desktop app's History can show the turn as said
  from VoxCtrl Keys.

Nothing said to the agent or by it is written to storage on the phone, and
nothing is logged. See [Privacy & Security](./privacy.md).
