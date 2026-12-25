package app.ding.running

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.ding.MainActivity
import app.ding.R
import app.ding.core.RingingAlarm
import app.ding.core.RunningTimer
import app.ding.core.UpcomingAlarm
import app.ding.ui.RingActivity
import app.ding.ui.alarmTitle
import app.ding.ui.displayName
import app.ding.ui.formatLeft

/** The notifications of running timers and of ringing timers and alarms. */
object RingNotifications {
    private const val RUNNING = "running"
    private const val RINGING = "ringing"
    private const val UPCOMING = "upcoming"
    private const val GROUP = "running_timers"

    fun createChannels(context: Context) {
        NotificationManagerCompat.from(context).createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(RUNNING, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.channel_running))
                    .setShowBadge(false)
                    .build(),
                // The ringer plays the sound and vibrates; the channel only shows the alert.
                NotificationChannelCompat.Builder(RINGING, NotificationManagerCompat.IMPORTANCE_HIGH)
                    .setName(context.getString(R.string.channel_ringing))
                    .setSound(null, null)
                    .setVibrationEnabled(false)
                    .build(),
                NotificationChannelCompat.Builder(UPCOMING, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.channel_upcoming))
                    .setShowBadge(false)
                    .build()
            )
        )
    }

    /** The service's own notification: how many timers are going. */
    fun summary(context: Context, going: Going): Notification = NotificationCompat.Builder(context, RUNNING)
        .setSmallIcon(R.drawable.ic_timer)
        .setContentTitle(
            if (going.timers.isEmpty() && going.alarms.isNotEmpty()) {
                context.getString(R.string.alarm_ringing)
            } else {
                context.resources.getQuantityString(R.plurals.timers_running, going.timers.size, going.timers.size)
            }
        )
        .setContentIntent(openApp(context))
        .setGroup(GROUP)
        .setGroupSummary(true)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .build()

    /** A timer counting down: a live countdown, Pause, +1 min and Stop; or paused: its frozen time and Resume. */
    fun counting(context: Context, timer: RunningTimer): Notification {
        val builder = NotificationCompat.Builder(context, RUNNING)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(displayName(timer))
            .setContentIntent(openApp(context))
            .setGroup(GROUP)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (timer.paused) {
            builder.setContentText(context.getString(R.string.paused_left, formatLeft(timer.leftMs)))
                .setShowWhen(false)
                .addAction(
                    0,
                    context.getString(R.string.resume_timer),
                    action(context, TimerActionReceiver.RESUME, timer)
                )
        } else {
            builder.setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setWhen(timer.endsAtMs.toLong())
                .setShowWhen(true)
                .addAction(
                    0,
                    context.getString(R.string.pause_timer),
                    action(context, TimerActionReceiver.PAUSE, timer)
                )
        }
        return builder
            .addAction(
                0,
                context.getString(R.string.add_minute),
                action(context, TimerActionReceiver.ADD_MINUTE, timer)
            )
            .addAction(0, context.getString(R.string.stop_timer), action(context, TimerActionReceiver.STOP, timer))
            .build()
    }

    /** A timer whose time is up: full screen over the lock screen, until dismissed. */
    fun ringing(context: Context, timer: RunningTimer): Notification = ringingBuilder(context)
        .setContentTitle(displayName(timer))
        .setContentText(context.getString(R.string.times_up))
        .addAction(0, context.getString(R.string.dismiss_timer), action(context, TimerActionReceiver.STOP, timer))
        .addAction(0, context.getString(R.string.add_minute), action(context, TimerActionReceiver.ADD_MINUTE, timer))
        .build()

    /** An alarm ringing: full screen over the lock screen, until dismissed or snoozed. */
    fun alarmRinging(context: Context, alarm: RingingAlarm): Notification = ringingBuilder(context)
        .setContentTitle(alarmTitle(context, alarm.name, alarm.minuteOfDay))
        .setContentText(context.getString(R.string.alarm_ringing))
        .addAction(
            0,
            context.getString(R.string.dismiss_timer),
            alarmAction(context, AlarmActionReceiver.DISMISS, alarm)
        )
        .addAction(0, context.getString(R.string.snooze), alarmAction(context, AlarmActionReceiver.SNOOZE, alarm))
        .build()

    /** The next alarm, a while before it rings: when, with "Skip once" (if it repeats) and Open. */
    fun upcoming(context: Context, upcoming: UpcomingAlarm): Notification {
        val alarm = upcoming.alarm.alarm
        val builder = NotificationCompat.Builder(context, UPCOMING)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(context.getString(R.string.upcoming_alarm))
            .setContentText(alarmTitle(context, alarm.name, alarm.minuteOfDay))
            .setWhen(upcoming.ringMs.toLong())
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openApp(context))
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setDeleteIntent(
                PendingIntent.getBroadcast(
                    context,
                    0,
                    AlarmActionReceiver.intent(context, AlarmActionReceiver.NOTICE_SWIPED, alarm.id)
                        .putExtra(AlarmActionReceiver.RING_MS, upcoming.ringMs),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
        if (upcoming.alarm.canSkip) {
            builder.addAction(
                0,
                context.getString(R.string.skip_once),
                PendingIntent.getBroadcast(
                    context,
                    0,
                    AlarmActionReceiver.intent(context, AlarmActionReceiver.SKIP_ONCE, alarm.id),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
        }
        return builder.addAction(0, context.getString(R.string.open), openApp(context)).build()
    }

    private fun ringingBuilder(context: Context): NotificationCompat.Builder {
        val ringScreen = PendingIntent.getActivity(
            context,
            0,
            Intent(context, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(context, RINGING)
            .setSmallIcon(R.drawable.ic_timer)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setFullScreenIntent(ringScreen, true)
            .setContentIntent(ringScreen)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
    }

    private fun alarmAction(context: Context, action: String, alarm: RingingAlarm) = PendingIntent.getBroadcast(
        context,
        0,
        AlarmActionReceiver.intent(context, action, alarm.alarmId),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun action(context: Context, action: String, timer: RunningTimer) = PendingIntent.getBroadcast(
        context,
        0,
        TimerActionReceiver.intent(context, action, timer.runId),
        PendingIntent.FLAG_IMMUTABLE
    )
}
