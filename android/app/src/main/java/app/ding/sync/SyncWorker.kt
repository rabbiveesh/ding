package app.ding.sync

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.ding.DingApp
import app.ding.OpenedBooks
import app.ding.core.DingException
import app.ding.core.Space
import app.ding.ui.userMessage
import com.google.firebase.Firebase
import com.google.firebase.firestore.firestore
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException

/** One sync: pull what's new from the cloud, then push what the cloud is missing. */
class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val app = applicationContext as DingApp
        val user = Account.current(app) ?: return Result.success()
        val books = app.books as? OpenedBooks.Ready ?: return Result.success()
        SyncStatus.set(SyncStatus.Syncing)
        return try {
            val households = try {
                Households(Firebase.firestore, user.uid, user.email.orEmpty()).mine().map { it.id }
                    .also { Households.cache(app, it) }
            } catch (_: ExecutionException) {
                Households.cached(app)
            } catch (_: TimeoutException) {
                Households.cached(app)
            }
            val spaces = listOf(Space.User(user.uid)) + households.map { Space.Household(it) }
            val report = books.syncer.sync(FirestoreCloud(Firebase.firestore, user.uid), spaces)
            // Who the other devices belong to may have arrived with the pull.
            app.viewAs(user, households)
            app.tookIn()
            SyncStatus.set(SyncStatus.Synced(System.currentTimeMillis(), report.needsUpdate))
            Result.success()
        } catch (e: DingException) {
            SyncStatus.set(SyncStatus.Failed(e.userMessage))
            Result.retry()
        }
    }
}
