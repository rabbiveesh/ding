package app.ding.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ding.R
import app.ding.core.AlarmOnPhone
import app.ding.core.AlarmTime
import app.ding.core.Repeat
import app.ding.core.RingDay
import app.ding.core.Set
import app.ding.core.Weekday
import app.ding.core.repeatDays
import app.ding.core.ringDayIn
import app.ding.running.phoneTimeZone
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil

/** Typed digits as a time of day reads: "7", "7:30", "19:30". */
fun typedTime(digits: String): String =
    if (digits.length <= 2) digits.ifEmpty { "0" } else digits.dropLast(2) + ":" + digits.takeLast(2)

/** "Tonight", "Tomorrow", "This morning", or a weekday's name. */
fun dayWord(context: Context, day: RingDay): String = when (day) {
    RingDay.ThisMorning -> context.getString(R.string.this_morning)
    RingDay.Today -> context.getString(R.string.today)
    RingDay.Tonight -> context.getString(R.string.tonight)
    RingDay.Tomorrow -> context.getString(R.string.tomorrow)
    is RingDay.On -> shortDayName(day.weekday)
    is RingDay.OnDate -> LocalDate.of(day.day.year.toInt(), day.day.month.toInt(), day.day.day.toInt())
        .format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMM")))
}

/**
 * The times the typed digits can mean, one button each, side by side: the sooner first and
 * filled, the other outlined. Each leads with its day in big type ("Tonight") and the time
 * small under it, since picking the wrong half of the day is the easy mistake.
 */
@Composable
fun AlarmTimeButtons(times: List<AlarmTime>, onSet: (AlarmTime) -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (times.isEmpty()) {
            Button(shape = MaterialTheme.shapes.small, onClick = {
            }, enabled = false, modifier = Modifier.weight(1f).heightIn(min = 72.dp)) {
                Text(stringResource(R.string.type_a_time), style = MaterialTheme.typography.titleLarge)
            }
        }
        times.forEachIndexed { i, time ->
            val label: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // The day is the part to read, so it stays big, shrinking only to fit.
                    val day = MaterialTheme.typography.headlineSmall
                    Text(
                        dayWord(context, time.day),
                        style = day,
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = day.fontSize)
                    )
                    Text(
                        formatTimeOfDay(time.minuteOfDay),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 14.sp)
                    )
                }
            }
            val modifier = Modifier.weight(1f).heightIn(min = 72.dp)
            if (i == 0) {
                Button(shape = MaterialTheme.shapes.small, onClick = { onSet(time) }, modifier = modifier) { label() }
            } else {
                OutlinedButton(shape = MaterialTheme.shapes.small, onClick = {
                    onSet(time)
                }, modifier = modifier) { label() }
            }
        }
    }
}

/** "Repeat it?" choices, with their labels; which days each means is the core's. */
private val repeatChoices: List<Pair<Int, Repeat>> = listOf(
    R.string.weekdays to Repeat.WEEKDAYS,
    R.string.every_day to Repeat.EVERY_DAY,
    R.string.sun_to_thu to Repeat.SUN_TO_THU
)

/**
 * The alarm just set from the pad: its time, "Tonight, once, in 4 hr, 30 min", and Undo; then,
 * if wanted, "Repeat it?" and "Keep it in a set?". A one-time alarm in no set deletes itself
 * after it rings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlarmSetCard(
    onPhone: AlarmOnPhone,
    sets: List<Set>,
    onUndo: () -> Unit,
    onRepeat: (List<Weekday>) -> Unit,
    onKeepIn: (String?) -> Unit,
    onName: (String) -> Unit,
    onClose: () -> Unit
) {
    var naming by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val alarm = onPhone.alarm
    val now = System.currentTimeMillis().toDouble()
    val whenText = listOfNotNull(
        onPhone.nextRingMs?.let { dayWord(context, ringDayIn(it, now, phoneTimeZone())) },
        days(alarm.weekdays).lowercase(),
        onPhone.nextRingMs?.let { stringResource(R.string.in_time, formatDuration(roundedToMinute(it - now))) }
    ).joinToString(stringResource(R.string.list_separator))
    Box(
        Modifier
            .fillMaxWidth()
            .border(1.dp, colors.primary, MaterialTheme.shapes.small)
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.alarm_set).uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                BigNumber(formatTimeOfDay(alarm.minuteOfDay), BigNumbers.clock, colors.onSurface)
                TextButton(onClick = onUndo) { Text(stringResource(R.string.undo)) }
            }
            alarm.name?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            TextButton(onClick = { naming = true }) {
                Text(stringResource(if (alarm.name == null) R.string.name_it else R.string.rename))
            }
            Text(whenText, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Text(stringResource(R.string.repeat_it), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeatChoices.forEach { (label, repeat) ->
                    val days = repeatDays(repeat)
                    val chosen = alarm.weekdays.sortedBy { it.ordinal } == days.sortedBy { it.ordinal }
                    FilterChip(
                        selected = chosen,
                        onClick = { onRepeat(if (chosen) emptyList() else days) },
                        label = { Text(stringResource(label)) }
                    )
                }
            }
            Text(stringResource(R.string.keep_in_a_set), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                sets.forEach { set ->
                    FilterChip(
                        selected = alarm.setId == set.id,
                        onClick = { onKeepIn(set.id) },
                        label = { Text(set.name) }
                    )
                }
                FilterChip(
                    selected = alarm.setId == null,
                    onClick = { onKeepIn(null) },
                    label = { Text(stringResource(R.string.no_set)) }
                )
            }
        }
        IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd)) {
            Icon(
                painterResource(R.drawable.ic_close),
                contentDescription = stringResource(R.string.done),
                tint = colors.onSurfaceVariant
            )
        }
    }
    if (naming) {
        var typed by rememberSaveable { mutableStateOf(alarm.name.orEmpty()) }
        DingDialog(
            onDismissRequest = { naming = false },
            title = stringResource(R.string.name_it),
            content = {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text(stringResource(R.string.timer_name_optional)) },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onName(typed)
                    naming = false
                }) { Text(stringResource(R.string.done)) }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

private fun roundedToMinute(ms: Double): UInt = (ceil(ms / 60_000).toLong().coerceAtLeast(1) * 60).toUInt()
