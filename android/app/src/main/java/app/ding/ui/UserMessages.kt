package app.ding.ui

import app.ding.core.DingException

/*
 * What the user is told. Errors carry their user-facing message from the Rust core, where
 * every error must implement `UserFacing` to reach the app at all; the app shows only that.
 */

/** Always set: the core builds every DingException from a user-facing message. */
val DingException.userMessage: String
    get() = checkNotNull(message)

/** The notice for saved entries this version of the app couldn't read, if there are any. */
fun unreadableSavesMessage(count: UInt): String? =
    when (count) {
        0u -> null
        1u -> "One saved item couldn't be read. Updating the app may fix this."
        else -> "$count saved items couldn't be read. Updating the app may fix this."
    }
