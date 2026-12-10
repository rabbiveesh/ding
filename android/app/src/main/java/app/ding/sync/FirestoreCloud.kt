package app.ding.sync

import app.ding.core.BundlePage
import app.ding.core.Cloud
import app.ding.core.CloudBundle
import app.ding.core.CloudException
import app.ding.core.Space
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The cloud in Firestore. Each space's bundles are documents under it
 * (`users/{uid}/bundles`, `households/{id}/bundles`), read in the order the cloud took
 * them in. Every bundle raises the sender's usage counter (`usage/{uid}`) in the same
 * write, which the access rules (`firebase/firestore.rules`) check against the limits.
 * Calls block: sync runs on a background worker.
 */
class FirestoreCloud(private val db: FirebaseFirestore, private val uid: String) : Cloud {
    override fun addBundle(space: Space, id: String, bundle: ByteArray) = guarded {
        val document = bundlesOf(space).document(id)
        Usage.counted(db, uid, id, bundle.size.toLong()) { tx ->
            tx.set(document, mapOf("data" to Blob.fromBytes(bundle), "at" to FieldValue.serverTimestamp(), "by" to uid))
        }
    }

    override fun bundlesAfter(space: Space, cursor: String?): BundlePage = guarded {
        var query: Query = bundlesOf(space).orderBy("at").orderBy(FieldPath.documentId()).limit(PAGE.toLong())
        Cursor.parse(cursor)?.let { query = query.startAfter(it.at, it.id) }
        val documents = await(query.get(Source.SERVER)).documents
        BundlePage(
            bundles = documents.map { document ->
                CloudBundle(
                    bytes = document.getBlob("data")?.toBytes() ?: ByteArray(0),
                    cursor = Cursor(document.getTimestamp("at")!!, document.id).toString()
                )
            },
            more = documents.size == PAGE
        )
    }

    override fun addPiece(space: Space, hash: String, index: UInt, count: UInt, piece: ByteArray) = guarded {
        val id = "$hash.$index"
        val document = spaceOf(space).collection(SOUNDS).document(id)
        Usage.counted(db, uid, id, piece.size.toLong()) { tx ->
            tx.set(
                document,
                mapOf(
                    "data" to Blob.fromBytes(piece),
                    "hash" to hash,
                    "n" to index.toLong(),
                    "of" to count.toLong(),
                    "at" to FieldValue.serverTimestamp(),
                    "by" to uid
                )
            )
        }
    }

    override fun pieces(space: Space, hash: String): List<ByteArray>? = guarded {
        val sounds = spaceOf(space).collection(SOUNDS)
        val first = await(sounds.document("$hash.0").get(Source.SERVER)).takeIf { it.exists() } ?: return@guarded null
        val count = first.getLong("of") ?: return@guarded null
        val rest = (1 until count).map { n -> await(sounds.document("$hash.$n").get(Source.SERVER)) }
        (listOf(first) + rest).map { it.getBlob("data")?.toBytes() ?: return@guarded null }
    }

    private fun spaceOf(space: Space): DocumentReference = when (space) {
        is Space.User -> db.collection("users").document(space.uid)
        is Space.Household -> db.collection("households").document(space.id)
    }

    private fun bundlesOf(space: Space): CollectionReference = spaceOf(space).collection(BUNDLES)

    /** Where a pull got to: the last bundle's time and id, as one string the core keeps. */
    private data class Cursor(val at: Timestamp, val id: String) {
        override fun toString() = "${at.seconds}.${at.nanoseconds}/$id"

        companion object {
            fun parse(text: String?): Cursor? {
                val (time, id) = text?.split("/", limit = 2)?.takeIf { it.size == 2 } ?: return null
                val (seconds, nanos) = time.split(".").takeIf { it.size == 2 } ?: return null
                return Cursor(Timestamp(seconds.toLong(), nanos.toInt()), id)
            }
        }
    }

    private fun <T> await(task: Task<T>): T = Tasks.await(task, TIMEOUT_SECS, TimeUnit.SECONDS)

    private fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: TimeoutException) {
        throw CloudException.Offline(e.message ?: "timed out")
    } catch (e: ExecutionException) {
        throw cloudError(e.cause ?: e)
    } catch (e: FirebaseFirestoreException) {
        throw cloudError(e)
    }

    private fun cloudError(e: Throwable): CloudException {
        val reason = e.message ?: e.javaClass.simpleName
        return when ((e as? FirebaseFirestoreException)?.code) {
            Code.UNAVAILABLE, Code.DEADLINE_EXCEEDED -> CloudException.Offline(reason)
            Code.PERMISSION_DENIED, Code.UNAUTHENTICATED, Code.RESOURCE_EXHAUSTED -> CloudException.Refused(reason)
            else -> CloudException.Failed(reason)
        }
    }

    private companion object {
        const val BUNDLES = "bundles"
        const val SOUNDS = "sounds"
        const val PAGE = 20
        const val TIMEOUT_SECS = 60L
    }
}
