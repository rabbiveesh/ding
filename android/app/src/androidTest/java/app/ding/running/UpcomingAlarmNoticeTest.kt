package app.ding.running

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.MainActivity
import app.ding.OpenedBooks
import app.ding.R
import app.ding.core.Weekday
import app.ding.ui.formatTimeOfDay
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The "Upcoming alarm" notification as the phone shows it, on an emulator. Its buttons go to
 * the app's own receiver, which acts on the app's own books, so this uses those (and takes its
 * alarms away again after).
 */
@RunWith(AndroidJUnit4::class)
class UpcomingAlarmNoticeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val books = context.applicationContext.let { (it as app.ding.DingApp).books as OpenedBooks.Ready }
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
        takeAwayAlarms()
    }

    @After
    fun takeAwayAlarms() = books.alarms.alarms().forEach { books.alarms.delete(it.alarm.id) }

    /** An alarm every day, an hour from now. */
    private fun alarmInAnHour(): UShort {
        val inAnHour = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }
        val minute = (inAnHour.get(Calendar.HOUR_OF_DAY) * 60 + inAnHour.get(Calendar.MINUTE)).toUShort()
        books.alarms.add(null, minute, Weekday.entries, null, null)
        return minute
    }

    private fun notice(): StatusBarNotification? =
        notifications.activeNotifications.firstOrNull { it.tag == UpcomingAlarmNotice.TAG }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out waiting for $what")
            Thread.sleep(100)
        }
    }

    @Test
    fun an_alarm_set_an_hour_ahead_shows_its_upcoming_notice_at_once() {
        val minute = alarmInAnHour()

        waitFor("the notice") { notice() != null }
        val shown = notice()!!.notification
        assertEquals(context.getString(R.string.upcoming_alarm), shown.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals(
            formatTimeOfDay(context, minute),
            shown.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString()
        )
        assertEquals(
            listOf(context.getString(R.string.skip_once), context.getString(R.string.open)),
            shown.actions.map { it.title.toString() }
        )
    }

    @Test
    fun skip_once_on_the_notice_skips_the_alarm_and_takes_the_notice_away() {
        alarmInAnHour()
        waitFor("the notice") { notice() != null }

        notice()!!.notification.actions.first { it.title == context.getString(R.string.skip_once) }.actionIntent.send()

        waitFor("the skip") { books.alarms.alarms().single().skippedRingMs != null }
        waitFor("the notice to go") { notice() == null }
    }

    @Test
    fun a_swiped_away_notice_stays_away() {
        alarmInAnHour()
        waitFor("the notice") { notice() != null }

        // What swiping it away does.
        notice()!!.notification.deleteIntent.send()
        notifications.cancel(UpcomingAlarmNotice.TAG, 0)
        waitFor("the swipe to be kept") { books.alarms.upcoming()?.noticeShows == false }
        books.rings.refresh()

        assertNull(notice())
    }

    @Test
    fun open_on_the_notice_opens_the_app() {
        alarmInAnHour()
        waitFor("the notice") { notice() != null }

        val open = notice()!!.notification.actions.first { it.title == context.getString(R.string.open) }.actionIntent
        // The same pending intent as the app's own "open Ding" one: the system sends it to
        // MainActivity. (Sending it from a test is refused as a background start on newer
        // Android, so this checks where it goes rather than going there.)
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
        )
        assertEquals(openApp, open)
        assertTrue(open.isActivity)
    }
}
