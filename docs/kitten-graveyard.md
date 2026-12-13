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

## The fade at a scrolling dialog's edge is drawn by hand

- **Since:** keyboard-safe dialogs (PR #20).
- **The shortcut:** `Modifier.fadedEdges` in `android/app/src/main/java/app/ding/ui/Dialogs.kt`
  draws a gradient over a scrolling column's top or bottom edge when there is more beyond it,
  in about 15 lines, instead of using a library.
- **Why it's accepted:** Compose has no fading edge of its own, and the libraries that add one
  are small, single-maintainer projects. A new dependency for 15 lines of drawing costs more
  than it saves.
- **Dig it up when:** fades are needed in more places or in more kinds (sideways, lazy lists),
  or Compose gains a built-in fading edge.
