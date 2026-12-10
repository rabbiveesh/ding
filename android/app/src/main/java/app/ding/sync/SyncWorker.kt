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

/** One sync: pull what's new from the cloud, then push what the cloud is missing. */
class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val app = applicationContext as DingApp
        val user = Account.current(app) ?: return Result.success()
        val books = app.books as? OpenedBooks.Ready ?: return Result.success()
        SyncStatus.set(SyncStatus.Syncing)
        return try {
            val report = books.syncer.sync(FirestoreCloud(Firebase.firestore, user.uid), listOf(Space.User(user.uid)))
            if (report.pulled > 0u) app.tookIn()
            SyncStatus.set(SyncStatus.Synced(System.currentTimeMillis(), report.needsUpdate))
            Result.success()
        } catch (e: DingException) {
            SyncStatus.set(SyncStatus.Failed(e.userMessage))
            Result.retry()
        }
    }
}
