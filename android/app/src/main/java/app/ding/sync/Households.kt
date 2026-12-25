package app.ding.sync

import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.util.concurrent.TimeUnit

/**
 * A household: the people who share sets, by uid, with their emails, and those of them who
 * brought a sync unlock to it (in a build where sync is a one-time purchase).
 */
data class Household(val id: String, val emails: Map<String, String>, val unlockedBy: List<String> = emptyList())

/** An invite to join [household], from [fromEmail], to [email]. */
data class Invite(val email: String, val household: String, val fromEmail: String)

/**
 * Households in Firestore (`households/{id}`), and invites to them by email
 * (`invites/{email}`). The access rules decide who may do what. Calls block.
 */
class Households(private val db: FirebaseFirestore, private val uid: String, email: String) {
    /** Invites are addressed by email in lower case. */
    private val email = email.lowercase()

    /** The households the user is in. */
    fun mine(): List<Household> = await(
        db.collection(HOUSEHOLDS).whereArrayContains("members", uid).get(Source.SERVER)
    ).documents.map { doc ->
        @Suppress("UNCHECKED_CAST")
        Household(
            doc.id,
            (doc.get("emails") as? Map<String, String>).orEmpty(),
            (doc.get("unlocked") as? List<String>).orEmpty()
        )
    }

    /** An invite waiting for the user, if there is one. */
    fun invited(): Invite? = await(db.collection(INVITES).document(email).get(Source.SERVER))
        .takeIf { it.exists() }
        ?.let { Invite(it.id, it.getString("household")!!, it.getString("fromEmail").orEmpty()) }

    /** The invite the user sent that hasn't been taken up yet, if any. */
    fun sent(): Invite? = await(db.collection(INVITES).whereEqualTo("from", uid).get(Source.SERVER))
        .documents.firstOrNull()
        ?.let { Invite(it.id, it.getString("household")!!, it.getString("fromEmail").orEmpty()) }

    /** Invites [someone] (by email) to the user's household, starting one if they have none. */
    fun invite(someone: String) {
        val household = mine().firstOrNull()?.id ?: start()
        val to = someone.trim().lowercase()
        Usage.counted(db, uid, to, 0) { tx ->
            tx.set(
                db.collection(INVITES).document(to),
                mapOf("household" to household, "from" to uid, "fromEmail" to email)
            )
        }
    }

    /**
     * Joins the household [invite] is to, and uses up the invite. A household the user
     * started and is still alone in (from inviting someone first) is left: one household each.
     */
    fun join(invite: Invite) {
        mine().filter { it.id != invite.household && it.emails.keys.all { member -> member == uid } }
            .forEach { leave(it) }
        val batch = db.batch()
        batch.update(
            db.collection(HOUSEHOLDS).document(invite.household),
            FieldPath.of("members"),
            FieldValue.arrayUnion(uid),
            FieldPath.of("emails", uid),
            email
        )
        batch.delete(db.collection(INVITES).document(invite.email))
        await(batch.commit())
    }

    /** Turns down an invite to the user, or takes back one they sent. */
    fun drop(invite: Invite) {
        await(db.collection(INVITES).document(invite.email).delete())
    }

    /** Leaves [household]. The sets shared there stay with the other person; the user's sync unlock goes with them. */
    fun leave(household: Household) {
        await(
            db.collection(HOUSEHOLDS).document(household.id).update(
                FieldPath.of("members"),
                FieldValue.arrayRemove(uid),
                FieldPath.of("emails", uid),
                FieldValue.delete(),
                FieldPath.of("unlocked"),
                FieldValue.arrayRemove(uid)
            )
        )
    }

    private fun start(): String {
        val household = db.collection(HOUSEHOLDS).document()
        Usage.counted(db, uid, household.id, 0) { tx ->
            tx.set(household, mapOf("members" to listOf(uid), "emails" to mapOf(uid to email)))
        }
        return household.id
    }

    private fun <T> await(task: com.google.android.gms.tasks.Task<T>): T = Tasks.await(task, 60, TimeUnit.SECONDS)

    companion object {
        private const val HOUSEHOLDS = "households"
        private const val INVITES = "invites"
    }
}
