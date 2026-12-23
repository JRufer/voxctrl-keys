# Daily briefing, to-dos and past conversations

New in 0.47.0, for a hosted agent such as Vox AI. Each part shows once the
agent's `GET /v1/capabilities` says it offers it; an agent behind a VoxCtrl
server has none of them. The VoxCtrl desktop app (1.0.66) has the same three.

## Skills that run by themselves

A skill can run on its own, such as a briefing on weekdays at 8:00:

1. **Vox AI Agent → What it knows about you → Skills**: pick the skill, tap
   **Set a schedule**, tick the days, then pick the time.
2. Turn on **Run on this phone**, which shows once a skill has a schedule. It
   is off until you do. Turn it on on *one* device: each one that has it on
   runs the skill.

The reply comes as a notification, also with the phone locked. Tap it to open
the conversation and hear the reply.

- Each run is one of your plan's turns. A skill runs at most once an hour,
  whatever its schedule says, and never twice for the same time.
- If the phone was off or offline, the skill runs up to an hour late. After
  that it waits for its next time. A run that could not start is tried again
  every five minutes for that hour, and then a notification says why.
- Nobody is there to say yes, so anything that needs an approval is refused.
  The agent is offered no phone actions. It may read your calendar and the
  phone's status if those are on under **What it can use**, but not location:
  Android gives none to an app nobody is using.
- A run has a conversation of its own and leaves yours alone.
- A schedule set after its time has passed waits for the next one.
- A run that takes longer than two and a half minutes is left to the agent, and
  the notification opens the conversation where its reply will be.
- Changed on another device, a schedule reaches this phone at the next fetch,
  at most about 15 minutes later while the phone is in use. It is also checked
  just before each run.

The schedule is the `schedule` line in the skill's `SKILL.md`: a five-field
cron line in the phone's local time (`schedule: "0 8 * * 1-5"`). Numbers, `*`,
`-`, `/` and `,` work when written there by hand; **Set a schedule** only makes
simple ones. The agent stores the line and runs nothing itself.

## To-dos

Home → **To-dos**: the list your agent keeps, the same on all your devices,
under *Overdue*, *Today*, *Later* and *No date*. Tick one to finish it, tap it to
change or delete it, or tap **New to-do**. It is fetched when the page opens and
each time you come back to it.

One with a date and time is a [reminder](./agent.md#reminders-and-timers), and
can repeat every day, on weekdays, every week or every month. Ticking one that
repeats finishes this time only. A time can be moved but not taken away, because
the agent keeps the one it has. Timers are not listed.

## Past conversations

Home → **Past conversations**: what you said to the agent and what it answered,
on any device. **Search** looks at how each conversation starts, on the phone;
it does not search what was said later on. **Continue** makes the next thing you
say go on from there (within the 30 minutes any conversation stays open).
**Delete** removes it from the service for good.

**Keep conversations for** is how long the service keeps them, 90 days unless
you shorten it. Shortening asks first, because it deletes older messages on all
your devices.

## The code

| | |
|---|---|
| `core` `SkillSchedule.kt` | `Cron` (when a line is due, and next), `SkillSchedule` (days and a time, the line in `SKILL.md`), `SchedulePlan` (which skill runs when, each time once). The same rules as `schedule.rs` in VoxCtrl's `voxctrl-agent` |
| `core` `DailyLists.kt` | To-dos, conversations, messages and how long they are kept, as the agent sends them |
| `HostedAgent.runScheduled` | The run: its own conversation, approvals denied |
| `SkillSchedules` | The plan kept on the phone (skill ids, names, schedules and times), and one exact alarm for the next time |
| `RunSkillsService` | A foreground service of type `shortService`, started by that alarm: fetches the skills again, runs what is due, notifies. Android allows such a service about three minutes; it stops itself after two and a half |
| `TodosSection`, `HistorySection`, `SkillsSection` | The pages |
