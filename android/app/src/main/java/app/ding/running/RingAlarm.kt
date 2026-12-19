package app.ding.running

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.ding.MainActivity
import app.ding.core.DingException
import app.ding.rings
import app.ding.widget.DingWidgets.untilWidgetsRedrawn

/** The one exact alarm the phone keeps: the next moment a running timer rings. */
object RingAlarm {
    fun set(context: Context, atMs: Double?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val ring = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, RingReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        if (atMs == null) {
            alarms.cancel(ring)
            return
        }
        val at = atMs.toLong()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            val show = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )
            alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), ring)
        } else {
            // Exact alarms were taken away in settings: ring late rather than never.
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, ring)
        }
    }
}

/** A timer's or an alarm's time is up: let the service ring it. */
class RingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.rings()?.refresh()
        untilWidgetsRedrawn()
    }
}

/**
 * After a reboot (as soon as it finishes, before the first unlock) or an app update, the
 * phone has forgotten its alarms: set them again, skipping alarm rings missed while it was
 * off. After a time zone or clock change, alarms ring at a different moment: set it again.
 */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val rings = context.rings() ?: return
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                try {
                    rings.skipMissed()
                } catch (_: DingException) {
                    // Couldn't save that they were missed: they ring late, which beats not at all.
                }
                rings.refresh()
            }
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> rings.refresh()
        }
        untilWidgetsRedrawn()
    }
}
