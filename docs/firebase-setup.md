# Firebase setup

Ding syncs through a dedicated Firebase project. This is how it is set up, and how to set
it up again from scratch.

## The project

- **Project id:** `ding-2cdc2`.
- **Plan:** Spark (free). Never upgrade it to Blaze: with no billing account, the worst abuse
  can do is use up the free daily quota and pause sync until it resets. It can never cost
  money. Cloud Storage needs Blaze, so Ding doesn't use it (sounds go in Firestore).
- **Firestore:** the `(default)` database, in `me-west1`, in native mode.
- **Authentication:** Google sign-in enabled. Anyone can sign in; the access rules keep each
  user to their own data.
- **Android app:** `app.ding`, registered in the project. Its client config,
  `android/app/google-services.json`, is in the repository: it holds the project's public
  identifiers (no secrets) and the Google Services Gradle plugin reads it.

## Signing certificates

Google sign-in only works for builds signed with a certificate registered in the project.
Ding has its own signing key, so every build from a laptop has the same identity: a phone can
take a build from any of them, and only one certificate needs registering.

- The key lives outside the repository, e.g. `~/.config/ding/ding-signing.jks`, made once:

  ```sh
  mkdir -p ~/.config/ding && chmod 700 ~/.config/ding
  keytool -genkeypair -v -keystore ~/.config/ding/ding-signing.jks -alias ding \
    -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=Ding"
  ```

  Keep a copy somewhere safe (a password manager): a phone with Ding installed only takes
  updates signed with the same key.
- Each laptop that builds Ding points Gradle at it in `~/.gradle/gradle.properties`
  (`chmod 600`, never in the repository):

  ```properties
  ding.signing.storeFile=/home/<user>/.config/ding/ding-signing.jks
  ding.signing.storePassword=...
  ding.signing.keyAlias=ding
  ding.signing.keyPassword=...
  ```

  With all four set, debug and release builds are signed with it (`android/app/build.gradle.kts`).
  Without them (CI), builds fall back to the default debug key, and sign-in doesn't work in them.
- Its fingerprints are registered with the Firebase Android app:

  ```sh
  keytool -list -v -keystore ~/.config/ding/ding-signing.jks -alias ding | grep -E 'SHA1|SHA256'
  npx firebase-tools apps:list ANDROID --project ding-2cdc2          # the app id
  npx firebase-tools apps:android:sha:create <appId> <sha1>  --project ding-2cdc2
  npx firebase-tools apps:android:sha:create <appId> <sha256> --project ding-2cdc2
  npx firebase-tools apps:sdkconfig ANDROID <appId> --project ding-2cdc2 -o android/app/google-services.json
  ```

  Registering a SHA-1 adds an OAuth client to `google-services.json`, so fetch it again
  after registering and commit it.
