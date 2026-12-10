package app.ding.running

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import app.ding.core.DingException
import app.ding.phoneAlarms
import app.ding.ui.userMessage

/** The buttons on a ringing alarm's notification. */
class AlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val alarmId = intent.data?.lastPathSegment ?: return
        val alarms = context.phoneAlarms() ?: return
        try {
            when (intent.action) {
                SNOOZE -> alarms.snooze(alarmId)
                DISMISS -> alarms.dismiss(alarmId)
            }
        } catch (e: DingException) {
            Toast.makeText(context, e.userMessage, Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val SNOOZE = "app.ding.action.SNOOZE"
        const val DISMISS = "app.ding.action.DISMISS"

        /** Each alarm gets its own intent (by its data), so their notifications' buttons differ. */
        fun intent(context: Context, action: String, alarmId: String) = Intent(context, AlarmActionReceiver::class.java)
            .setAction(action)
            .setData("ding://alarm/$alarmId".toUri())
    }
}
