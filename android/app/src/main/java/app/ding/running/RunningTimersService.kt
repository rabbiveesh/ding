package app.ding.running

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.ding.DingApp
import app.ding.OpenedBooks
import app.ding.core.Ring
import app.ding.core.RunningTimer
import app.ding.core.defaultRing
import app.ding.runningTimers

/**
 * Runs while any timer is going: shows each one's live countdown in a notification, and
 * rings (sound, vibration, full-screen alert) while any has run out, until dismissed. It
 * keeps nothing of its own: each start re-reads the running timers from the core.
 */
class RunningTimersService : Service() {
    private lateinit var ringer: Ringer
    private lateinit var notifications: NotificationManagerCompat

    /** Notification ids, by run and by whether it's ringing, so a timer that starts
     *  ringing gets a new notification (which alerts) instead of a quiet update. */
    private val ids = mutableMapOf<Pair<String, Boolean>, Int>()
    private var nextId = SUMMARY_ID + 1

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ringer = Ringer(this)
        notifications = NotificationManagerCompat.from(this)
        notifications.cancelAll()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val running = runningTimers()?.running().orEmpty()
        ServiceCompat.startForeground(this, SUMMARY_ID, TimerNotifications.summary(this, running), foregroundType())
        if (running.isEmpty()) {
            ringer.stop()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            notifications.cancelAll()
            stopSelf()
            return START_NOT_STICKY
        }
        show(running)
        val ringing = running.firstOrNull { it.ringing }
        if (ringing != null) ringer.start(ringFor(ringing)) else ringer.stop()
        return START_STICKY
    }

    @Suppress("MissingPermission") // Without the permission the phone just doesn't show them.
    private fun show(running: List<RunningTimer>) {
        val shown = running.associate { timer ->
            val id = ids.getOrPut(timer.runId to timer.ringing) { nextId++ }
            val notification =
                if (timer.ringing) {
                    TimerNotifications.ringing(this, timer)
                } else {
                    TimerNotifications.counting(this, timer)
                }
            notifications.notify(id, notification)
            (timer.runId to timer.ringing) to id
        }
        (ids - shown.keys).forEach { (key, id) ->
            notifications.cancel(id)
            ids.remove(key)
        }
    }

    /** What [timer] rings with, from its set; the phone's alarm sound if the sets can't be read. */
    private fun ringFor(timer: RunningTimer): Ring =
        ((application as DingApp).books as? OpenedBooks.Ready)?.sets?.ringFor(timer.timerId)
            ?: defaultRing()

    override fun onDestroy() {
        ringer.stop()
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun foregroundType() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
    } else {
        0
    }

    companion object {
        private const val SUMMARY_ID = 1

        @Volatile private var isRunning = false

        /** Starts the service, or has it re-read the timers; it stops itself once none are left. */
        fun refresh(context: Context, anyRunning: Boolean) {
            if (anyRunning || isRunning) {
                ContextCompat.startForegroundService(context, Intent(context, RunningTimersService::class.java))
            }
        }
    }
}
