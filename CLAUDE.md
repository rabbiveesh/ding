# Ding

A timer and alarm app for Android. Timers and alarms live in named sets (each with its own ringtone and vibration), one-off timers start from just a number, and a household can share sets. Product requirements live in `docs/requirements.md`; read them before building anything, and update them when a decision changes.

## How work arrives

Requests come from the developer and follow normal practice: a branch and a pull request, with CI green before merge. The app is installed from a local build over adb for now; there is no store release.

## No personal names

Never put anyone's name in the repository: not in code, data, docs, tests, commit messages or UI copy. Say "the user". Anything personal (a name to greet, a goal) is user data entered in the app, never code.

## Golden rule: never reinvent wheels

Kittens die when you do that. Before writing any non-trivial utility, look for a well-maintained library that already does it and use that. Hand-rolled code is only for logic that is genuinely specific to this app (the timer, set and alarm rules).

## Do things the right way, not the short way

The short way leads to more dead kittens. Prefer the properly typed, tested, maintainable approach even when a shortcut would work today. For example, Kotlin types for the Rust core are generated from the Rust code by UniFFI, never hand-copied, and values cross the boundary as typed objects. Every error the user can see has a user-facing message, enforced by the compiler: an error reaches the app only as `DingError`, and only errors implementing `UserFacing` convert into it (`core/src/error.rs`). The app shows that message and nothing else. All other UI copy lives in Android string resources (`res/values/strings.xml`, plurals for counts), never as literals in Kotlin. CI runs the tests and lints. Vibe coding sets the pace, not the quality bar.

## Stack

- **Core logic: Rust** (`core/`), exposed to Kotlin with **UniFFI** (`uniffi-bindgen` in library mode, run by Gradle). Pure functions over data: timers, sets, alarms, recents, run history, and suggestions. No I/O, so it can be lifted into a backend or another app.
- **Data is an immutable append-only log folded by reducers.** Nothing stored is ever rewritten: every edit is a new change record, and current state is a pure fold over the log in the Rust core. The shared `change-graph` crate (rabbiveesh/change-graph, pinned to a git rev until it is on crates.io) handles ordering by what each device had seen, tombstones and conflict detection over any type implementing `Record`. A new kind of data is a new `Record` and field list, not new sync code. Same-field edits made concurrently on two devices are conflicts the user settles, never silently dropped.
- **Storage boundary: `ChangeStore`**, a trait defined in Rust and implemented in Kotlin, shaped like an unstorage driver (keys and opaque values). Rust encodes each save (the changes made together) as one entry under its kind's prefix (`changes:` for saved timers, `sets:` for sets, `alarms:` for alarms, `alarms-here:` for this phone's own alarm state (whether it rings here, what has rung: never synced), `runs:` for run history, `recents:` for answers to "Save this timer?", `sounds:` for imported sounds' names, `devices:` for whose each device is, then the save's first change id; imported sounds' audio is one entry each under `audio:<hash>`), with its format version, so a save is stored whole or not at all, and decides what to store; Kotlin only keeps bytes. On the phone it is `FileChangeStore` (one file per key), in device-protected storage so timers and alarms ring after a reboot before the first unlock; the components that ring are direct-boot aware.
- **Cloud boundary: `Cloud`**, a second trait defined in Rust (`core/src/cloud.rs`) and implemented in Kotlin over Firestore (`FirestoreCloud`). It only moves bundles of stored entries (`core/src/bundle.rs`) to and from a space (a user's own, or a household's), read on from a cursor, since reading the cloud costs quota per document. What goes to which space, and what each space already holds, is decided in Rust (`core/src/sync.rs`); sync copies entries between `ChangeStore` and `Cloud` unchanged, and the books take them in with `reload`. `syncs()` in `core/src/stored.rs` says which kinds sync; `alarms-here:` and sync's own `synced:` state never leave the phone. Audio goes as pieces under 1 MB (`add_piece`/`pieces`), stored once per space and checked against its hash on arrival. Which space gets what is `core/src/routes.rs`; who sees what is `core/src/sharing.rs`.
- **App: Kotlin + Jetpack Compose** (`android/`), only for what must be native: UI, exact timers and alarms (`AlarmManager.setAlarmClock`), the full-screen alert, the foreground service, the Glance widget, ringing (Media3 ExoPlayer, which plays clips) and sound import (Media3 Transformer, to Opus).
- **Sync: Firebase on the free Spark plan, never Blaze.** Google sign-in, Cloud Firestore through the Firebase Android SDK. No Cloud Storage: sounds are compressed (Opus) and sliced into Firestore documents, addressed by their hash. Access rules give each user their own data and their households'; a per-user byte cap and a write rate limit protect the shared free quota. Sync is debounced: edits are stored on the phone at once and pushed when the app is backgrounded or after a quiet period; pulls happen on start and on return to the foreground.
- **Relay: a Cloudflare Worker** (`relay/`, TypeScript, free plan) sends the one kind of push Ding has, a running timer sent to the household, since FCM needs a server and Cloud Functions need Blaze. It checks the sender with jose, reads the household as the sender, and knows nothing of timers: the message is the core's (`core/src/sent_timers.rs`).
- **AI (Claude API): keep it to a minimum**, since every call costs money.

