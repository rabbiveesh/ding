package app.ding.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.R
import app.ding.core.Sound
import app.ding.core.Vibration
import app.ding.core.alarmTimes
import app.ding.running.phoneTimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * No text is cut off, squeezed out of its lines, or pushed past the edge of what holds it, on a
 * narrow phone (360dp, as CI's emulator is) with the phone's font size set to Large, with long
 * names everywhere.
 */
@RunWith(AndroidJUnit4::class)
class NothingCutOffTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val phone = TestPhone(context)

    @After
    fun callOffEverything() = phone.callOffEverything()

    @Test
    fun the_now_tab_with_a_timer_running_and_the_number_pad_open() {
        phone.running.startOneOff(LONG_NAME, 25u * 60u)
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        show { NowScreen(timers, alarms, onOpenSync = {}) }
        compose.onNodeWithText(context.getString(R.string.minutes_short)).performClick()
        assertNothingCutOff()
    }

    @Test
    fun the_now_tab_in_alarm_mode_with_both_halves_of_the_day_offered() {
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        show { NowScreen(timers, alarms, onOpenSync = {}) }
        compose.onNodeWithText(context.getString(R.string.mode_alarm)).performClick()
        listOf("7", "3", "0").forEach { compose.onNodeWithText(it).performClick() }
        assertNothingCutOff()
    }

    @Test
    fun the_now_tab_with_the_alarm_set_card() {
        phone.sets.addSet(LONG_NAME, Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        alarms.setFromPad(alarmTimes("730", phone.now(), phoneTimeZone()).first(), LONG_NAME)
        show { NowScreen(timers, alarms, onOpenSync = {}) }
        assertNothingCutOff()
    }

    @Test
    fun say_it_with_an_alarm_understood() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.RECORD_AUDIO)
        phone.sets.addSet(LONG_NAME, Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        show { SayItScreen(timers, alarms, onDone = {}) }
        compose.onNodeWithText(context.getString(R.string.say_or_type))
            .performTextReplacement("gym 6:30 am sunday to thursday")
        assertNothingCutOff()
    }

    @Test
    fun the_now_tab_with_the_number_pad_folded() {
        phone.running.startOneOff(LONG_NAME, 90u * 60u)
        val timers = phone.timersModel()
        val alarms = phone.alarmsModel()
        show { NowScreen(timers, alarms, onOpenSync = {}) }
        assertNothingCutOff()
    }

    @Test
    fun the_sets_tab_with_a_set_open() {
        withALongSet()
        show { SetsScreen(phone.setsModel(), phone.timersModel(), phone.alarmsModel(), onShowNow = {}) }
        assertNothingCutOff()
    }

    @Test
    fun the_set_editor() {
        withALongSet()
        show { SetsScreen(phone.setsModel(), phone.timersModel(), phone.alarmsModel(), onShowNow = {}) }
        compose.onNodeWithText(context.getString(R.string.edit_set)).performClick()
        assertNothingCutOff()
    }

    @Test
    fun the_alarm_editor() {
        withALongSet()
        val sets = phone.sets.sets()
        show { AlarmEditor(existing = null, newSetId = null, sets, onSave = {}, onDelete = {}, onDismiss = {}) }
        assertNothingCutOff()
    }

    @Test
    fun the_timer_editor() {
        val timer = withALongSet()
        val sets = phone.sets.sets()
        show {
            TimerEditor(
                TimerEditing.Existing(timer),
                sets,
                onAdd = { _, _, _ -> },
                onSave = {},
                onDelete = {},
                onDismiss = {}
            )
        }
        assertNothingCutOff()
    }

    /** A set, a timer in it and an alarm, all with long names; the timer. */
    private fun withALongSet(): app.ding.core.Timer {
        val set = phone.sets.addSet(LONG_NAME, Sound.PhoneAlarm, Vibration.STANDARD, phone.now())
        phone.alarms.add(LONG_NAME, (23 * 60 + 59).toUShort(), emptyList(), set.id, null)
        return phone.timers.addTimer(LONG_NAME, 150u * 60u, set.id, phone.now())
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, LARGE_TEXT)) {
            DingTheme { Box(Modifier.width(NARROW)) { content() } }
        }
    }

    private fun assertNothingCutOff() {
        compose.waitForIdle()
        val texts = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertTrue("found no text at all", texts.isNotEmpty())
        val cutOff = texts.flatMap { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val text = layouts.joinToString { it.layoutInput.text.text }
            val sideways = node.inside(SemanticsProperties.HorizontalScrollAxisRange)
            val upAndDown = node.inside(SemanticsProperties.VerticalScrollAxisRange)
            // Scrolled wholly out of view is fine; out of view with nothing to scroll is cut off.
            val scrolledAway = node.boundsInRoot.isEmpty && (sideways || upAndDown)
            listOfNotNull(
                "\"$text\" doesn't fit its lines".takeIf { layouts.any { it.cutsOff() } },
                "\"$text\" runs past the side of what holds it".takeIf {
                    !scrolledAway && !sideways && node.boundsInRoot.width + 1f < node.size.width
                },
                "\"$text\" runs past the top or bottom of what holds it".takeIf {
                    !scrolledAway && !upAndDown && node.boundsInRoot.height + 1f < node.size.height
                }
            )
        }
        assertEquals(emptyList<String>(), cutOff)
    }

    /**
     * Whether some text is dropped or drawn past the box it was given: lines beyond its limit, more
     * height than it got, or a line wider than the box. (`hasVisualOverflow` won't do: a
     * paragraph is laid out as wide as it may grow, so it says "too wide" for nearly everything.)
     */
    private fun TextLayoutResult.cutsOff() = multiParagraph.didExceedMaxLines ||
        multiParagraph.height > size.height + 1f ||
        (0 until lineCount).any { getLineRight(it) - getLineLeft(it) > size.width + 1f }

    /** Whether a container that scrolls that way holds this node, so being partly out of view is fine. */
    private fun SemanticsNode.inside(scrolling: androidx.compose.ui.semantics.SemanticsPropertyKey<*>) =
        generateSequence(parent) { it.parent }.any { scrolling in it.config }

    private companion object {
        /** The phone's "Large" font size. */
        const val LARGE_TEXT = 1.15f
        val NARROW = 360.dp
        const val LONG_NAME = "Second rise of the sourdough before shaping"
    }
}
