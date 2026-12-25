package app.ding.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.R
import app.ding.core.Sound
import app.ding.core.Vibration
import app.ding.core.Weekday
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Now and Sets screens as the user taps them, over books of their own in a fresh folder
 * (not the app's), on an Android emulator: `./gradlew connectedDebugAndroidTest`.
 */
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val phone = TestPhone(context)

    /** Nothing a test started keeps ringing, or keeps an alarm set, after it. */
    @After
    fun callOffEverything() = phone.callOffEverything()

    @Test
    fun typing_a_number_and_pressing_start_starts_a_timer_that_long() {
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { NowScreen(timers, alarms, onOpenSync = {}) } }

        compose.onNodeWithText("4").performClick()
        compose.onNodeWithText(context.resources.getQuantityString(R.plurals.start_minutes, 4, 4)).performClick()

        compose.onNodeWithText(context.getString(R.string.add_minute)).assertIsDisplayed()
        assertEquals(listOf(240u), phone.running.running().map { it.durationSecs })
    }

    @Test
    fun in_alarm_mode_seven_three_oh_offers_both_halves_of_the_day_and_sets_the_one_tapped() {
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { NowScreen(timers, alarms, onOpenSync = {}) } }

        compose.onNodeWithText(context.getString(R.string.mode_alarm)).performClick()
        listOf("7", "3", "0").forEach { compose.onNodeWithText(it).performClick() }

        val halfSeven = (7 * 60 + 30).toUShort()
        val halfSevenPm = (19 * 60 + 30).toUShort()
        compose.onNodeWithText(formatTimeOfDay(context, halfSeven)).assertIsDisplayed()
        compose.onNodeWithText(formatTimeOfDay(context, halfSevenPm)).performClick()

        val set = phone.alarms.alarms().single().alarm
        assertEquals(halfSevenPm, set.minuteOfDay)
        assertEquals(emptyList<Weekday>(), set.weekdays)
        compose.onNodeWithText(context.getString(R.string.alarm_set).uppercase()).assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.every_day)).performClick()
        assertEquals(Weekday.entries.toList(), phone.alarms.alarms().single().alarm.weekdays)

        compose.onNodeWithText(context.getString(R.string.undo)).performClick()
        assertEquals(emptyList<Any>(), phone.alarms.alarms())
    }

    private fun showSayIt() {
        // The phone's recognizer may start listening at once; let it, without a permission prompt.
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.RECORD_AUDIO)
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { SayItScreen(timers, alarms, onDone = {}) } }
    }

    @Test
    fun saying_pasta_nine_minutes_starts_a_nine_minute_timer_called_pasta() {
        showSayIt()
        compose.onNodeWithText(context.getString(R.string.say_or_type)).performTextReplacement("pasta 9 minutes")

        compose.onNodeWithText("Pasta").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.start_timer)).performClick()

        val started = phone.running.running().single()
        assertEquals("Pasta", started.name)
        assertEquals(540u, started.durationSecs)
    }

    @Test
    fun saying_tomorrow_at_six_forty_am_sets_an_alarm_for_tomorrow_named_nothing() {
        showSayIt()
        compose.onNodeWithText(context.getString(R.string.say_or_type)).performTextReplacement("tomorrow at 6:40 a.m.")

        compose.onNodeWithText(context.getString(R.string.tomorrow)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.set_alarm)).performClick()

        val set = phone.alarms.alarms().single()
        assertEquals(null, set.alarm.name)
        val tomorrow = java.time.LocalDate.now().plusDays(1)
        assertEquals(tomorrow.dayOfMonth.toUByte(), set.alarm.onDay?.day)
        val rings = java.time.Instant.ofEpochMilli(set.nextRingMs!!.toLong())
            .atZone(java.time.ZoneId.systemDefault())
        assertEquals(tomorrow, rings.toLocalDate())
        assertEquals(6 * 60 + 40, rings.hour * 60 + rings.minute)
    }

    @Test
    fun saying_wake_six_forty_five_weekdays_sets_a_weekday_alarm() {
        showSayIt()
        compose.onNodeWithText(context.getString(R.string.say_or_type)).performTextReplacement("wake 6:45 weekdays")

        val sixFortyFive = (6 * 60 + 45).toUShort()
        compose.onNodeWithText(formatTimeOfDay(context, sixFortyFive)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.set_alarm)).performClick()

        val set = phone.alarms.alarms().single().alarm
        assertEquals(sixFortyFive, set.minuteOfDay)
        assertEquals(
            listOf(Weekday.MONDAY, Weekday.TUESDAY, Weekday.WEDNESDAY, Weekday.THURSDAY, Weekday.FRIDAY),
            set.weekdays
        )
    }

    @Test
    fun the_digits_typed_stay_when_switching_between_timer_and_alarm() {
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { NowScreen(timers, alarms, onOpenSync = {}) } }

        listOf("7", "3", "0").forEach { compose.onNodeWithText(it).performClick() }
        compose.onNodeWithText("730").assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.mode_alarm)).performClick()
        compose.onNodeWithText("7:30").assertIsDisplayed()

        compose.onNodeWithText(context.getString(R.string.mode_timer)).performClick()
        compose.onNodeWithText("730").assertIsDisplayed()
    }

    @Test
    fun a_fourth_digit_on_the_timer_pad_makes_it_an_alarm_for_that_time() {
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { NowScreen(timers, alarms, onOpenSync = {}) } }

        listOf("1", "2", "3", "0").forEach { compose.onNodeWithText(it).performClick() }

        compose.onNodeWithText(context.getString(R.string.mode_alarm)).assertIsSelected()
        // Both halves of the day are offered (12:30 can read as the typed field too, so the first will do).
        compose.onAllNodesWithText(formatTimeOfDay(context, (12 * 60 + 30).toUShort())).onFirst().assertIsDisplayed()
        compose.onNodeWithText(formatTimeOfDay(context, 30.toUShort())).assertIsDisplayed()
    }

    @Test
    fun a_fourth_digit_that_makes_no_time_is_not_taken() {
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { NowScreen(timers, alarms, onOpenSync = {}) } }

        listOf("2", "5", "9", "0").forEach { compose.onNodeWithText(it).performClick() }

        compose.onNodeWithText(context.getString(R.string.mode_timer)).assertIsSelected()
        compose.onNodeWithText("259").assertIsDisplayed()
    }

    @Test
    fun the_timers_widgets_plus_opens_the_pad_in_timer_mode_even_from_alarm_mode() {
        // Something is running, so the pad starts closed.
        phone.running.startOneOff(null, 300u)
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        var asked by mutableStateOf<PadAsk?>(null)
        compose.setContent { DingTheme { NowScreen(timers, alarms, onOpenSync = {}, padAsked = asked) } }
        compose.onNodeWithText(context.getString(R.string.mode_timer)).assertDoesNotExist()

        asked = PadAsk(alarm = true, times = 1)
        listOf("7", "3", "0").forEach { compose.onNodeWithText(it).performClick() }
        compose.onNodeWithText("7:30").assertIsDisplayed()

        asked = PadAsk(alarm = false, times = 2)
        compose.onNodeWithText(context.getString(R.string.mode_timer)).assertIsSelected()
        compose.onNodeWithText("730").assertIsDisplayed()
    }

    @Test
    fun a_time_alarms_were_set_for_before_is_a_one_tap_pick_in_alarm_mode() {
        val sixForty = (6 * 60 + 40).toUShort()
        val before = phone.alarms.add(null, sixForty, emptyList(), null, null)
        phone.alarms.delete(before.id)
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { NowScreen(timers, alarms, onOpenSync = {}) } }

        compose.onNodeWithText(context.getString(R.string.mode_alarm)).performClick()
        compose.onNodeWithText(formatTimeOfDay(context, sixForty)).performClick()

        assertEquals(sixForty, phone.alarms.alarms().single().alarm.minuteOfDay)
        compose.onNodeWithText(context.getString(R.string.alarm_set).uppercase()).assertIsDisplayed()
    }

    @Test
    fun an_alarm_can_be_named_on_the_pad_before_it_is_set_and_renamed_on_its_card() {
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { NowScreen(timers, alarms, onOpenSync = {}) } }

        compose.onNodeWithText(context.getString(R.string.mode_alarm)).performClick()
        compose.onNodeWithText(context.getString(R.string.add_name)).performClick()
        compose.onNodeWithText(context.getString(R.string.timer_name_optional)).performTextReplacement("Gym")
        // The keyboard is up for the name: tap the keys as TalkBack would, not through the keyboard.
        val tap = { text: String ->
            compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
            Unit
        }
        listOf("6", "3", "0").forEach(tap)
        tap(formatTimeOfDay(context, (6 * 60 + 30).toUShort()))

        assertEquals("Gym", phone.alarms.alarms().single().alarm.name)

        compose.onNodeWithText(context.getString(R.string.rename)).performClick()
        compose.onNode(hasSetTextAction() and hasText("Gym")).performTextReplacement("Swim")
        compose.onNodeWithText(context.getString(R.string.done)).performClick()
        assertEquals("Swim", phone.alarms.alarms().single().alarm.name)
    }

    @Test
    fun pausing_a_timer_on_now_freezes_it_and_resume_carries_on() {
        phone.running.startOneOff(null, 300u)
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { NowScreen(timers, alarms, onOpenSync = {}) } }

        compose.onNodeWithText(context.getString(R.string.pause_timer)).performClick()

        val paused = phone.running.running().single()
        assertEquals(true, paused.paused)
        compose.onNodeWithText(context.getString(R.string.paused).uppercase()).assertIsDisplayed()
        assertEquals(null, phone.running.running().single().takeIf { it.ringing })

        compose.onNodeWithText(context.getString(R.string.resume_timer)).performClick()
        assertEquals(false, phone.running.running().single().paused)
    }

    @Test
    fun opening_a_set_shows_its_alarms_and_timers() {
        // The first set is open when the tab opens, so Bread comes second.
        phone.sets.addSet("Apples", Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        val bread = phone.sets.addSet("Bread", Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        phone.timers.addTimer("Rise", 3600u, bread.id, phone.now())
        phone.alarms.add("Feed the starter", SEVEN_AM, emptyList(), bread.id, null)
        showSets()

        compose.onNodeWithText("Rise").assertDoesNotExist()
        compose.onNodeWithText("Bread", substring = true).performClick()

        compose.onNodeWithText("Rise").assertIsDisplayed()
        compose.onNodeWithText(formatTimeOfDay(context, SEVEN_AM)).assertIsDisplayed()
    }

    @Test
    fun skip_once_on_an_alarms_row_skips_its_next_ring_and_tapping_again_undoes_it() {
        val mornings = phone.sets.addSet("Mornings", Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        phone.alarms.add("Wake", SEVEN_AM, Weekday.entries, mornings.id, null)
        showSets() // The only set is open when the tab opens.
        val next = phone.alarms.alarms().single().nextRingMs

        compose.onNodeWithContentDescription(context.getString(R.string.skip_once)).performClick()

        val skipped = phone.alarms.alarms().single()
        assertEquals(next, skipped.skippedRingMs)
        compose.onNodeWithText(context.getString(R.string.skipped, ""), substring = true).assertIsDisplayed()

        compose.onNodeWithContentDescription(context.getString(R.string.undo_skip)).performClick()

        val unskipped = phone.alarms.alarms().single()
        assertEquals(null, unskipped.skippedRingMs)
        assertEquals(next, unskipped.nextRingMs)
    }

    @Test
    fun run_all_in_order_starts_the_first_step_and_queues_the_rest() {
        val bread = phone.sets.addSet("Bread", Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        listOf("3 Bake", "1 Mix", "2 Rise").forEach { phone.timers.addTimer(it, 600u, bread.id, phone.now()) }
        showSets() // The only set is open when the tab opens.

        compose.onNodeWithText(context.getString(R.string.run_in_order)).performClick()

        assertEquals(listOf("1 Mix"), phone.running.running().map { it.name })
        assertEquals(listOf("2 Rise", "3 Bake"), phone.running.waiting().map { it.name })
    }

    @Test
    fun starting_a_timer_in_a_set_says_it_started_and_marks_it_running() {
        val bread = phone.sets.addSet("Bread", Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        phone.timers.addTimer("Rise", 600u, bread.id, phone.now())
        showSets() // The only set is open when the tab opens.

        compose.onNodeWithContentDescription(context.getString(R.string.start_named, "Rise")).performClick()

        compose.onNodeWithText(context.getString(R.string.started_named, "Rise")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.show_now)).assertIsDisplayed()
        val running = context.getString(R.string.running_left, "10:00").substringBefore("10:00")
        compose.onNodeWithText(running, substring = true).assertIsDisplayed()
    }

    @Test
    fun dragging_a_step_below_another_makes_it_run_after_it() {
        val bread = phone.sets.addSet("Bread", Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        listOf("Mix", "Rise").forEach { phone.timers.addTimer(it, 600u, bread.id, phone.now()) }
        showSets() // The only set is open when the tab opens.

        // One step at a time, letting the screen catch up between them, as a finger would.
        // The handle itself, not the whole row its label is merged into.
        val handle = compose.onNodeWithContentDescription(
            context.getString(R.string.move_named, "Mix"),
            useUnmergedTree = true
        )
        handle.performTouchInput { down(center) }
        repeat(10) {
            handle.performTouchInput { moveBy(Offset(0f, 15.dp.toPx())) }
            compose.waitForIdle()
        }
        handle.performTouchInput { up() }
        compose.waitForIdle()

        assertEquals(listOf("Rise", "Mix"), phone.timers.timers().map { it.name })
        compose.onNodeWithText(context.getString(R.string.run_in_order)).performClick()
        assertEquals(listOf("Rise"), phone.running.running().map { it.name })
    }

    @OptIn(ExperimentalTestApi::class) // performCustomAccessibilityActionWithLabel
    @Test
    fun with_talkback_a_timer_moves_down_its_set_without_dragging() {
        val bread = phone.sets.addSet("Bread", Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        listOf("Mix", "Rise").forEach { phone.timers.addTimer(it, 600u, bread.id, phone.now()) }
        showSets() // The only set is open when the tab opens.

        compose.onNodeWithText("Mix").performCustomAccessibilityActionWithLabel(context.getString(R.string.move_down))

        assertEquals(listOf("Rise", "Mix"), phone.timers.timers().map { it.name })
    }

    private fun showSets() {
        val timers = phone.timersModel()
        val sets = phone.setsModel()
        val alarms = phone.alarmsModel()
        compose.setContent { DingTheme { SetsScreen(sets, timers, alarms, onShowNow = {}) } }
    }

    private companion object {
        val SEVEN_AM: UShort = (7 * 60).toUShort()
    }
}