## Checks before every push

```sh
cd core && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test
cd android && ./gradlew ktlintCheck lint testDebugUnitTest assembleDebug
cd relay && npm ci && npm run check && npm test   # the push relay
cd firebase && npm ci && npm test   # the Firestore access rules, against the emulator (needs Java)
cd firebase && npm run test:android # the app's cloud code and screens on an Android emulator (ANDROID_SERIAL=emulator-5554 if a phone is connected too)
```

Firebase setup, signing certificates, deploying the rules and App Check: `docs/firebase-setup.md`.

The Android build needs the Android SDK and NDK (version in `android/app/build.gradle.kts`), `cargo-ndk`, and the `aarch64-linux-android` Rust target. Install on a connected phone with `cd android && ./gradlew installDebug`. To try a build on an x86_64 emulator, add `-Pding.abis=arm64-v8a,x86_64` (and the `x86_64-linux-android` Rust target).

## Product principles

From `docs/requirements.md`, which wins where they differ.

- Typing a number starts a timer. Naming and saving are optional, suggested, never forced.
- An alarm or timer never goes silent: if its sound isn't available, it rings with a default tone.
- Big, clear views; one obvious thing to do on each screen.

## Assume you're wrong

When you confidently assume you're right, you kill kittens. Assume you're wrong about the requirements, about how the user interacts with the app, and about the data model. Shape the code so that being wrong has the smallest possible blast radius. A simple change that turns into a big one also kills kittens. In practice:

- Keep modules small, with narrow interfaces, so one wrong idea is fixed in one place.
- Version stored data and migrate it explicitly (each stored change carries its format version; `core/src/stored.rs`), because the data model will change. Never break data already saved.
- Keep the app's UI decoupled from the timer rules and from storage.
- Prefer configuration and data over hard-coded behaviour.
- Don't embed things in the wrong place. Timer, set and alarm rules live in the Rust core, never in Kotlin. Persistence goes only through `ChangeStore`. Putting something where it's convenient instead of where it belongs is a shortcut, and shortcuts kill kittens.

## Abstractions follow the data, and compose cleanly

Abstractions that aren't about the data make programming harder, not easier, and they kill kittens. So do things that don't compose cleanly. Name and shape modules after the domain data (timers, sets, alarms, runs, sounds), not after generic machinery. Prefer small pure functions that take data and return data, and combine them, over frameworks, managers, wrappers or class hierarchies. If a piece can't be reused without dragging its surroundings along, it's shaped wrong.

Interfaces must not lie. A name, type or function must do exactly what it claims, no more and no less. Jumping through interfaces that pretend to be something they aren't is the worst kitten killer of all.

## Tests express intent

Test names say what the user would notice ("a saved timer is still there after reopening the app"), not which function was called.

## Kitten death toll

Finish every piece of work for the developer (each PR, each reply that reports finished work) with a **kitten death toll**: an honest count of the shortcuts taken and wheels reinvented, with each one named, why it happened, and what would fix it. Zero is the goal. Never round down. Shortcuts the developer has explicitly accepted are laid to rest in `docs/kitten-graveyard.md` and not counted again; add one there only when the developer accepts it.
