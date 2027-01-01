package app.ding

import android.app.Application
import android.content.Context
import androidx.work.Configuration
import app.ding.core.AlarmBook
import app.ding.core.DingException
import app.ding.core.RecentBook
import app.ding.core.RunBook
import app.ding.core.SetBook
import app.ding.core.Sharing
import app.ding.core.SoundBook
import app.ding.core.Syncer
import app.ding.core.TimerBook
import app.ding.data.DeviceId
import app.ding.data.FileChangeStore
import app.ding.data.PhoneStorage
import app.ding.data.ViewerCache
import app.ding.running.PhoneAlarms
import app.ding.running.RingNotifications
import app.ding.running.Rings
import app.ding.running.RunningTimers
import app.ding.running.TimerOffers
import app.ding.sync.SyncSchedule
import app.ding.sync.SyncingChangeStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** This phone's timers, sets, runs, recents and alarms, opened from their change logs, or why they couldn't be. */
sealed interface OpenedBooks {
    data class Ready(
        val timers: TimerBook,
        val sets: SetBook,
        val running: RunningTimers,
        val recents: RecentBook,
        val alarms: PhoneAlarms,
        val rings: Rings,
        val syncer: Syncer,
        val sharing: Sharing,
        val sounds: SoundBook,
        /** Takes in saves that sync put in storage. */
        val reload: () -> Unit
    ) : OpenedBooks

    data class Failed(val error: DingException) : OpenedBooks
}

class DingApp :
    Application(),
    Configuration.Provider {
    /** Opened once, the first time it's needed, from device-protected storage (so also before the first unlock). */
    val books: OpenedBooks by lazy {
        val opened = try {
            val phone = FileChangeStore(PhoneStorage.changes(this))
            val store = SyncingChangeStore(phone) { SyncSchedule.soon(this) }
            val device = DeviceId.of(this)
            val sharing = Sharing.open(store, device)
            val timers = TimerBook.open(store, device, sharing)
            val runs = RunBook.open(store, device)
            val sets = SetBook.open(sharing, timers)
            val alarms = AlarmBook.open(store, device, sets)
            val recents = RecentBook.open(store, device, runs, timers)
            val sounds = SoundBook.open(store, device)
            val rings = Rings(this, runs, alarms)
            OpenedBooks.Ready(
                timers,
                sets,
                RunningTimers(runs, rings),
                recents,
                PhoneAlarms(alarms, rings),
                rings,
                Syncer(phone, device),
                sharing,
                sounds,
                reload = {
                    sounds.reload()
                    timers.reload()
                    runs.reload()
                    sets.reload()
                    alarms.reload()
                    recents.reload()
                }
            )
        } catch (e: DingException) {
            OpenedBooks.Failed(e)
        }
        // Who looked last: sign-in itself isn't readable before the phone's first unlock.
        ViewerCache.read(this).let { viewAs(opened, it?.uid, it?.households.orEmpty()) }
        opened
    }

    private val tookInCount = MutableStateFlow(0L)

    /** Ticks whenever saves from other devices have been taken in, so screens read again. */
    val tookInUpdates: StateFlow<Long> = tookInCount.asStateFlow()

    /**
     * Shows what the user [uid] sees: their sets and those of [households]; with nobody
     * signed in, everything on the phone. Remembered for the next start.
     */
    fun viewAs(uid: String?, households: List<String>) {
        ViewerCache.write(this, uid?.let { ViewerCache.Viewer(it, households) })
        viewAs(books, uid, households)
    }

    private fun viewAs(opened: OpenedBooks, uid: String?, households: List<String>) {
        val ready = opened as? OpenedBooks.Ready ?: return
        try {
            if (uid == null) {
                ready.sharing.viewAsAnyone()
            } else {
                ready.sharing.viewAs(uid, households, System.currentTimeMillis().toDouble())
            }
        } catch (_: DingException) {
            // This device's note of whose it is couldn't be stored; it is tried again next sync.
        }
    }

    /** Takes in what sync put in storage, then brings the phone and the screens in step. */
    fun tookIn() {
        val ready = books as? OpenedBooks.Ready ?: return
        try {
            ready.reload()
        } catch (_: DingException) {
            // Storage couldn't be read just now; what was taken in shows on the next start.
            return
        }
        ready.rings.refresh()
        tookInCount.update { it + 1 }
    }

    // WorkManager starts on demand (not at process start), since before the first unlock
    // its database isn't there yet.
    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        // JNA (under the UniFFI bindings) wants a temporary folder; the default one is in
        // credential-protected storage, which isn't there before the first unlock.
        System.setProperty("jna.tmpdir", PhoneStorage.of(this).cacheDir.path)
        PhoneStorage.moveOldData(this)
        RingNotifications.createChannels(this)
        TimerOffers.createChannel(this)
    }
}

private fun Context.ready() = (applicationContext as DingApp).books as? OpenedBooks.Ready

/* Each of these is there unless this phone's data couldn't be opened at all. */

fun Context.runningTimers(): RunningTimers? = ready()?.running

fun Context.timerBook(): TimerBook? = ready()?.timers

fun Context.phoneAlarms(): PhoneAlarms? = ready()?.alarms

fun Context.rings(): Rings? = ready()?.rings

fun Context.sets(): SetBook? = ready()?.sets

fun Context.soundBook(): SoundBook? = ready()?.sounds

/** Ticks whenever saves from other devices have been taken in. */
fun Context.tookInUpdates() = (applicationContext as DingApp).tookInUpdates
