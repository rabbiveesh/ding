package app.ding.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import app.ding.core.syncRules
import java.util.concurrent.TimeUnit

/**
 * When sync runs. Edits are on the phone at once; sending them waits for a quiet spell
 * (each edit pushes the sync back), or goes as soon as the app leaves the screen. Pulling
 * happens when the app comes back. Either way it is one background job that waits for a
 * network, and tries again later if the cloud can't be reached.
 */
object SyncSchedule {
    private const val WORK = "sync"

    /** After the quiet spell, unless something else changes first. */
    fun soon(context: Context) = enqueue(context, syncRules().quietSecs.toLong())

    /** As soon as there is a network. */
    fun now(context: Context) = enqueue(context, 0)

    private fun enqueue(context: Context, delaySecs: Long) {
        // Before the first unlock there is no sign-in (and no WorkManager) yet; the edits
        // wait on the phone and go with the next sync.
        if (Account.current(context) == null) return
        val work = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInitialDelay(delaySecs, TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, work)
    }
}
