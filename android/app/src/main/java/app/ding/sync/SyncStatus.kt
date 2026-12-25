package app.ding.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How the last sync went, for the sync screen. */
sealed interface SyncStatus {
    /** No sync since the app started. */
    data object NotYet : SyncStatus

    data object Syncing : SyncStatus

    /** Synced at [atMs]; [needsUpdate] if the cloud holds saves only a newer version of the app can read. */
    data class Synced(val atMs: Long, val needsUpdate: Boolean) : SyncStatus

    /** Sync waits for the household sync unlock (in a build where sync is a one-time purchase). */
    data object Locked : SyncStatus

    /** The last sync failed with [message], the core's words for the user. */
    data class Failed(val message: String) : SyncStatus

    companion object {
        private val current = MutableStateFlow<SyncStatus>(NotYet)
        val updates: StateFlow<SyncStatus> = current.asStateFlow()

        fun set(status: SyncStatus) {
            current.value = status
        }
    }
}
