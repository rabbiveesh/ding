# Ding

A timer and alarm app for Android: sets of timers and alarms with their own sounds, one-off timers from just a number, and sets shared within a household.

- `core/`: the rules, in Rust (timers, sets, alarms, the change log), exposed to Kotlin with UniFFI.
- `android/`: the app, in Kotlin and Jetpack Compose.
- `docs/requirements.md`: what the app should do.

Build and install on a connected phone:

```sh
cd android && ./gradlew installDebug
```

This needs the Android SDK and NDK, `cargo-ndk`, and `rustup target add aarch64-linux-android`.
