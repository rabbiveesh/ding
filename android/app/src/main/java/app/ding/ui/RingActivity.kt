package app.ding.ui

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ding.R
import app.ding.core.DingException
import app.ding.core.RunningTimer
import app.ding.phoneAlarms
import app.ding.rings
import app.ding.running.PhoneAlarms
import app.ding.running.Rings
import app.ding.running.RunningTimers
import app.ding.runningTimers

/** The full-screen ring, over the lock screen: every alarm ringing and timer whose time is up, until dealt with. */
class RingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val rings = rings() ?: return finish()
        val timers = runningTimers() ?: return finish()
        val alarms = phoneAlarms() ?: return finish()
        setContent {
            DingTheme {
                RingScreen(rings, timers, alarms, onNoneRinging = ::finish)
            }
        }
    }
}

@Composable
private fun RingScreen(rings: Rings, timers: RunningTimers, alarms: PhoneAlarms, onNoneRinging: () -> Unit) {
    val going by rings.updates().collectAsStateWithLifecycle(rings.now())
    val ringing = going.timers.filter { it.ringing }
    LaunchedEffect(going.anyRinging) { if (!going.anyRinging) onNoneRinging() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterVertically)
        ) {
            going.alarms.forEach { alarm -> RingingAlarm(alarm, alarms) }
            ringing.forEach { timer -> Ringing(timer, timers) }
        }
    }
}

@Composable
private fun Ringing(timer: RunningTimer, timers: RunningTimers) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.times_up).uppercase(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        Text(displayName(timer), style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(24.dp))
        RingButtons(
            other = stringResource(R.string.add_minute),
            onOther = { act { timers.addTime(timer.runId, 60u) } },
            onDismiss = { act { timers.stop(timer.runId) } }
        )
    }
}

@Composable
private fun RingingAlarm(alarm: app.ding.core.RingingAlarm, alarms: PhoneAlarms) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.alarm_ringing).uppercase(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.tertiary
        )
        BigNumber(formatTimeOfDay(alarm.minuteOfDay), BigNumbers.ringing, MaterialTheme.colorScheme.onSurface)
        alarm.name?.let { Text(it, style = MaterialTheme.typography.headlineMedium) }
        Spacer(Modifier.height(24.dp))
        RingButtons(
            other = stringResource(R.string.snooze),
            onOther = { act { alarms.snooze(alarm.alarmId) } },
            onDismiss = { act { alarms.dismiss(alarm.alarmId) } }
        )
    }
}

/** The two things to do about a ring: the [other] one (+1 min, or Snooze), and the big Dismiss. */
@Composable
private fun RingButtons(other: String, onOther: () -> Unit, onDismiss: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(
            shape = MaterialTheme.shapes.small,
            onClick = onOther,
            modifier = Modifier.fillMaxWidth().height(112.dp),
            border = BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
        ) { Text(other, style = MaterialTheme.typography.headlineMedium) }
        Button(
            shape = MaterialTheme.shapes.small,
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().height(152.dp)
        ) {
            Text(stringResource(R.string.dismiss_timer), style = MaterialTheme.typography.headlineLarge)
        }
    }
}

/** Already stopped elsewhere (from the notification, say): the screen simply catches up. */
private fun act(block: () -> Unit) {
    try {
        block()
    } catch (_: DingException) {
    }
}
