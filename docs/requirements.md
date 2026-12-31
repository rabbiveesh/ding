# Ding: requirements

Android only. Timers and alarms. No stopwatch, no Wear OS.

## 1. Timers, alarms and sets

- A **timer** has a name, a duration, an optional ringtone, and an optional repeat.
- An **alarm** rings at a time of day, optionally repeating on chosen weekdays. Alarms belong to sets just like timers.
- A **set** is a named group of timers and alarms with its own default ringtone and vibration pattern (e.g. "Baking", "Workout", "Mornings"). A timer or alarm inherits its set's ringtone but can override it.
- Several timers run at once. Each rings with its own sound and shows its own name.
- A set's timers can run as a **series** ("Run all in order" in the open set): the first starts at once and each of the rest starts when the one before it ends, so it is counting down while the step before rings. Time added to a step moves the rest along; stopping a step early starts the next one right away; "Call off the rest" cancels the steps not yet started. Steps run in the set's order, which the user sets by dragging a timer's handle in the open set; the order is saved and syncs. Until a set is arranged, and for a timer just added or moved in from another set (which goes to the end), timers sort by name, numbers by value ("2 Rise" before "10 Bake"). The Now tab shows the steps up next and when each starts.
- Time can be added to or taken off a running timer (e.g. +1 min). On a timer that is already ringing, +1 min rings again a minute from now.
- A running timer shows a live countdown in a notification, with +1 min and Stop, and keeps running (and ringing on time) after the phone restarts. While a timer runs, Ding's bell is in the status bar (the notification is silent, but not low importance, which would hide the icon). From Android 16 it is a Live Update: a chip at the top with the bell and the time left, like the clock app's timer (paused, the frozen time). Every Ding notification's small icon is the bell.
- **Alarms ring only where someone opts in.** Opting in is per device and stays on that device: the device that creates an alarm is opted in; other devices (including the other person's phone, for an alarm in a shared set) see the alarm with a "ring on this phone" switch.
- An alarm with no weekdays rings once: on the day it was given, if it was given one ("tomorrow", "next Friday", "24 December"), otherwise at the first time of day after it was set (or its time or days last changed, or it was switched on for this phone). Making it repeat drops its day. It keeps its local time across clock changes; a time skipped by a clock change rings just after the gap. It follows the phone's time zone.
- A ringing alarm rings until dismissed or snoozed. Snooze is 10 minutes. An alarm missed by more than 30 minutes while the phone was off is skipped when it starts, not rung late. Dismiss, snooze and "ring on this phone" are this phone's own, never synced.
- **Skip once.** A repeating alarm can skip just its next ring: it stays on and rings as usual after. Tapping again undoes it. Skipping is the user's decision about the alarm itself, so unlike dismiss and snooze it is part of the alarm and syncs: every phone that rings the alarm skips that ring. It is kept as the local day skipped, so it means the same on every phone and stops mattering once that day is past; changing the alarm's time or days drops it. An alarm that rings once has nothing to skip (it is switched off instead), so it offers no "Skip once". A skipped alarm shows greyed with "Skipped <day> · rings next <day>". "Skip once" is one tap wherever an alarm shows: on its row in the Sets tab (next to its "ring on this phone" switch), on the "Upcoming alarm" notification, and on the alarms widget.
- **Upcoming alarm notification.** Two hours before the next alarm rings on a phone, a quiet notification says so, with "Skip once" (for a repeating alarm) and "Open". It shows as soon as an alarm is within those two hours, however it got there: set or switched on late, unskipped, synced in from another phone, or after a reboot or clock change. It goes away when that alarm is skipped, changed or rings. One the user swipes away stays away for that ring (remembered on this phone only, never synced); the next ring gets its own.

## 2. Quick start and one-offs

- Typing a number starts a one-off timer immediately. No naming, no saving. This is the default path. The number is minutes, typed on the app's own number pad; a name can be added too ("+ name"), and is optional. One row of one-tap starts sits at the top of the Now tab: the recents first (name and length), then the usual durations (the widget's quick-start durations, §4) that no recent already starts, so nothing shows twice; it scrolls sideways. The typed minutes are a field (the big number, reading "0 min" with an input's border); the keys and Start fold away under it so running timers and suggestions have the room, and tapping the field slides them up, unless there is nothing else on the Now tab, when they stay up. They fold again after starting a timer, or on back. The "Keep it in a set?" card is dismissed with an X in its corner, and its sets sit in one row that scrolls sideways.
- **Alarms on the pad.** A Timer / Alarm switch sits above the typed field; switching keeps what was typed (730 minutes reads 7:30, and back), dropping only what the other mode can't take (a timer's leading zeros, digits past its three). A timer takes three digits; typing a fourth that makes a time of day (1, 2, 3, 0) switches to Alarm mode with all four (12:30). A fourth that makes no time (2, 5, 9, 0) isn't taken. What typing does on the pad is the core's (`core/src/pad.rs`). In Alarm mode the digits are a time of day: 7, 3, 0 reads 7:30 (one or two digits are an hour, up to four digits). Instead of one Start button there are two side by side, one for each half of the day: the sooner first and filled, the other outlined. Each leads with its day in big type ("Tonight", "Tomorrow", "This morning", "Today") and the time small under it, because picking the wrong half of the day is the easy mistake. An hour from 1 to 12 always gives both, on any phone (typing 7:30 can mean the evening even where clocks read 19:30); only a time that can only be one (19:30, 0:30) gives one button. Times are written as the phone is set, 12- or 24-hour ("7:30 PM" or "19:30"), whatever its language would pick. Which times the digits can mean, and which is sooner, are the core's (`core/src/alarm_times.rs`). The alarms widget's "+ Alarm" opens the pad in Alarm mode.
- In Alarm mode, before a time is typed, the times this phone set alarms for most often in the last 60 days (up to four, by time of day) are one-tap picks: a tap sets a one-time alarm at that time, as if typed. Every alarm set counts, including one-time alarms that deleted themselves after ringing (their times stay in the alarm log). Only this phone's own alarms teach it, so a household member's times never show up.
- "+ name" names an alarm on the pad before it is set, as it does a timer. Setting one shows an "Alarm set" card on Now (its time, its name, "Name it" or "Rename", "Tonight, once, in 4 hr, 30 min", Undo), with "Repeat it?" (Weekdays, Every day, Sun–Thu) and "Keep it in a set?" (each set, No set); the X closes it.
- **A one-time alarm in no set deletes itself once it has rung** (dismissed, or missed while the phone was off): it was only ever for that time. Its time stays in the alarm log, since a delete is a tombstone, not an erasure. One kept in a set stays there, and its "ring on this phone" switch shows off once it has rung (it stays on while ringing). Switching it back on, or changing its time or days, sets it afresh: it rings at the next time of day after that. If it was given a day that has passed, switching it on drops that day, since the day is past for every phone.
- **Say it.** A mic button next to the pad's typed field opens a "Say it" screen that starts listening at once with the phone's own speech recognition (no AI calls, nothing paid), with a field to type instead. The sentence is read in the core (`core/src/say_it.rs`): a length of time is a timer ("pasta 9 minutes"), "in" and a length is an alarm that long from now ("in 20 min"), and a time of day is an alarm ("wake 6:45 weekdays", "every day 6", "tomorrow 7am"). Times and dates are read by the `interim` library and lengths by jiff's friendly format; Ding's own part is the glue: repeating days ("weekdays", "every day", "Sun to Thu", "mondays"), a set named in the sentence, and the rest as the name. A bare hour is the morning for an alarm that repeats (or one said with "wake"/"morning"), the evening with "tonight"/"evening", and otherwise the sooner. A day said once ("tomorrow", "friday", "next friday", "december 24") makes an alarm that rings once on that day; "every friday" or "fridays" repeats. The days piece then reads "Tomorrow", "Fri" or "Thu 24 Dec" instead of "Once". Words that only say when (tomorrow, at, a.m./p.m., o'clock) are never part of the name. What was understood shows as pieces to tap and change (time, days, name and set; or length and name), then "Set alarm" or "Start".
- One-offs appear as recents, in the one-tap row at the top of Now.
- After a one-off finishes, show a chip: "Save this timer?" (suggest, never auto-save).
- Recents expire automatically after about 7 days.
- If the same name + duration is run 3 or more times, the save suggestion becomes more prominent and the entry is exempt from expiry until the suggestion is answered.
- A recent is one name + duration; tapping it runs it again. The suggestion shows only after a run that reached its end (not one stopped early). It offers each set by name (and "No set"): picking one names it if it had no name, makes it a saved timer in that set and takes it out of the recents; the X hides the suggestion and lets the entry expire as usual. A one-off with the same name and duration as a saved timer is not listed as a recent.
- Saved timers are never auto-pruned. Pinned timers show on the widget.

- **Pause.** A running timer can be paused and resumed: Pause (Resume while paused) on its card on Now, on its notification, on the timers widget's strip (next to +1 and Stop, all the same width) and on its row in Sets (the play button becomes pause while it runs). While paused, its time doesn't count down, it shows its frozen time and "Paused", and it never rings; the phone's exact alarm moves to the next timer or alarm still counting. Resuming carries on from what was left. In a series, the steps after a paused step wait for it. Time added while paused counts from what was left. A ringing timer, or a step not yet started, can't be paused. Run history keeps how long each run was paused in all (it counts toward neither its planned nor its added time, so a paused run that rang still "finished"). Pausing is the phone's own, like running (runs only go on the phone that started them).

## 3. Ringing

- Full-screen, loud, persistent until dismissed. This includes right after a reboot, before the phone is first unlocked.
- Vibration, with a per-set pattern or none.
- Ringtones: device ringtones, bundled sounds, and imported sounds (§7).
- A new set rings with the phone's alarm sound and the standard vibration until changed. Vibration patterns: standard, short pulses, long, heartbeat, none. A timer can pick its own sound; its vibration is always its set's. One-offs and timers in no set ring with the phone's alarm sound.
- Bundled sounds (chime, bell, beeps) are generated from formulas by `android/sounds/make-sounds.sh`, so they carry no third-party rights.
- Deleting a set keeps its timers, in no set.

## 4. Widgets

Two home screen widgets in the app's kitchen-dial look (dark card, amber accent, big monospace numbers, each set in its colour), not the wallpaper's colours. Their corners are the launcher's own (Android 12 on rounds every widget): the card takes the system's widget radius, content is inset far enough that the curve never cuts a key, and keys take the matching inner radius so their corners run parallel to the card's. Before Android 12, square-ish corners. Fixed layouts, no scrolling lists. What each shows is decided in the core (`core/src/widget.rs`) and read fresh every time it is drawn; every change redraws both, and a widget button waits until the widgets have redrawn before it lets the app sleep, so a tap always shows.

- **Timers widget** (4×1, down to 2×1). Idle: a row of one-tap keys, the pinned timers (or, with none pinned, the most recently used) and then quick-start durations learned from history, each with its number big and its name (or "min") small under it, and last an amber "+" that opens the app on Now with the pad open in Timer mode, to type one (from Alarm mode too: what was typed is kept as when switching). While one timer runs: its set's colour, its name, a big amber countdown, +1 and Stop. Two or more: just their countdowns side by side in their sets' colours; a tap opens Now. A timer ringing: the whole widget solid amber, "TIME'S UP" with +1 and Dismiss. The action keys on a strip (+1, Stop, Dismiss, and the idle "+") are all the same width, whatever their labels. At 2×1: one key and "+", or one countdown.
- **Alarms widget** (4×2, down to 2×2). The next alarm to ring on this phone, its time huge, with "Tomorrow · Sun–Thu · in 9 h" under it; "Skip once" and "+ Alarm" (which opens the app to make one); and "then 8:00 Sat" for the ring after. A skipped next ring shows greyed, "Skipped Sun · rings next Mon", with "Undo skip". Days in a row read as a run, wrapping round the week ("Sun–Thu"). "in 45 min" counts minutes under an hour and hours (to the nearest) from an hour on; the widget redraws itself the moment that would read differently, or at midnight when "Tomorrow" becomes "Today" (the core says when; only while an alarms widget is on the home screen, and not in deep sleep).
- The first widget's place on the home screen becomes the timers widget.
- Up to 6 saved timers show. Quick-start durations are the 4 run most often in the last 30 days (more recent first among equals), topped up with 1, 3, 5 and 10 minutes, shortest first. Pinning is a switch in the timer's editor, and is part of the timer (it syncs).

## 5. Run history

- Every run records: start time, planned duration, outcome (finished / cancelled early / extended), time added. The outcome follows from when it was stopped: before its end is cancelled early; at or after its end is finished, or extended if time was added.
- Time of day and weekday are first-class fields. They feed later suggestions (e.g. offering "eggs, 7 min" at breakfast).
- History syncs, so suggestions use both people's runs on shared timers.

## 6. Sync and sharing

- Saved timers, alarms, sets, recents and run history sync across the user's devices.
- Edits are stored on the phone immediately. Pushing to the cloud is debounced: it happens when the app goes to the background or after a quiet period (about 30 s, configurable), as one batch, by a background job that waits for a network. Pulling happens on app start and on return to the foreground.
- A household is shared with a second person, invited by email (the email of their Google account, on the Sync screen). Sets are private by default and can be shared (a switch in the set's editor). Either person can stop sharing, which leaves the household.
- Sets can move between private and shared in either direction. Moving to shared: the other person sees it appear. Moving to private: it disappears from their view; their run history is kept.
- A set of the user's still shared with a household they are no longer in (for example one they started alone before joining someone else's) moves to the household they are in, or back to private.
- No push notifications. A subtle badge marks new or changed content from the other person and auto-dismisses once seen: a "New" mark on the timer, set or alarm when its screen is opened (the mark stays until the screen is next opened), and a dot on the Sets tab while something there is new.
- A timer or alarm moved out of a shared set by one person becomes theirs and leaves the other's view, like a set taken back to private.
- Running timers are local only (not shared live): a run started on another phone shows up there as history once it syncs, and never rings here.
- Sync is optional: signing in with Google (on the Sync screen) turns it on, signing out turns it off, and the phone keeps everything either way.

## 7. Custom sounds

- Pick a sound, import it into the app, and it syncs with its set.
- Sounds are compressed (Opus) and stored in Firestore, sliced into documents under the 1 MB document limit, addressed by the hash of their content, so the same sound is never uploaded twice.
- A **clip** is a section of a sound (start and end). One song can be sliced into different clips for different alarms in a set without storing it again.
- If a sound hasn't downloaded yet on a device, ring with a default tone. Never go silent.
- Every sound rings the same on every phone a set reaches; a sound that only one phone has can't be saved at all. A ringtone picked from the phone ("Sound from phone") is imported the same way, keeping its name; one Ding can't read can't be chosen (the picker says so). The phone's own alarm sound is the one sound that is each phone's own, on purpose. Ringtones saved before this (as a link to a file on one phone) ring as the phone's alarm sound.
- Importing: "Import a sound…" in the sound picker takes any audio file the phone can read, cut at 10 minutes, compressed to mono Opus at 32 kbps and 24 kHz (about 2.4 MB for 10 minutes). It is named after the file. Compressing runs in the background: the part to ring is chosen straight away, tried from the file itself, and the clip is kept once compressing is done (with how far along it is shown until then). Picking it (or one of "Your sounds") asks which part should ring: a start and end, with Play to try it. Each timer, alarm or set can use its own clip of the same sound.

## 8. Shared edits and conflicts

Every edit is a change in an append-only log (change-graph), so offline edits merge on sync:

- Edits to different fields of the same timer, alarm or set simply combine.
- When both people change the same field without having seen each other's change, it's a conflict: the newest value shows straight away, with a small "two versions" marker so the user can pick.
- Deleting something the other person was still editing is flagged, and the user decides whether it stays deleted.

## 9. Backend and cost

- A dedicated Firebase project on the free **Spark plan**. Never Blaze: with no billing account, abuse can at worst use up the free daily quota and pause sync until it resets; it can never cost money. Timers and alarms keep working without sync.
- No Cloud Storage (it needs Blaze); sounds live in Firestore (§7).
- Anyone can sign in with Google (no allowlist). Access rules give each user only their own data and the households they belong to.
- Protecting the shared free quota: App Check; a per-user byte cap on uploads, enforced in the access rules by a usage counter that each upload must raise in the same write (the cap is configuration); a per-user write rate limit in the rules.
- A paid tier (e.g. bigger upload caps) only if real outside users appear: it would need Play billing and a server, which means Blaze.

## 10. Distribution

- For now, a local build installed over adb (USB or wireless debugging). No store release.

## 11. Look and navigation

- Two tabs: **Now** (the one-tap row, running timers, save suggestions, the number pad) and **Sets**. Starting a timer (or a set in order) from Sets says so at the foot of the screen, with "Show" to jump to Now, and the timer's row says it is running, with the time left (or "Up next" while it waits its turn). Sync is behind the account button on Now.
- Sets are accordions: tapping a set opens it in place, showing its alarms and timers together, each timer with a play button and each alarm with its "ring on this phone" switch. Tapping a timer or alarm edits it. "+ Timer" and "+ Alarm" inside a set make a new one in that set; "Edit set" changes its name, sound, vibration and sharing. Things in no set (or whose set was deleted) are under "No set", shown only when there are some.
- The look is the "kitchen dial": dark, one amber accent, huge monospace numbers, square-ish corners. No text is ever cut off: Material's own components get text at Material's sizes, the huge numbers shrink to fit their width rather than wrap or clip, rows of chips scroll sideways, and dialogs scroll; a test checks every screen with the phone's font size at Large on a narrow phone. Each set has its own colour, the same on every phone. The fonts (Space Grotesk, JetBrains Mono, both SIL Open Font License) are bundled, so the ring screen looks right before the first unlock.
- Buttons have the kitchen-dial shape (6dp corners), never Material's rounded pills. Every full screen keeps what can be tapped clear of the status and navigation bars (and the keyboard); a test checks each one.

## Non-goals

Stopwatch, Wear OS, live shared running timers.
