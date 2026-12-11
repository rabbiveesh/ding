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
import app.ding.core.Ring
import app.ding.core.defaultRing
import app.ding.rings
import app.ding.sets

/**
 * Runs while any timer is going or any alarm is ringing: shows each timer's live countdown
 * in a notification, and rings (sound, vibration, full-screen alert) while anything is
 * ringing, until dismissed. It keeps nothing of its own: each start re-reads what is going
 * from the core.
 */
class RingService : Service() {
    private lateinit var ringer: Ringer
    private lateinit var notifications: NotificationManagerCompat

    /** Notification ids by what they show, so a timer that starts ringing gets a new
     *  notification (which alerts) instead of a quiet update. */
    private val ids = mutableMapOf<String, Int>()
    private var nextId = SUMMARY_ID + 1

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ringer = Ringer(this)
        notifications = NotificationManagerCompat.from(this)
        notifications.cancelAll()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val going = rings()?.now() ?: Going(emptyList(), emptyList())
        ServiceCompat.startForeground(this, SUMMARY_ID, RingNotifications.summary(this, going), foregroundType())
        if (going.isEmpty) {
            ringer.stop()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            notifications.cancelAll()
            // Only if no newer start is on its way: stopping with one pending would leave that start
            // without its startForeground, and Android kills the app for that.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        show(going)
        val ring = ringFor(going)
        if (ring != null) ringer.start(ring) else ringer.stop()
        return START_STICKY
    }

    @Suppress("MissingPermission") // Without the permission the phone just doesn't show them.
    private fun show(going: Going) {
        val shown = going.timers.associate { timer ->
            val key = "timer/${timer.runId}/${timer.ringing}"
            val notification =
                if (timer.ringing) {
                    RingNotifications.ringing(this, timer)
                } else {
                    RingNotifications.counting(this, timer)
                }
            key to notification
        } + going.alarms.associate { alarm ->
            "alarm/${alarm.alarmId}/${alarm.sinceMs}" to RingNotifications.alarmRinging(this, alarm)
        }
        shown.forEach { (key, notification) -> notifications.notify(ids.getOrPut(key) { nextId++ }, notification) }
        (ids.keys - shown.keys).forEach { key -> ids.remove(key)?.let(notifications::cancel) }
    }

    /** What to ring with: the alarm's if one is ringing, else the first ringing timer's; none if nothing rings. */
    private fun ringFor(going: Going): Ring? {
        going.alarms.firstOrNull()?.let { return it.ring }
        val timer = going.timers.firstOrNull { it.ringing } ?: return null
        return sets()?.ringFor(timer.timerId) ?: defaultRing()
    }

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

        /** Starts the service, or has it re-read what is going; it stops itself once nothing is. */
        fun refresh(context: Context, anyGoing: Boolean) {
            if (anyGoing || isRunning) {
                ContextCompat.startForegroundService(context, Intent(context, RingService::class.java))
            }
        }
    }
}
