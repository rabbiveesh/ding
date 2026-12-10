package app.ding.sync

import app.ding.core.ChangeStore
import app.ding.core.syncsToCloud

/**
 * The phone's [store], which also asks for a sync whenever something that syncs is saved
 * ([onSyncedChange]). Sync itself writes to [store] directly, so taking in other devices'
 * saves doesn't ask for another sync.
 */
class SyncingChangeStore(private val store: ChangeStore, private val onSyncedChange: () -> Unit) :
    ChangeStore by store {
    override fun put(key: String, value: ByteArray) {
        store.put(key, value)
        if (syncsToCloud(key)) onSyncedChange()
    }
}
