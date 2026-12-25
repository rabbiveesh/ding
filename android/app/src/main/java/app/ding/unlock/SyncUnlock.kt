package app.ding.unlock

import android.content.Context
import app.ding.core.HouseholdUnlocks
import app.ding.core.SyncAccess
import app.ding.core.UnlockFacts
import app.ding.core.UnlockRecord
import app.ding.core.syncAccess
import app.ding.core.unlockRecords
import app.ding.sync.Household
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Firebase
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.firestore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

/**
 * The household sync unlock in Firestore: the account's own (`unlocks/{uid}`) and who has
 * brought theirs to a household (its `unlocked` members). The access rules decide who may
 * write what. Calls block.
 */
class Unlocks(private val db: FirebaseFirestore, private val uid: String) {
    /** Whether the cloud holds an unlock for the account. */
    fun recorded(): Boolean = await(db.collection(UNLOCKS).document(uid).get(Source.SERVER)).exists()

    /** Records the account's unlock, bought from [store]. */
    fun record(store: String) {
        await(db.collection(UNLOCKS).document(uid).set(mapOf("store" to store, "at" to FieldValue.serverTimestamp())))
    }

    /** Brings the account's unlock to [household], for the other person there. */
    fun bringTo(household: String) {
        await(db.collection(HOUSEHOLDS).document(household).update("unlocked", FieldValue.arrayUnion(uid)))
    }

    private fun <T> await(task: Task<T>): T = Tasks.await(task, 60, TimeUnit.SECONDS)

    private companion object {
        const val UNLOCKS = "unlocks"
        const val HOUSEHOLDS = "households"
    }
}

/** Whether [uid] syncs in this build, the core's rules over what the store and the cloud say. */
object SyncUnlock {
    /**
     * Where sync stands for [uid], in [households], once the cloud has whatever it is still
     * missing of their unlock. Blocks; throws what Firestore throws when the cloud can't be
     * reached. A store that can't be reached counts as nothing bought here.
     */
    fun access(context: Context, uid: String, households: List<Household>): SyncAccess {
        val store = UnlockStore.of(context) ?: return SyncAccess.Free
        val unlocks = Unlocks(Firebase.firestore, uid)
        val bought = try {
            runBlocking { store.bought() }
        } catch (_: UnlockStore.Unreachable) {
            false
        }
        val facts = UnlockFacts(
            uid = uid,
            boughtHere = bought,
            recorded = unlocks.recorded(),
            households = households.map { HouseholdUnlocks(it.id, it.unlockedBy) }
        )
        unlockRecords(facts).forEach { record ->
            when (record) {
                UnlockRecord.Account -> unlocks.record(store.name)
                is UnlockRecord.Household -> unlocks.bringTo(record.household)
            }
        }
        return syncAccess(UnlockStore.plan, facts)
    }
}
