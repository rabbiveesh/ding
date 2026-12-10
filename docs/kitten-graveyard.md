# Kitten graveyard

Shortcuts the developer has looked at and accepted on purpose. Each one is laid to rest here
with why it was accepted, so it isn't counted again in every kitten death toll and isn't
"fixed" by accident. If the reason stops holding, dig it up: move it back into the next
toll and fix it.

## Error messages are English text from the Rust core

- **Since:** the first skeleton (PR #1).
- **The shortcut:** `UserFacing::user_message()` returns English text, and the app shows it as
  it is, so error messages can't be translated.
- **Why it's accepted:** the alternative is sending error codes from Rust and looking up the
  wording in the app, which brings back a per-error dispatch in Kotlin. Keeping each error's
  wording next to the error, enforced by the compiler, is worth more than translation for an
  app that isn't translated.
- **Dig it up when:** the app needs a second language.
