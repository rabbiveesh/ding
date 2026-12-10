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
Builds are installed from a laptop over adb, signed with that laptop's debug keystore, so each
laptop that builds Ding registers its debug certificate once:

```sh
keytool -list -v -keystore ~/.android/debug.keystore -storepass android -alias androiddebugkey | grep -E 'SHA1|SHA256'
npx firebase-tools apps:list ANDROID --project ding-2cdc2          # the app id
npx firebase-tools apps:android:sha:create <appId> <sha1>  --project ding-2cdc2
npx firebase-tools apps:android:sha:create <appId> <sha256> --project ding-2cdc2
npx firebase-tools apps:sdkconfig ANDROID <appId> --project ding-2cdc2 -o android/app/google-services.json
```

Registering a SHA-1 adds an OAuth client to `google-services.json`, so fetch it again after
registering and commit it. APKs built by CI are signed with a throwaway key, so sign-in
doesn't work in them; they're for checking the build.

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
- `households/{id}`: the people sharing sets: `members` (uids, at most two) and `emails`
  (uid to email). Each person adds or removes only themselves; joining needs an invite.
- `households/{id}/bundles/{id}`: the saves of what is shared with the household (sets
  shared with it, their timers and alarms and runs), plus whose each device is. Members only.
- `invites/{email}`: an invite to join a household, by the invitee's email in lower case:
  `household`, `from` (uid), `fromEmail`. One waits per invitee; the invitee or the sender
  can delete it.
- `usage/{uid}`: what the user has uploaded, raised in the same write as every upload:
  `bytes`, `last` (the upload that last raised it), `windowStart` and `writes` (uploads in
  the current hour, counted from the window's start by the server's clock). Starting a
  household and inviting count as uploads of no bytes.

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
