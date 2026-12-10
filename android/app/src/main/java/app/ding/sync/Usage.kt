package app.ding.sync

import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Transaction
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * A user's usage counter (`usage/{uid}`), raised in the same write as every upload. The
 * access rules alone hold it to the limits (`firebase/firestore.rules`): total bytes, and
 * uploads in an hour's window, judged by the server's clock. The app knows neither number
 * nor the time: it counts the upload in the window as it is, and if the rules refuse that
 * because the window is over, it starts a new one.
 */
object Usage {
    private const val TIMEOUT_SECS = 60L

    /**
     * Makes [write] (named [id]) in one transaction with the raise of the user's counter by
     * [bytes]: in the current window, or, if the rules refuse that, once more as the first
     * of a new window. Blocks; throws what Firestore throws (refused again: over a limit).
     */
    fun counted(db: FirebaseFirestore, uid: String, id: String, bytes: Long, write: (Transaction) -> Unit) {
        val usage = db.collection("usage").document(uid)
        val attempt = { counter: (DocumentSnapshot, Long, String) -> Map<String, Any> ->
            Tasks.await(
                db.runTransaction { tx ->
                    tx.set(usage, counter(tx.get(usage), bytes, id))
                    write(tx)
                },
                TIMEOUT_SECS,
                TimeUnit.SECONDS
            )
        }
        try {
            attempt(::inWindow)
        } catch (e: ExecutionException) {
            val refused =
                (e.cause as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
            if (!refused) throw e
            attempt(::inNewWindow)
        }
    }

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
