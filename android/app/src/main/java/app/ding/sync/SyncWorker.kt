package app.ding.sync

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.ding.DingApp
import app.ding.OpenedBooks
import app.ding.R
import app.ding.core.DingException
import app.ding.core.Space
import app.ding.core.SyncAccess
import app.ding.core.SyncPlan
import app.ding.data.ViewerCache
import app.ding.ui.userMessage
import app.ding.unlock.SyncUnlock
import app.ding.unlock.UnlockStore
import com.google.firebase.Firebase
import com.google.firebase.firestore.firestore
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException

/** The households [uid] was last known to be in, while the cloud can't be asked. */
private fun lastKnownHouseholds(context: Context, uid: String) =
    ViewerCache.read(context)?.takeIf { it.uid == uid }?.households.orEmpty()

/** One sync: pull what's new from the cloud, then push what the cloud is missing. */
class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val app = applicationContext as DingApp
        val user = Account.current(app) ?: return Result.success()
        val books = app.books as? OpenedBooks.Ready ?: return Result.success()
        SyncStatus.set(SyncStatus.Syncing)
        return try {
            // Fresh from the cloud, or (offline) as last known.
            val mine = try {
                Households(Firebase.firestore, user.uid, user.email.orEmpty()).mine()
            } catch (_: ExecutionException) {
                null
            } catch (_: TimeoutException) {
                null
            }
            val fresh = mine?.map { it.id }
            val households = fresh ?: lastKnownHouseholds(app, user.uid)
            // In a build where sync is a one-time purchase, it waits for the unlock.
            val access = if (UnlockStore.plan == SyncPlan.UNLOCK) {
                try {
                    mine?.let { SyncUnlock.access(app, user.uid, it) }
                } catch (_: ExecutionException) {
                    null
                } catch (_: TimeoutException) {
                    null
                }
            } else {
                SyncAccess.Free
            }
            // Whether the other person stopped sharing, while the households are fresh.
            if (mine != null && access != null) Partings.seen(app, user.uid, mine, access)
            if (access == null) {
                SyncStatus.set(SyncStatus.Failed(app.getString(R.string.sync_offline)))
                return Result.retry()
            }
            if (access == SyncAccess.Locked) {
                SyncStatus.set(SyncStatus.Locked)
                return Result.success()
            }
            val spaces = listOf(Space.User(user.uid)) + households.map { Space.Household(it) }
            val report = books.syncer.sync(
                FirestoreCloud(Firebase.firestore, user.uid),
                spaces,
                System.currentTimeMillis().toDouble()
            )
            // Who the other devices belong to may have arrived with the pull.
            app.viewAs(user.uid, households)
            // Sets of the user's left in a household they've left find a home again; only
            // when the list of households is fresh, so a stale one never moves anything.
            if (fresh != null && books.sets.rehomeStrays(System.currentTimeMillis().toDouble()) > 0u) {
                books.syncer.sync(
                    FirestoreCloud(Firebase.firestore, user.uid),
                    spaces,
                    System.currentTimeMillis().toDouble()
                )
            }
            app.tookIn()
            SyncStatus.set(SyncStatus.Synced(System.currentTimeMillis(), report.needsUpdate))
            Result.success()
        } catch (e: DingException) {
            SyncStatus.set(SyncStatus.Failed(e.userMessage))
            Result.retry()
        }
    }
}
