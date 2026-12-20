package app.ding.ui

import android.Manifest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.MainActivity
import app.ding.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every full screen of the app, drawn edge to edge as Android draws it, keeps everything the
 * user taps clear of the status bar and the navigation bar.
 */
@RunWith(AndroidJUnit4::class)
class SafeAreaTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun assertClearOfTheSystemBars(screen: String) {
        compose.waitForIdle()
        val decor = compose.activity.window.decorView
        val bars = ViewCompat.getRootWindowInsets(decor)!!.getInsets(WindowInsetsCompat.Type.systemBars())
        assertTrue("the emulator has a navigation bar to keep clear of", bars.bottom > 0)
        val top = bars.top.toFloat()
        val bottom = (decor.height - bars.bottom).toFloat()
        val tappable = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .fetchSemanticsNodes()
            .map { it.boundsInWindow }
            .filter { it.height > 0f }
        assertTrue("found something to tap on $screen", tappable.isNotEmpty())
        val under = tappable.filter { it.bottom > bottom + 0.5f || it.top < top - 0.5f }
        assertEquals("on $screen, under the system bars", emptyList<Any>(), under)
    }

    @Test
    fun the_now_tab() = assertClearOfTheSystemBars("Now")

    @Test
    fun the_sets_tab() {
        compose.onNodeWithText(context.getString(Tab.SETS.label).uppercase(), substring = true).performClick()
        assertClearOfTheSystemBars("Sets")
    }

    @Test
    fun say_it() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        compose.onNodeWithContentDescription(context.getString(R.string.say_it)).performClick()
        compose.onNodeWithText(context.getString(R.string.set_alarm)).fetchSemanticsNode()
        assertClearOfTheSystemBars("Say it")
    }

    @Test
    fun sync() {
        compose.onNodeWithContentDescription(context.getString(R.string.sync)).performClick()
        assertClearOfTheSystemBars("Sync")
    }
}
