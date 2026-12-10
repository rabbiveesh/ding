package app.ding.sync

import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue

/**
 * A user's usage counter (`usage/{uid}`), raised in the same write as every upload. The
 * access rules alone hold it to the limits (`firebase/firestore.rules`): total bytes, and
 * uploads in an hour's window, judged by the server's clock. The app knows neither number
 * nor the time: it counts the upload in the window as it is, and if the rules refuse that
 * because the window is over, it starts a new one.
 */
object Usage {
    /** The counter after uploading [bytes] more in the upload [id], counted in the current window. */
    fun inWindow(now: DocumentSnapshot, bytes: Long, id: String): Map<String, Any> {
        val windowStart = now.getTimestamp("windowStart") ?: return inNewWindow(now, bytes, id)
        return mapOf(
            "bytes" to (now.getLong("bytes") ?: 0L) + bytes,
            "last" to id,
            "windowStart" to windowStart,
            "writes" to (now.getLong("writes") ?: 0L) + 1
        )
    }

    /** The counter after uploading [bytes] more in the upload [id], as the first upload of a new window. */
    fun inNewWindow(now: DocumentSnapshot, bytes: Long, id: String): Map<String, Any> = mapOf(
        "bytes" to (now.getLong("bytes") ?: 0L) + bytes,
        "last" to id,
        "windowStart" to FieldValue.serverTimestamp(),
        "writes" to 1L
    )
}
