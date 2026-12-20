package app.ding.ui

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.ding.R
import app.ding.core.RunningTimer
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The timer's length as the phone's locale writes it, e.g. "1 hr, 30 min" in English. */
fun formatDuration(secs: UInt): String {
    val parts =
        listOf(
            secs / 3600u to MeasureUnit.HOUR,
            secs % 3600u / 60u to MeasureUnit.MINUTE,
            secs % 60u to MeasureUnit.SECOND
        ).filter { (amount, _) -> amount > 0u }
            .ifEmpty { listOf(0u to MeasureUnit.SECOND) }
            .map { (amount, unit) -> Measure(amount.toInt(), unit) }
    return MeasureFormat
        .getInstance(Locale.getDefault(), MeasureFormat.FormatWidth.SHORT)
        .formatMeasures(*parts.toTypedArray())
}

/** What's left until [endsAtMs], as a clock shows it ("4:59", "1:02:03"); never below zero. */
fun formatCountdown(endsAtMs: Double, nowMs: Long): String =
    DateUtils.formatElapsedTime(ceil((endsAtMs - nowMs).coerceAtLeast(0.0) / 1000).toLong())

/** A running timer's name, or its length for a one-off without one. */
fun displayName(timer: RunningTimer): String = timer.name ?: formatDuration(timer.durationSecs)

/**
 * A time of day (minutes after midnight) as the phone writes it: in its language, and in 12-
 * or 24-hour time as the phone is set ("7:00 PM", "19:00"), whatever the language would pick.
 */
fun formatTimeOfDay(context: Context, minuteOfDay: UShort): String {
    val locale = Locale.getDefault()
    val skeleton = if (android.text.format.DateFormat.is24HourFormat(context)) "Hm" else "hm"
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
    return LocalTime
        .of(minuteOfDay.toInt() / 60, minuteOfDay.toInt() % 60)
        .format(DateTimeFormatter.ofPattern(pattern, locale))
}

/** A time of day as the phone writes it, in a screen. */
@Composable
fun formatTimeOfDay(minuteOfDay: UShort): String = formatTimeOfDay(LocalContext.current, minuteOfDay)

/** An alarm's name, or its time for one without a name. */
fun alarmTitle(context: Context, name: String?, minuteOfDay: UShort): String =
    name ?: formatTimeOfDay(context, minuteOfDay)

/** A length of time roughly, as a countdown to an alarm reads: "45 min", "9 h". */
fun roughly(context: Context, ms: Double): String {
    val mins = (ms / 60_000).roundToInt().coerceAtLeast(1)
    return if (mins < 60) {
        context.resources.getQuantityString(R.plurals.minutes_rough, mins, mins)
    } else {
        val hours = (mins / 60.0).roundToInt()
        context.resources.getQuantityString(R.plurals.hours_rough, hours, hours)
    }
}
