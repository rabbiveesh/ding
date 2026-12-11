package app.ding.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.R
import app.ding.core.AlarmBook
import app.ding.core.RecentBook
import app.ding.core.RunBook
import app.ding.core.SetBook
import app.ding.core.Sharing
import app.ding.core.Sound
import app.ding.core.TimerBook
import app.ding.core.Vibration
import app.ding.data.FileChangeStore
import app.ding.running.PhoneAlarms
import app.ding.running.Rings
import app.ding.running.RunningTimers
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.emptyFlow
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
    private val phone = Phone(File(context.cacheDir, "screens-test-${UUID.randomUUID()}"))

    /** Nothing a test started keeps ringing, or keeps an alarm set, after it. */
    @After
    fun callOffEverything() {
        (phone.running.running() + phone.running.waiting()).forEach { phone.running.stop(it.runId) }
        phone.alarms.alarms().forEach { phone.alarms.delete(it.alarm.id) }
        phone.dir.deleteRecursively()
    }

    @Test
    fun typing_a_number_and_pressing_start_starts_a_timer_that_long() {
        val timers = phone.timersModel()
        compose.setContent { DingTheme { NowScreen(timers, onOpenSync = {}) } }

        compose.onNodeWithText("4").performClick()
        compose.onNodeWithText(context.resources.getQuantityString(R.plurals.start_minutes, 4, 4)).performClick()

        // The emulator's screen is small, so the running card may sit below the fold.
        compose.onNodeWithText(context.getString(R.string.add_minute)).assertExists()
        assertEquals(listOf(240u), phone.running.running().map { it.durationSecs })
    }

    @Test
    fun opening_a_set_shows_its_alarms_and_timers() {
        // The first set is open when the tab opens, so Bread comes second.
        phone.sets.addSet("Apples", Sound.PhoneAlarm, Vibration.STANDARD, now())
        val bread = phone.sets.addSet("Bread", Sound.PhoneAlarm, Vibration.STANDARD, now())
        phone.timers.addTimer("Rise", 3600u, bread.id, now())
        phone.alarms.add("Feed the starter", SEVEN_AM, emptyList(), bread.id, null)
        showSets()

        compose.onNodeWithText("Rise").assertDoesNotExist()
        compose.onNodeWithText("Bread", substring = true).performClick()

        compose.onNodeWithText("Rise").assertExists()
        compose.onNodeWithText(formatTimeOfDay(SEVEN_AM)).assertExists()
    }

    @Test
    fun run_all_in_order_starts_the_first_step_and_queues_the_rest() {
        val bread = phone.sets.addSet("Bread", Sound.PhoneAlarm, Vibration.STANDARD, now())
        listOf("3 Bake", "1 Mix", "2 Rise").forEach { phone.timers.addTimer(it, 600u, bread.id, now()) }
        showSets() // The only set is open when the tab opens.

        compose.onNodeWithText(context.getString(R.string.run_in_order)).performClick()

        assertEquals(listOf("1 Mix"), phone.running.running().map { it.name })
        assertEquals(listOf("2 Rise", "3 Bake"), phone.running.waiting().map { it.name })
    }

    @Test
    fun dragging_a_step_below_another_makes_it_run_after_it() {
        val bread = phone.sets.addSet("Bread", Sound.PhoneAlarm, Vibration.STANDARD, now())
        listOf("Mix", "Rise").forEach { phone.timers.addTimer(it, 600u, bread.id, now()) }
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

    private fun showSets() {
        val timers = phone.timersModel()
        val sets = SetsViewModel(phone.sets, phone.sharing, emptyFlow())
        val alarms = AlarmsViewModel(phone.alarms, phone.sets, phone.sharing, emptyFlow())
        compose.setContent { DingTheme { SetsScreen(sets, timers, alarms) } }
    }

    private fun now() = System.currentTimeMillis().toDouble()

    /** One phone's books, kept in [dir], opened the way the app opens its own. */
    private inner class Phone(val dir: File) {
        private val store = FileChangeStore(dir)
        val sharing: Sharing = Sharing.open(store, DEVICE)
        val timers: TimerBook = TimerBook.open(store, DEVICE, sharing)
        private val runBook: RunBook = RunBook.open(store, DEVICE)
        val sets: SetBook = SetBook.open(sharing, timers)
        private val alarmBook: AlarmBook = AlarmBook.open(store, DEVICE, sets)
        private val recents: RecentBook = RecentBook.open(store, DEVICE, runBook, timers)
        private val rings = Rings(context, runBook, alarmBook)
        val running = RunningTimers(runBook, rings)
        val alarms = PhoneAlarms(alarmBook, rings)

        fun timersModel() = TimersViewModel(timers, sets, running, rings, recents, sharing, emptyFlow())
    }

    private companion object {
        const val DEVICE = "screens-test"
        val SEVEN_AM: UShort = (7 * 60).toUShort()
    }
}