- A phone with a build signed by another key (a laptop's default debug key) refuses the new
  one as an update. Keep its data first (debug builds only), then uninstall and install:

  ```sh
  adb exec-out run-as app.ding tar -C /data/user_de/0/app.ding -cf - files shared_prefs > ding-phone.tar
  adb uninstall app.ding && (cd android && ./gradlew installDebug)
  adb exec-in run-as app.ding tar -C /data/user_de/0/app.ding -xf - < ding-phone.tar
  ```

Registered today: Ding's key (SHA-1 `2B:74:91:67:CA:EE:8F:C0:DC:ED:68:C9:7A:85:21:DB:07:56:49:72`) and, for now, the first laptop's default debug key (SHA-1 `4B:E4:70:B8:17:6D:AC:BD:12:80:FE:8A:28:CA:34:13:E1:64:86:C6`). Fingerprints are public; the key and its passwords never leave the laptops that build Ding.

## Access rules

The rules live in `firebase/firestore.rules`, with tests against the Firestore emulator in
`firebase/test/` (CI runs them; locally `cd firebase && npm ci && npm test`, which needs
Java). The limits on each user (bytes uploaded in total, uploads per hour, size of one
upload) are the `limits()` block at the top of the rules.

The app's side (`FirestoreCloud`, sync end to end, and how it meets the limits) is tested
on an Android emulator against the Firebase emulators (Firestore and Auth), with the same
rules: `cd firebase && npm run test:android` (with only the emulator connected, or
`ANDROID_SERIAL` set to it; CI runs it too). The app learns no limit from anywhere: the rules
alone hold them, judged by the server's clock, and the app reacts to being refused.

After a change to the rules is merged, deploy them:

```sh
cd firebase && npx firebase-tools deploy --only firestore:rules --project ding-2cdc2
```

### What is in Firestore

- `users/{uid}/bundles/{id}`: the user's own saves, in bundles (`core/src/bundle.rs`):
  `data` (the bundle's bytes), `at` (when the cloud took it in), `by` (who sent it).
  Immutable once written.
- `users/{uid}/sounds/{hash}.{n}` and `households/{id}/sounds/{hash}.{n}`: the audio of an
  imported sound, in pieces of at most 900 KB (`data`, `hash`, `n`, `of`, `at`, `by`),
  counted against the uploader's bytes. A sound something shared rings with is stored in
  that household only; other imported sounds in the user's own space. Immutable.
- `households/{id}`: the people sharing sets: `members` (uids, at most two) and `emails`
  (uid to email). Each person adds or removes only themselves; joining needs an invite.
- `households/{id}/bundles/{id}`: the saves of what is shared with the household (sets
  shared with it, their timers and alarms and runs), plus whose each device is. Members only.
- `households/{id}/devices/{device id}`: where the household can push timers to each
  member's phone: `uid` (whose phone) and `token` (its Firebase Cloud Messaging token).
  Members read them; each person writes, replaces and removes only their own, and each
  write counts as an upload of no bytes. Written by sync when the token or the households
  change.
- `invites/{email}`: an invite to join a household, by the invitee's email in lower case:
  `household`, `from` (uid), `fromEmail`. One waits per invitee; the invitee or the sender
  can delete it.
- `usage/{uid}`: what the user has uploaded, raised in the same write as every upload:
  `bytes`, `last` (the upload that last raised it), `windowStart` and `writes` (uploads in
  the current hour, counted from the window's start by the server's clock). Starting a
  household and inviting count as uploads of no bytes.

## The relay: sending a running timer to the household

A timer sent to the household arrives as a push (Firebase Cloud Messaging). FCM can only be
sent by a server holding a service account key, and Cloud Functions need the Blaze plan, so
a small Cloudflare Worker does it (`relay/`, on Cloudflare's free plan: no card, and it can't
bill). It checks the sender's Firebase ID token with jose, reads the household and its
phones from Firestore **as the sender** (their own ID token, so the access rules decide who
is in it), and pushes the timer to the other members' phones. Its service account can only
send pushes; it never reads or writes data. Each person can send 10 timers a minute.

Once, on the laptop:

1. A service account that may only send pushes: Google Cloud console → project
   `ding-2cdc2` → IAM & Admin → Service accounts → Create (`ding-relay`), role
   **Firebase Cloud Messaging API Admin**, then Keys → Add key → JSON. Keep the file out of
   the repository.
2. `cd relay && npm ci && npx wrangler login` (a free Cloudflare account).
3. `npx wrangler secret put SERVICE_ACCOUNT < path/to/key.json`, then `npx wrangler deploy`.
   It prints the Worker's address, `https://ding-relay.<your subdomain>.workers.dev`.
4. Put that address, with `/timers` on the end, in `android/app/src/main/res/values/relay.xml`.
5. Delete the downloaded key file (Cloudflare keeps the secret).

The Firebase Cloud Messaging API must be on in the project (it is by default for new
projects: Google Cloud console → APIs & Services). The Android API key doesn't need it:
the phone only receives pushes. Tests: `cd relay && npm test`. If App Check enforcement is
ever turned on for Firestore, the relay's reads (as the sender, over REST, with no App
Check token) would be refused; it would then need to read as its own service account,
checking membership itself.

## App Check

App Check proves a request comes from the real app. On Android its real provider is Play
Integrity, which only works for apps installed from Google Play; Ding is installed over adb,
so for now:

- **Debug builds** use the debug provider. On first use, the app writes its debug token to
  the log (`adb logcat | grep DebugAppCheckProvider`); register it in the Firebase console
  under App Check → Apps → `app.ding` → Manage debug tokens.
- **Release builds** use Play Integrity, which will start working once the app is on Play.
- **Enforcement is off** for Firestore: with it on, every phone whose debug token isn't
  registered would be locked out. Until the app is on Play, abuse is held back by the access
  rules (sign-in, per-user caps and rate limits) and, at worst, by the Spark plan's free quota.
  To turn enforcement on later: register Play Integrity (it needs the app's Play signing
  certificate SHA-256), then Firebase console → App Check → APIs → Cloud Firestore → Enforce.
