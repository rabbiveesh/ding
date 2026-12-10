package app.ding.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.style.TextAlign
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
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            going.alarms.forEach { alarm -> RingingAlarm(alarm, alarms) }
            ringing.forEach { timer -> Ringing(timer, timers) }
        }
    }
}

@Composable
private fun Ringing(timer: RunningTimer, timers: RunningTimers) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(displayName(timer), style = MaterialTheme.typography.displayMedium, textAlign = TextAlign.Center)
        Text(stringResource(R.string.times_up), style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedButton(onClick = { act { timers.addTime(timer.runId, 60u) } }, Modifier.height(64.dp)) {
                Text(stringResource(R.string.add_minute), style = MaterialTheme.typography.titleLarge)
            }
            Button(onClick = { act { timers.stop(timer.runId) } }, Modifier.height(64.dp).fillMaxWidth(0.6f)) {
                Text(stringResource(R.string.dismiss_timer), style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
private fun RingingAlarm(alarm: app.ding.core.RingingAlarm, alarms: PhoneAlarms) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(formatTimeOfDay(alarm.minuteOfDay), style = MaterialTheme.typography.displayLarge)
        alarm.name?.let { Text(it, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center) }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedButton(onClick = { act { alarms.snooze(alarm.alarmId) } }, Modifier.height(64.dp)) {
                Text(stringResource(R.string.snooze), style = MaterialTheme.typography.titleLarge)
            }
            Button(onClick = { act { alarms.dismiss(alarm.alarmId) } }, Modifier.height(64.dp).fillMaxWidth(0.6f)) {
                Text(stringResource(R.string.dismiss_timer), style = MaterialTheme.typography.titleLarge)
            }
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
