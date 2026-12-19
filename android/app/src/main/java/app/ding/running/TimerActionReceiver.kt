package app.ding.running

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import app.ding.core.DingException
import app.ding.runningTimers
import app.ding.ui.userMessage
import app.ding.widget.DingWidgets.untilWidgetsRedrawn

/** The buttons on a running or ringing timer's notification. */
class TimerActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val runId = intent.data?.lastPathSegment ?: return
        val timers = context.runningTimers() ?: return
        try {
            when (intent.action) {
                ADD_MINUTE -> timers.addTime(runId, 60u)
                STOP -> timers.stop(runId)
            }
        } catch (e: DingException) {
            Toast.makeText(context, e.userMessage, Toast.LENGTH_LONG).show()
        }
        untilWidgetsRedrawn()
    }

    companion object {
        const val ADD_MINUTE = "app.ding.action.ADD_MINUTE"
        const val STOP = "app.ding.action.STOP"

        /** Each run gets its own intent (by its data), so their notifications' buttons differ. */
        fun intent(context: Context, action: String, runId: String) = Intent(context, TimerActionReceiver::class.java)
            .setAction(action)
            .setData("ding://run/$runId".toUri())
    }
}
