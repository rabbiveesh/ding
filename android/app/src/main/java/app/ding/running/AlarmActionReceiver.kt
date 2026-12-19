package app.ding.running

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import app.ding.core.DingException
import app.ding.phoneAlarms
import app.ding.ui.userMessage
import app.ding.widget.DingWidgets.untilWidgetsRedrawn

/** The buttons on an alarm's notifications (a ringing one's, the upcoming one's "Skip once"), and swiping the upcoming one away. */
class AlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val alarmId = intent.data?.lastPathSegment ?: return
        val alarms = context.phoneAlarms() ?: return
        try {
            when (intent.action) {
                SNOOZE -> alarms.snooze(alarmId)
                DISMISS -> alarms.dismiss(alarmId)
                SKIP_ONCE -> alarms.skipOnce(alarmId)
                NOTICE_SWIPED -> alarms.dismissNotice(alarmId, intent.getDoubleExtra(RING_MS, 0.0))
            }
        } catch (e: DingException) {
            Toast.makeText(context, e.userMessage, Toast.LENGTH_LONG).show()
        }
        untilWidgetsRedrawn()
    }

    companion object {
        const val SNOOZE = "app.ding.action.SNOOZE"
        const val DISMISS = "app.ding.action.DISMISS"
        const val SKIP_ONCE = "app.ding.action.SKIP_ONCE"
        const val NOTICE_SWIPED = "app.ding.action.NOTICE_SWIPED"
        const val RING_MS = "ring_ms"

        /** Each alarm gets its own intent (by its data), so their notifications' buttons differ. */
        fun intent(context: Context, action: String, alarmId: String) = Intent(context, AlarmActionReceiver::class.java)
            .setAction(action)
            .setData("ding://alarm/$alarmId".toUri())
    }
}
