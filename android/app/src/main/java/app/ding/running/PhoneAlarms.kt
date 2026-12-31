package app.ding.running

import app.ding.core.Alarm
import app.ding.core.AlarmBook
import app.ding.core.AlarmOnPhone
import app.ding.core.AlarmsWidget
import app.ding.core.Day
import app.ding.core.Sound
import app.ding.core.Weekday

/** Alarms on this phone. The rules are the core's [AlarmBook]; every change re-sets the phone's alarm. */
class PhoneAlarms(private val book: AlarmBook, private val rings: Rings) {
    val unreadableSaves: UInt get() = book.unreadableSaves()

    fun alarms(): List<AlarmOnPhone> = book.alarms(now(), phoneTimeZone())

    /** Sets a new alarm; [onDay] is the day a one-time alarm rings on, if it was given one. */
    fun add(
        name: String?,
        minuteOfDay: UShort,
        weekdays: List<Weekday>,
        setId: String?,
        sound: Sound?,
        onDay: Day? = null
    ) = changing { book.addAlarm(name, minuteOfDay, weekdays, onDay, setId, sound, now()) }

    fun edit(alarm: Alarm) = changing { book.editAlarm(alarm, now()) }

    fun delete(id: String) = changing { book.deleteAlarm(id, now()) }

    /** Whether the alarm rings on this phone; other phones are untouched. */
    fun setRingHere(id: String, on: Boolean) = changing { book.setRingHere(id, on, now(), phoneTimeZone()) }

    /** "Skip once": the alarm's next ring doesn't happen; it rings as usual after. */
    fun skipOnce(id: String) = changing { book.skipOnce(id, now(), phoneTimeZone()) }

    /** The alarm rings at its next time after all. */
    fun undoSkip(id: String) = changing { book.undoSkip(id, now()) }

    /** The times this phone set alarms for most often lately, as one-tap picks. */
    fun learnedTimes() = book.learnedTimes(now(), phoneTimeZone())

    /** What the alarms widget shows now. */
    fun widget(): AlarmsWidget = book.alarmsWidget(now(), phoneTimeZone())

    /** The user swiped away the "Upcoming alarm" notification for the ring at [ringMs]. */
    fun dismissNotice(id: String, ringMs: Double) = changing { book.dismissNotice(id, ringMs, now()) }

    /** The next alarm to ring here, with whether its "Upcoming alarm" notification shows now. */
    fun upcoming() = book.upcoming(now(), phoneTimeZone())

    fun clashes() = book.clashes()

    fun deletedWhileEdited() = book.deletedWhileEdited()

    /** Picks one of two versions of an alarm made on two phones at once. */
    fun settle(changeId: String) = changing { book.settle(changeId, now()) }

    /** Brings back an alarm deleted on another phone while it was being changed. */
    fun restore(id: String) = changing { book.restore(id, now()) }

    fun dismiss(id: String) = changing { book.dismiss(id, now()) }

    fun snooze(id: String) = changing { book.snooze(id, now()) }

    private fun <T> changing(block: () -> T): T = block().also { rings.refresh() }

    private fun now() = System.currentTimeMillis().toDouble()
}
