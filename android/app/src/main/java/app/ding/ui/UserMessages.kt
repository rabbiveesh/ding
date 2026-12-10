package app.ding.ui

import app.ding.core.TimerBookException

/*
 * What the user is told when something goes wrong. Each error type gets one function, an
 * exhaustive `when` with no `else`: a new kind of error that has no message here doesn't
 * compile. Only these messages are shown, never an exception's own text.
 */

fun TimerBookException.userMessage(): String =
    when (this) {
        is TimerBookException.Store -> "Couldn't save on this phone. Please try again."
    }

/** The notice for saved entries this version of the app couldn't read, if there are any. */
fun unreadableSavesMessage(count: UInt): String? =
    when (count) {
        0u -> null
        1u -> "One saved item couldn't be read. Updating the app may fix this."
        else -> "$count saved items couldn't be read. Updating the app may fix this."
    }
