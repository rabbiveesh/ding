package app.ding.sync

import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue

/**
 * A user's usage counter (`usage/{uid}`), raised in the same write as every upload. The
 * access rules hold it to the limits in `firebase/firestore.rules`: total bytes, and writes
 * per hour (counted in a window that starts again an hour after it opened).
 */
object Usage {
    private const val WINDOW_MS = 60 * 60 * 1000L

    /** The counter after uploading [bytes] more in the upload [id], given it as it is now. */
    fun raised(now: DocumentSnapshot, bytes: Long, id: String): Map<String, Any> {
        val windowStart = now.getTimestamp("windowStart")
        val inWindow = windowStart != null &&
            System.currentTimeMillis() < windowStart.toDate().time + WINDOW_MS
        return mapOf(
            "bytes" to (now.getLong("bytes") ?: 0L) + bytes,
            "last" to id,
            "windowStart" to if (inWindow) windowStart else FieldValue.serverTimestamp(),
            "writes" to if (inWindow) (now.getLong("writes") ?: 0L) + 1 else 1L
        )
    }
}
