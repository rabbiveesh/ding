package app.ding.running

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import app.ding.core.UpcomingAlarm
import app.ding.rings
import app.ding.widget.DingWidgets.untilWidgetsRedrawn

/**
 * The "Upcoming alarm" notification, a while before the next alarm rings, with "Skip once"
 * on it. Which alarm is next and when the notification is due are the core's; this only
 * keeps the phone's notification and its wake-up in step with that.
 */
object UpcomingAlarmNotice {
    private const val TAG = "upcoming"

    /**
     * Brings the notice in step with [upcoming]: wakes at its time to show it, and if it is
     * already showing, updates it (or takes it away when no alarm is due within the lead).
     * It is shown only by its own wake-up, so one the user swiped away doesn't come back.
     */
    fun refresh(context: Context, upcoming: UpcomingAlarm?, nowMs: Double) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val wake = wakeIntent(context)
        manager.cancel(wake)
        if (upcoming != null && upcoming.notifyAtMs > nowMs) {
            // About two hours before is near enough: no exact alarm needed.
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, upcoming.notifyAtMs.toLong(), wake)
        }
        val notifications = NotificationManagerCompat.from(context)
        val showing = notifications.activeNotifications.any { it.tag == TAG }
        if (!showing) return
        if (upcoming != null && upcoming.notifyAtMs <= nowMs) {
            show(context, upcoming)
        } else {
            notifications.cancel(TAG, 0)
        }
    }

    /** Shows the notice for [upcoming], if notifications are allowed. */
    fun show(context: Context, upcoming: UpcomingAlarm) {
        val notifications = NotificationManagerCompat.from(context)
        if (!notifications.areNotificationsEnabled()) return
        try {
            notifications.notify(TAG, 0, RingNotifications.upcoming(context, upcoming))
        } catch (_: SecurityException) {
            // Notifications were switched off just now: the alarm still rings.
        }
    }

    private fun wakeIntent(context: Context) = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, UpcomingAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}

/** It's time for the "Upcoming alarm" notification. */
class UpcomingAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val rings = context.rings() ?: return
        val now = System.currentTimeMillis().toDouble()
        val upcoming = rings.upcoming() ?: return
        if (upcoming.notifyAtMs <= now) UpcomingAlarmNotice.show(context, upcoming)
        rings.refresh()
        untilWidgetsRedrawn()
    }
}
