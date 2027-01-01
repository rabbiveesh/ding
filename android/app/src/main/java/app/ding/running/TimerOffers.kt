package app.ding.running

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import app.ding.MainActivity
import app.ding.R
import app.ding.core.Countdown
import app.ding.core.DingException
import app.ding.core.SentTimer
import app.ding.core.offerLastsSecs
import app.ding.core.readSentTimer
import app.ding.runningTimers
import app.ding.sync.PushAddress
import app.ding.sync.SyncSchedule
import app.ding.timerBook
import app.ding.ui.formatDuration
import app.ding.ui.formatLeft
import app.ding.ui.userMessage
import app.ding.widget.DingWidgets.untilWidgetsRedrawn
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Timers the household sends: each arrives as a push and shows as a notification offering
 * to take it, with its countdown going. Taking it starts it here from where it is; the
 * offer goes away by itself once the timer would have rung.
 */
object TimerOffers {
    private const val CHANNEL = "offers"

    fun createChannel(context: Context) {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(context.getString(R.string.channel_offers))
                .build()
        )
    }

    /** Offers [sent], which arrived as [message], unless it has already rung. */
    fun show(context: Context, sent: SentTimer, message: ByteArray) {
        val now = System.currentTimeMillis()
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_ding)
            .setContentTitle(context.getString(R.string.offer_title, sent.from))
            .setContentIntent(openApp(context))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setTimeoutAfter(offerLastsSecs(sent, now.toDouble()).toLong() * 1000)
            .addAction(0, context.getString(R.string.take_timer), take(context, sent, message))
        val name = sent.name ?: formatDuration(sent.durationSecs)
        when (val countdown = sent.countdown) {
            is Countdown.Counting -> {
                builder.setContentText(name)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .setWhen(countdown.endsAtMs.toLong())
                    .setShowWhen(true)
            }

            is Countdown.Paused -> builder.setContentText(
                context.getString(R.string.offer_paused, name, formatLeft(countdown.leftMs))
            )
        }
        val notifications = NotificationManagerCompat.from(context)
        if (!notifications.areNotificationsEnabled()) return
        try {
            notifications.notify(sent.id, ID, builder.build())
        } catch (_: SecurityException) {
            // Notifications were switched off just now: nothing to offer.
        }
    }

    /** Takes the offer [message]: the timer carries on here. */
    fun takeOffer(context: Context, message: ByteArray) {
        val runs = context.runningTimers() ?: return
        try {
            val sent = readSentTimer(message)
            val seen = sent.timerId?.let { id -> context.timerBook()?.timers()?.firstOrNull { it.id == id } }
            runs.take(sent, seen)
            NotificationManagerCompat.from(context).cancel(sent.id, ID)
        } catch (e: DingException) {
            Toast.makeText(context, e.userMessage, Toast.LENGTH_LONG).show()
        }
    }

    private fun take(context: Context, sent: SentTimer, message: ByteArray) = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, TakeTimerReceiver::class.java)
            .setAction(TakeTimerReceiver.TAKE)
            // Each offer gets its own intent (by its data), so two offers' buttons differ.
            .setData("ding://offer/${sent.id}".toUri())
            .putExtra(TakeTimerReceiver.MESSAGE, message),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE
    )

    private const val ID = 1
}

/** "Take" on an offered timer. */
class TakeTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val message = intent.getByteArrayExtra(MESSAGE) ?: return
        TimerOffers.takeOffer(context, message)
        untilWidgetsRedrawn()
    }

    companion object {
        const val TAKE = "app.ding.action.TAKE_TIMER"
        const val MESSAGE = "message"
    }
}

/** Pushes to this phone: timers the household sends, and a new push address. */
class TimerOfferService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val bytes = message.data["timer"]?.toByteArray(Charsets.UTF_8) ?: return
        try {
            TimerOffers.show(this, readSentTimer(bytes), bytes)
        } catch (_: DingException) {
            // Unreadable, or from a newer Ding: nothing to offer.
        }
    }

    override fun onNewToken(token: String) {
        PushAddress.forget(this)
        SyncSchedule.now(this)
    }
}
