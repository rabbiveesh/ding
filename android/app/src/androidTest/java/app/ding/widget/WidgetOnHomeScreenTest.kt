package app.ding.widget

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.DingApp
import app.ding.OpenedBooks
import app.ding.R
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The timers widget as a home screen shows it: bound to a real widget host in an activity
 * on screen, drawn by the system from what the app sends, and tapped. Its buttons act on
 * the app's own books, so this uses those (and takes what it made away again after).
 */
@RunWith(AndroidJUnit4::class)
class WidgetOnHomeScreenTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val books = (context.applicationContext as DingApp).books as OpenedBooks.Ready
    private val host = AppWidgetHost(context, HOST_ID)
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    @Before
    fun clearAndAllowBinding() {
        // What a launcher is allowed to do: put a widget on its screen.
        // (Waits for the command to finish by reading all it prints.)
        val user = android.os.Process.myUserHandle().hashCode()
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(
                "appwidget grantbind --package ${context.packageName} --user $user"
            )
        ).use { it.readBytes() }
        takeAwayEverything()
    }

    @After
    fun takeAwayEverything() {
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) host.deleteAppWidgetId(widgetId)
        host.stopListening()
        books.running.running().forEach { books.running.stop(it.runId) }
        books.timers.timers().forEach { books.timers.deleteTimer(it.id, System.currentTimeMillis().toDouble()) }
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out waiting for $what")
            Thread.sleep(100)
        }
    }

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun find(view: View, text: String): View? = when {
        view is TextView && view.text.toString() == text -> view
        view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it), text) }
        else -> null
    }

    @Test
    fun tapping_a_timer_on_the_widget_starts_it_and_the_widget_turns_into_its_countdown() {
        books.timers.addTimer("Eggs", 420u, null, System.currentTimeMillis().toDouble())
        val manager = AppWidgetManager.getInstance(context)
        widgetId = host.allocateAppWidgetId()
        assertTrue(
            "binding the widget",
            manager.bindAppWidgetIdIfAllowed(widgetId, ComponentName(context, DingWidgetReceiver::class.java))
        )
        host.startListening()
        lateinit var shown: AppWidgetHostView
        val screen = ActivityScenario.launch(ComponentActivity::class.java)
        screen.onActivity { activity ->
            shown = host.createView(activity, widgetId, manager.getAppWidgetInfo(widgetId))
            activity.setContentView(shown)
        }
        DingWidgets.update(context)

        waitFor("the widget to show Eggs") { onMain { "Eggs" in texts(shown) } }
        onMain {
            var key: View? = find(shown, "Eggs")
            while (key != null && !key.hasOnClickListeners()) key = key.parent as? View
            key!!.performClick()
        }

        waitFor("Eggs to start") { books.running.running().any { it.name == "Eggs" } }
        val stop = context.getString(R.string.stop_timer)
        waitFor("the widget to redraw with Stop") { onMain { stop in texts(shown) } }
        screen.close()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private companion object {
        const val HOST_ID = 4242
    }
}
