package app.ding.widget

import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.hasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescriptionEqualTo
import androidx.glance.testing.unit.hasText
import androidx.glance.testing.unit.hasTextEqualTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.MainActivity
import app.ding.R
import app.ding.core.RunningTimer
import app.ding.core.TimerStrip
import app.ding.core.TimersWidget
import app.ding.core.Weekday
import app.ding.ui.TestPhone
import app.ding.ui.formatLeft
import app.ding.ui.formatTimeOfDay
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The two widgets' content as the home screen draws it, read from a phone's books the way the
 * widgets read them: fresh each time, so what a tap changed is what the next drawing shows.
 */
@RunWith(AndroidJUnit4::class)
class WidgetsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val phone = TestPhone(context)

    @After
    fun callOffEverything() = phone.callOffEverything()

    private fun timersNow() = phone.running.widget(phone.timers.timers())

    @Test
    fun with_nothing_running_the_timers_widget_shows_one_tap_keys() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(300.dp, 60.dp))
        phone.timers.addTimer("Eggs", 420u, null, phone.now())
        val shown = timersNow()
        provideComposable { TimersContent(shown) }

        onNode(hasText("Eggs")).assertExists()
        onNode(hasTextEqualTo("7")).assertExists()
    }

    @Test
    fun with_nothing_running_the_timers_widget_offers_plus_to_type_a_timer_in_the_app() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(300.dp, 60.dp))
        val shown = timersNow()
        provideComposable { TimersContent(shown) }

        val newTimer = Intent(context, MainActivity::class.java).setAction(MainActivity.NEW_TIMER)
        onNode(
            hasContentDescriptionEqualTo(context.getString(R.string.new_timer)) and
                hasStartActivityClickAction(newTimer)
        ).assertExists()
    }

    @Test
    fun at_two_by_one_the_idle_timers_widget_still_offers_plus() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(130.dp, 60.dp))
        phone.timers.addTimer("Eggs", 420u, null, phone.now())
        val shown = timersNow()
        provideComposable { TimersContent(shown) }

        onNode(hasText("Eggs")).assertExists()
        onNode(hasContentDescriptionEqualTo(context.getString(R.string.new_timer))).assertExists()
    }

    @Test
    fun after_a_timer_starts_the_timers_widget_shows_its_countdown_with_stop() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(300.dp, 60.dp))
        val eggs = phone.timers.addTimer("Eggs", 420u, null, phone.now())
        // What the widget's Eggs key does.
        phone.running.start(eggs)
        val shown = timersNow()
        provideComposable { TimersContent(shown) }

        onNode(hasText(context.getString(R.string.stop_timer))).assertExists()
        onNode(hasText(context.getString(R.string.plus_one))).assertExists()
        // "+" is only for when nothing runs.
        onNode(hasContentDescriptionEqualTo(context.getString(R.string.new_timer))).assertDoesNotExist()
    }

    private val seven = (7 * 60).toUShort()

    @Test
    fun the_alarms_widget_shows_the_next_alarm_with_skip_once() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(300.dp, 140.dp))
        phone.alarms.add(null, seven, Weekday.entries, null, null)
        val shown = phone.alarms.widget()
        val now = phone.now()
        provideComposable { AlarmsContent(shown, now) }

        onNode(hasText(formatTimeOfDay(context, seven))).assertExists()
        onNode(hasText(context.getString(R.string.skip_once))).assertExists()
    }

    @Test
    fun after_skip_once_the_alarms_widget_offers_undo_skip() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(300.dp, 140.dp))
        phone.alarms.add(null, seven, Weekday.entries, null, null)
        // What the widget's Skip once does.
        phone.alarms.skipOnce(phone.alarms.alarms().single().alarm.id)
        val shown = phone.alarms.widget()
        val now = phone.now()
        provideComposable { AlarmsContent(shown, now) }

        onNode(hasText(context.getString(R.string.undo_skip))).assertExists()
        onNode(hasText(context.getString(R.string.skipped, ""))).assertExists()
    }

    @Test
    fun a_ringing_timer_turns_the_timers_widget_amber_with_times_up_plus_one_and_dismiss() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(DpSize(300.dp, 60.dp))
            val now = phone.now()
            val ringing = TimersWidget.Ringing(
                TimerStrip(RunningTimer("run", null, "Eggs", 420u, now - 420_000, now, true, false, 0.0), null)
            )
            provideComposable { TimersContent(ringing) }

            onNode(hasText(context.getString(R.string.times_up_shout))).assertExists()
            onNode(hasText("Eggs")).assertExists()
            onNode(hasText(context.getString(R.string.plus_one))).assertExists()
            onNode(hasText(context.getString(R.string.dismiss_timer))).assertExists()
            onNode(hasText(context.getString(R.string.stop_timer))).assertDoesNotExist()
        }

    @Test
    fun at_two_by_one_a_ringing_timer_still_offers_dismiss() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(130.dp, 60.dp))
        val now = phone.now()
        val ringing = TimersWidget.Ringing(
            TimerStrip(RunningTimer("run", null, "Eggs", 420u, now - 420_000, now, true, false, 0.0), null)
        )
        provideComposable { TimersContent(ringing) }

        onNode(hasText(context.getString(R.string.times_up_shout))).assertExists()
        onNode(hasText(context.getString(R.string.dismiss_timer))).assertExists()
    }

    @Test
    fun a_paused_timer_on_the_widget_shows_its_frozen_time_and_resume() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(320.dp, 60.dp))
        val eggs = phone.timers.addTimer("Eggs", 420u, null, phone.now())
        val run = phone.running.start(eggs)
        // What the widget's Pause does.
        val paused = phone.running.pause(run.runId)
        val shown = timersNow()
        provideComposable { TimersContent(shown) }

        onNode(hasText(context.getString(R.string.resume_timer))).assertExists()
        onNode(hasText(context.getString(R.string.paused).uppercase())).assertExists()
        onNode(hasTextEqualTo(formatLeft(paused.leftMs))).assertExists()
    }
}
