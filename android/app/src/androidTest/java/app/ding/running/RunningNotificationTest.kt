package app.ding.running

import android.Manifest
import android.app.NotificationManager
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.DingApp
import app.ding.OpenedBooks
import app.ding.R
import app.ding.ui.formatLeft
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A running timer's notification as the phone shows it, on an emulator: Pause on it pauses the
 * timer, and the notification then shows it paused with Resume. Its buttons go to the app's
 * own receiver, which acts on the app's own books, so this uses those (and stops its timer after).
 */
@RunWith(AndroidJUnit4::class)
class RunningNotificationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val books = (context.applicationContext as DingApp).books as OpenedBooks.Ready
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
        stopEverything()
    }

    @After
    fun stopEverything() = books.running.running().forEach { books.running.stop(it.runId) }

    private fun shown(name: String): StatusBarNotification? = notifications.activeNotifications.firstOrNull {
        it.notification.extras.getString(NotificationCompat.EXTRA_TITLE) == name
    }

    private fun actions(name: String) = shown(name)?.notification?.actions?.map { it.title.toString() }.orEmpty()

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out waiting for $what")
            Thread.sleep(100)
        }
    }

    @Test
    fun a_running_timer_shows_dings_bell_in_the_status_bar_and_asks_to_be_a_live_update() {
        books.running.startOneOff("Tea", 240u)
        waitFor("the notification") { shown("Tea") != null }
        val shown = shown("Tea")!!

        assertEquals(R.drawable.ic_ding, shown.notification.smallIcon.resId)
        // Low importance keeps a notification's icon out of the status bar; this one is silent instead.
        val channel = notifications.getNotificationChannel(shown.notification.channelId)
        assertTrue("importance ${channel.importance}", channel.importance >= NotificationManager.IMPORTANCE_DEFAULT)
        assertEquals(null, channel.sound)
        assertEquals(false, channel.shouldVibrate())
        assertTrue(NotificationCompat.isRequestPromotedOngoing(shown.notification))
        // What the phone checks before it promotes one (ongoing, titled, no custom views, not
        // colourised): only phones with Live Updates (Android 16 on) can say.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            assertTrue(NotificationCompat.hasPromotableCharacteristics(shown.notification))
        }
    }

    @Test
    fun pause_on_a_running_timers_notification_pauses_it_and_offers_resume() {
        books.running.startOneOff("Pasta", 540u)
        val pause = context.getString(R.string.pause_timer)
        val resume = context.getString(R.string.resume_timer)
        waitFor("the notification with Pause") { pause in actions("Pasta") }

        shown("Pasta")!!.notification.actions.first { it.title == pause }.actionIntent.send()

        waitFor("the timer to pause") { books.running.running().single().paused }
        waitFor("the notification to offer Resume") { resume in actions("Pasta") }
        val text = shown("Pasta")!!.notification.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString()
        val left = books.running.running().single().leftMs
        assertEquals(context.getString(R.string.paused_left, formatLeft(left)), text)

        shown("Pasta")!!.notification.actions.first { it.title == resume }.actionIntent.send()
        waitFor("the timer to count down again") { !books.running.running().single().paused }
    }
}
