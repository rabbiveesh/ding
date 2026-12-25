# Paid sync: the household sync unlock

A build can make sync a one-time purchase (requirements §6). Which way a build has sync is a
Gradle property:

| `-Pding.sync=` | Sync | Store |
| --- | --- | --- |
| `free` (default) | for anyone signed in | none |
| `try-out` | after the unlock | a stand-in that charges nothing and keeps the purchase on the phone |
| `play` | after the unlock | Google Play (Play Billing Library) |

For example, a try-out build on a connected phone:

```sh
cd android && ./gradlew installDebug -Pding.sync=try-out
```

## How it fits together

- **The rules are in the core** (`core/src/unlock.rs`): whether sync runs (`sync_access`)
  and what the cloud still lacks of the user's unlock (`unlock_records`), over what the store
  and the cloud say. The product id and the try-out price are its configuration
  (`sync_unlock_offer`).
- **The store** is `UnlockStore` (`android/.../unlock/`): `PlayUnlockStore` or
  `TryOutUnlockStore`, picked by the build.
- **The cloud** holds the account's unlock in `unlocks/{uid}` (written once, by the phone
  that bought it, with the store it came from) so every phone signed in to the account has
  it, and the members who brought theirs to a household in the household's `unlocked`
  list, so the other person has it. `firebase/firestore.rules` lets a member add only
  themselves, and only while holding an unlock of their own; leaving takes it out again.
- **Grandfathered accounts** get an `unlocks/{uid}` document written by hand with admin
  access (the Firebase console, or firebase-tools), with `store: "grandfathered"`. The app
  only asks whether the document exists, so it counts like a purchase, and through the
  household it covers the other person too. Phones can't create one: the rules accept only
  `play` and `try-out` from the app.
- Nothing on the server checks a purchase with Google (that needs a server, and so Blaze):
  see requirements §9.

## Selling on Google Play

Play only sells to an app it knows. Before a `play` build can buy anything:

1. A Google Play developer account (a one-time fee).
2. Create the app `app.ding` in Play Console and upload a build made with
   `-Pding.sync=play` to the internal testing track (Play Console only offers one-time
   products for an app whose build includes the billing library).
3. Monetize → Products → One-time products: create `household_sync` with its price, and
   activate it.
4. Settings → License testing: add the Google accounts that try it. Their purchases use test
   cards and are never charged, and a sideloaded debug build with the same application id
   can buy too.

Until then a `play` build shows that the store can't sell the unlock, and sync stays locked
(unless the account already holds an unlock in the cloud).
