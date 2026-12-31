//! This device's alarms: the shared alarms in their change log, and this phone's own state
//! for each (whether it rings here, what has rung) in a log of its own that is never shared.

use std::sync::Arc;

use change_graph::Edit;
use jiff::tz::TimeZone;

use crate::alarm_here::{
    alarms_here, dismiss_edits, missed_edits, next_ring_here, notice_shows, ring_here_edits,
    ringing_since, snooze_edits, AlarmRules, HereEdit,
};
use crate::alarm_times::{learned_times, AlarmTime, LearnRules};
use crate::alarms::{
    alarm_clashes, alarm_edits, alarms, alarms_deleted_while_edited, checked, day_passed_edits,
    goes_after_ringing, next_ring, skip_edits, skipped_ring, unskip_edits, Alarm, AlarmClash,
    AlarmEdit, AlarmError, Day,
};
use crate::error::DingError;
use crate::log::{edits_of, Log};
use crate::ring::{ring_with, Ring, Sound};
use crate::runs::Weekday;
use crate::set_book::SetBook;
use crate::sharing::{hidden_placed, made_by};
use crate::store::ChangeStore;
use crate::stored::{ALARMS, ALARMS_HERE};
use crate::widget::{alarms_widget, AlarmsWidget};

/// An alarm with what it means on this phone.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct AlarmOnPhone {
    pub alarm: Alarm,
    /// Whether it rings on this phone: switched on here, with a ring still to come or ringing
    /// now. A one-time alarm that has rung (and stays, being in a set) is off until switched
    /// on again.
    pub ring_here: bool,
    /// When it next rings here, if it does.
    pub next_ring_ms: Option<f64>,
    /// When the ring the user skipped would have been, while that is still to come.
    pub skipped_ring_ms: Option<f64>,
    /// Whether it has a ring to skip: it repeats (one that rings once is switched off instead).
    pub can_skip: bool,
}

/// The next alarm to ring on this phone, for its "Upcoming alarm" notification.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct UpcomingAlarm {
    pub alarm: AlarmOnPhone,
    /// When it rings.
    pub ring_ms: f64,
    /// When its notification shows: a while before it rings.
    pub notify_at_ms: f64,
    /// Whether its notification shows now: it is within that while and the user hasn't
    /// swiped it away.
    pub notice_shows: bool,
}

/// An alarm ringing now on this phone.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct RingingAlarm {
    pub alarm_id: String,
    pub name: Option<String>,
    pub minute_of_day: u16,
    /// When this ring started (its time, or the end of a snooze).
    pub since_ms: f64,
    pub ring: Ring,
}

/// This device's alarms.
#[derive(uniffi::Object)]
pub struct AlarmBook {
    alarms: Log<AlarmEdit>,
    here: Log<HereEdit>,
    sets: Arc<SetBook>,
    rules: AlarmRules,
}

#[uniffi::export]
impl AlarmBook {
    /// Reads the stored alarms and this phone's own state for them. `sets` give alarms
    /// their sounds. Times are milliseconds since the epoch; `time_zone` is the phone's
    /// time zone name (e.g. "Europe/London").
    #[uniffi::constructor]
    pub fn open(
        store: Arc<dyn ChangeStore>,
        device: String,
        sets: Arc<SetBook>,
    ) -> Result<Arc<Self>, DingError> {
        Ok(Arc::new(AlarmBook {
            alarms: Log::open(store.clone(), ALARMS, device.clone())?,
            here: Log::open(store, ALARMS_HERE, device)?,
            sets,
            rules: AlarmRules::default(),
        }))
    }

    /// How many stored saves of alarms this app couldn't read.
    pub fn unreadable_saves(&self) -> u32 {
        self.alarms.unreadable() + self.here.unreadable()
    }

    /// Takes in saves that arrived in storage from elsewhere (through sync).
    pub fn reload(&self) -> Result<(), DingError> {
        self.alarms.reload()?;
        self.here.reload()
    }

    /// Alarms changed in the same way on two phones that hadn't seen each other's change.
    pub fn clashes(&self) -> Vec<AlarmClash> {
        self.alarms.read(alarm_clashes)
    }

    /// Alarms deleted on one phone while another was still changing them, as they were:
    /// the user decides whether they stay deleted.
    pub fn deleted_while_edited(&self) -> Vec<Alarm> {
        self.alarms.read(alarms_deleted_while_edited)
    }

    /// Settles a clash on the version `change_id` made.
    pub fn settle(&self, change_id: String, at_ms: f64) -> Result<(), DingError> {
        self.alarms.settle(&change_id, at_ms)
    }

    /// Brings back an alarm that was deleted while it was being changed elsewhere.
    pub fn restore(&self, alarm_id: String, at_ms: f64) -> Result<(), DingError> {
        self.alarms.restore(&alarm_id, at_ms)
    }

    /// Every alarm, by time of day, with whether and when it next rings here.
    pub fn alarms(&self, now_ms: f64, time_zone: String) -> Vec<AlarmOnPhone> {
        let tz = zone(&time_zone);
        let here = self.here.read(alarms_here);
        self.shown()
            .into_iter()
            .map(|alarm| {
                let mine = here.get(&alarm.id).cloned().unwrap_or_default();
                let next_ring_ms = next_ring_here(&alarm, &mine, now_ms, &tz);
                AlarmOnPhone {
                    ring_here: next_ring_ms.is_some()
                        || ringing_since(&alarm, &mine, now_ms, &tz).is_some(),
                    next_ring_ms,
                    skipped_ring_ms: skipped_ring(&alarm, now_ms, &tz),
                    can_skip: !alarm.weekdays.is_empty(),
                    alarm,
                }
            })
            .collect()
    }

    /// Saves a new alarm. This phone, having made it, rings for it. `on_day` is the day a
    /// one-time alarm rings on, if it was given one ("next Friday").
    #[allow(clippy::too_many_arguments)]
    pub fn add_alarm(
        &self,
        name: Option<String>,
        minute_of_day: u16,
        weekdays: Vec<Weekday>,
        on_day: Option<Day>,
        set_id: Option<String>,
        sound: Option<Sound>,
        at_ms: f64,
    ) -> Result<Alarm, DingError> {
        let alarm = checked(Alarm {
            id: uuid::Uuid::new_v4().to_string(),
            name,
            minute_of_day,
            weekdays,
            set_id,
            sound,
            armed_at_ms: at_ms,
            skipped_on: None,
            on_day,
        })?;
        // This phone's part first: if the alarm itself then fails to save, what is left
        // is state for an alarm that doesn't exist, which nothing reads.
        self.save_here(&alarm.id, ring_here_edits(true, at_ms), at_ms)?;
        self.alarms.save(at_ms, |_| {
            Ok((edits_of(&alarm.id, alarm_edits(None, &alarm, at_ms)), ()))
        })?;
        Ok(alarm)
    }

    /// Saves changes to an alarm. Changing its time or days sets it afresh.
    pub fn edit_alarm(&self, alarm: Alarm, at_ms: f64) -> Result<Alarm, DingError> {
        let alarm = checked(alarm)?;
        self.alarms.save(at_ms, |changes| {
            let before = alarms(changes)
                .into_iter()
                .find(|a| a.id == alarm.id)
                .ok_or_else(|| AlarmError::Gone(alarm.id.clone()))?;
            Ok((
                edits_of(&alarm.id, alarm_edits(Some(&before), &alarm, at_ms)),
                (),
            ))
        })?;
        Ok(self
            .alarms
            .read(alarms)
            .into_iter()
            .find(|a| a.id == alarm.id)
            .unwrap_or(alarm))
    }

    pub fn delete_alarm(&self, id: String, at_ms: f64) -> Result<(), DingError> {
        self.alarms
            .save(at_ms, |_| Ok((edits_of(&id, [Edit::Deleted(true)]), ())))
    }

    /// "Skip once": the alarm's next ring doesn't happen; it stays on and rings as usual
    /// after. That is its next ring on this phone, or where it doesn't ring here, its next
    /// time. Skipping is about the alarm itself, so every phone it rings on skips it.
    pub fn skip_once(&self, id: String, now_ms: f64, time_zone: String) -> Result<(), DingError> {
        let tz = zone(&time_zone);
        let here = self.here.read(alarms_here);
        self.alarms.save(now_ms, |changes| {
            let alarm = alarms(changes)
                .into_iter()
                .find(|a| a.id == id)
                .ok_or_else(|| AlarmError::Gone(id.clone()))?;
            let mine = here.get(&id).cloned().unwrap_or_default();
            let next = if mine.ring_here {
                next_ring_here(&alarm, &mine, now_ms, &tz)
            } else {
                next_ring(&alarm, alarm.armed_at_ms, now_ms, &tz)
            };
            let edits = match next {
                Some(ring_ms) => skip_edits(&alarm, ring_ms, &tz)?,
                None => Vec::new(),
            };
            Ok((edits_of(&id, edits), ()))
        })
    }

    /// Undoes "Skip once": the alarm rings at its next time after all.
    pub fn undo_skip(&self, id: String, at_ms: f64) -> Result<(), DingError> {
        self.alarms
            .save(at_ms, |_| Ok((edits_of(&id, unskip_edits()), ())))
    }

    /// The next alarm to ring on this phone after `now_ms`, with when its "Upcoming alarm"
    /// notification shows.
    pub fn upcoming(&self, now_ms: f64, time_zone: String) -> Option<UpcomingAlarm> {
        let here = self.here.read(alarms_here);
        let lead = self.rules.upcoming_ms;
        self.alarms(now_ms, time_zone)
            .into_iter()
            .filter_map(|alarm| Some((alarm.next_ring_ms?, alarm)))
            .min_by(|a, b| a.0.total_cmp(&b.0))
            .map(|(ring_ms, alarm)| {
                let mine = here.get(&alarm.alarm.id).cloned().unwrap_or_default();
                UpcomingAlarm {
                    notice_shows: notice_shows(&mine, ring_ms, lead, now_ms),
                    alarm,
                    ring_ms,
                    notify_at_ms: ring_ms - lead,
                }
            })
    }

    /// The times of day this phone set alarms for most often lately, as one-time alarms set
    /// now: one-tap picks on the pad in Alarm mode.
    pub fn learned_times(&self, now_ms: f64, time_zone: String) -> Vec<AlarmTime> {
        let tz = zone(&time_zone);
        let device = self.alarms.device().to_string();
        self.alarms
            .read(|changes| learned_times(changes, &device, LearnRules::default(), now_ms, &tz))
    }

    /// What the alarms widget shows at `now_ms`: the next alarm to ring here and the one after.
    pub fn alarms_widget(&self, now_ms: f64, time_zone: String) -> AlarmsWidget {
        let tz = zone(&time_zone);
        alarms_widget(&self.alarms(now_ms, time_zone), now_ms, &tz)
    }

    /// The user swiped away the "Upcoming alarm" notification for the alarm's ring at
    /// `ring_ms`: it stays away for that ring. Only this phone is affected.
    pub fn dismiss_notice(&self, id: String, ring_ms: f64, at_ms: f64) -> Result<(), DingError> {
        self.save_here(&id, vec![HereEdit::NoticeDismissedFor(ring_ms)], at_ms)
    }

    /// Switches ringing for an alarm on this phone on or off. Only this phone is affected,
    /// except that switching on a one-time alarm whose day has passed drops that day, so it
    /// rings at its next time of day (the day is past for every phone).
    pub fn set_ring_here(
        &self,
        id: String,
        on: bool,
        at_ms: f64,
        time_zone: String,
    ) -> Result<(), DingError> {
        if on {
            let tz = zone(&time_zone);
            self.alarms.save(at_ms, |changes| {
                let edits = alarms(changes)
                    .into_iter()
                    .find(|a| a.id == id)
                    .map(|alarm| day_passed_edits(&alarm, at_ms, &tz))
                    .unwrap_or_default();
                Ok((edits_of(&id, edits), ()))
            })?;
        }
        self.save_here(&id, ring_here_edits(on, at_ms), at_ms)
    }

    /// The alarms ringing on this phone at `now_ms`.
    pub fn ringing(&self, now_ms: f64, time_zone: String) -> Vec<RingingAlarm> {
        let tz = zone(&time_zone);
        let here = self.here.read(alarms_here);
        let sets = self.sets.sets();
        self.shown()
            .into_iter()
            .filter_map(|alarm| {
                let mine = here.get(&alarm.id)?;
                let since_ms = ringing_since(&alarm, mine, now_ms, &tz)?;
                Some(RingingAlarm {
                    ring: ring_with(alarm.sound.as_ref(), alarm.set_id.as_deref(), &sets),
                    alarm_id: alarm.id,
                    name: alarm.name,
                    minute_of_day: alarm.minute_of_day,
                    since_ms,
                })
            })
            .collect()
    }

    /// When the next alarm rings on this phone after `now_ms`, if any does.
    pub fn next_ring_ms(&self, now_ms: f64, time_zone: String) -> Option<f64> {
        self.alarms(now_ms, time_zone)
            .into_iter()
            .filter_map(|alarm| alarm.next_ring_ms)
            .min_by(f64::total_cmp)
    }

    /// At start-up: skips rings missed by more than half an hour while the phone was off,
    /// so they don't ring hours late.
    pub fn skip_missed(&self, now_ms: f64, time_zone: String) -> Result<(), DingError> {
        let tz = zone(&time_zone);
        let here = self.here.read(alarms_here);
        for alarm in self.shown() {
            let Some(mine) = here.get(&alarm.id) else {
                continue;
            };
            if let Some(edits) = missed_edits(&alarm, mine, self.rules, now_ms, &tz) {
                self.save_here(&alarm.id, edits, now_ms)?;
                self.gone_after_ringing(&alarm.id, now_ms)?;
            }
        }
        Ok(())
    }

    /// Stops an alarm ringing on this phone until its next time. A one-time alarm in no set
    /// has then done its job and deletes itself.
    pub fn dismiss(&self, id: String, now_ms: f64) -> Result<(), DingError> {
        self.save_here(&id, dismiss_edits(now_ms), now_ms)?;
        self.gone_after_ringing(&id, now_ms)
    }

    /// Stops an alarm ringing on this phone for a while (ten minutes), then rings again.
    pub fn snooze(&self, id: String, now_ms: f64) -> Result<(), DingError> {
        self.save_here(&id, snooze_edits(self.rules, now_ms), now_ms)
    }
}

impl AlarmBook {
    /// The alarms the user sees (and that ring): not in a set hidden from them, nor moved
    /// out of a shared set by the other person.
    fn shown(&self) -> Vec<Alarm> {
        let all = self.alarms.read(alarms);
        let sharing = self.sets.sharing();
        let Some(viewer) = sharing.viewer() else {
            return all;
        };
        let (sets, hidden_sets) = sharing.set_view();
        let placed = self
            .alarms
            .read(|changes| made_by(changes, |e| matches!(e, AlarmEdit::SetId(_))));
        all.into_iter()
            .filter(|a| {
                let by = placed.get(&a.id).map(String::as_str);
                !hidden_placed(a.set_id.as_deref(), by, &sets, &hidden_sets, &viewer)
            })
            .collect()
    }

    /// Deletes the alarm if it is one that goes once it has rung.
    fn gone_after_ringing(&self, id: &str, at_ms: f64) -> Result<(), DingError> {
        let goes = self
            .alarms
            .read(alarms)
            .iter()
            .any(|a| a.id == id && goes_after_ringing(a));
        if goes {
            self.delete_alarm(id.to_string(), at_ms)?;
        }
        Ok(())
    }

    fn save_here(&self, id: &str, edits: Vec<HereEdit>, at_ms: f64) -> Result<(), DingError> {
        self.here.save(at_ms, |_| {
            Ok((edits_of(id, edits.into_iter().map(Edit::Set)), ()))
        })
    }
}

/// The phone's time zone by name; the phone's own setting if the name is unknown.
fn zone(name: &str) -> TimeZone {
    TimeZone::get(name).unwrap_or_else(|_| TimeZone::system())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ring::Vibration;
    use crate::store::memory::MemoryStore;
    use crate::timer_book::TimerBook;

    const MINUTE: f64 = 60_000.0;
    const SEVEN: f64 = 7.0 * 60.0 * MINUTE;
    const UTC: &str = "UTC";

    fn open(store: Arc<MemoryStore>, device: &str) -> (Arc<SetBook>, Arc<AlarmBook>) {
        let timers = TimerBook::alone(store.clone(), device);
        let sets = SetBook::open(timers.sharing(), timers).unwrap();
        let alarms = AlarmBook::open(store, device.to_string(), sets.clone()).unwrap();
        (sets, alarms)
    }

    fn add_seven(alarms: &AlarmBook, set_id: Option<String>) -> Alarm {
        alarms
            .add_alarm(
                Some("Wake".to_string()),
                7 * 60,
                Weekday::all(),
                None,
                set_id,
                None,
                0.0,
            )
            .unwrap()
    }

    #[test]
    fn a_new_alarm_rings_on_the_phone_that_made_it_even_after_reopening_the_app() {
        let store = Arc::new(MemoryStore::default());
        let (_, alarms) = open(store.clone(), "phone");
        let wake = add_seven(&alarms, None);

        let (_, reopened) = open(store, "phone");
        let listed = reopened.alarms(0.0, UTC.to_string());
        assert_eq!(listed[0].alarm, wake);
        assert!(listed[0].ring_here);
        assert_eq!(listed[0].next_ring_ms, Some(SEVEN));
        assert_eq!(
            reopened.ringing(SEVEN, UTC.to_string())[0].alarm_id,
            wake.id
        );
    }

    #[test]
    fn whether_an_alarm_rings_here_is_kept_apart_from_the_alarm_itself() {
        let store = Arc::new(MemoryStore::default());
        let (_, alarms) = open(store.clone(), "phone");
        add_seven(&alarms, None);
        let keys: Vec<String> = store.0.lock().unwrap().keys().cloned().collect();
        assert!(keys.iter().any(|k| k.starts_with(ALARMS_HERE)));
        let shared = keys.iter().filter(|k| k.starts_with(ALARMS)).count();
        assert_eq!(shared, 1, "the alarm alone, one save: {keys:?}");
    }

    #[test]
    fn an_alarm_from_another_phone_shows_here_but_doesnt_ring_until_switched_on() {
        let store = Arc::new(MemoryStore::default());
        let (_, theirs) = open(store.clone(), "their-phone");
        let wake = add_seven(&theirs, None);
        // Pretend the other phone's own state never left it.
        store
            .0
            .lock()
            .unwrap()
            .retain(|key, _| !key.starts_with(ALARMS_HERE));

        let (_, mine) = open(store, "my-phone");
        assert!(!mine.alarms(0.0, UTC.to_string())[0].ring_here);
        assert!(mine.ringing(SEVEN, UTC.to_string()).is_empty());
        mine.set_ring_here(wake.id, true, 0.0, UTC.to_string())
            .unwrap();
        assert_eq!(mine.ringing(SEVEN, UTC.to_string()).len(), 1);
    }

    #[test]
    fn an_alarm_in_a_set_rings_with_the_sets_sound() {
        let (sets, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let chime = Sound::Bundled {
            id: "chime".to_string(),
        };
        let mornings = sets
            .add_set("Mornings".to_string(), chime.clone(), Vibration::Long, 0.0)
            .unwrap();
        add_seven(&alarms, Some(mornings.id));
        let ring = &alarms.ringing(SEVEN, UTC.to_string())[0].ring;
        assert_eq!(ring.sound, chime);
        assert_eq!(ring.vibration, Vibration::Long);
    }

    #[test]
    fn dismissing_an_alarm_stops_it_until_tomorrow() {
        let (_, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let wake = add_seven(&alarms, None);
        alarms.dismiss(wake.id, SEVEN + MINUTE).unwrap();
        assert!(alarms
            .ringing(SEVEN + 2.0 * MINUTE, UTC.to_string())
            .is_empty());
        assert_eq!(
            alarms.next_ring_ms(SEVEN + 2.0 * MINUTE, UTC.to_string()),
            Some(SEVEN + 24.0 * 60.0 * MINUTE)
        );
    }

    #[test]
    fn an_alarm_missed_while_the_phone_was_off_doesnt_ring_hours_late() {
        let (_, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        add_seven(&alarms, None);
        let noon = SEVEN + 5.0 * 60.0 * MINUTE;
        alarms.skip_missed(noon, UTC.to_string()).unwrap();
        assert!(alarms.ringing(noon, UTC.to_string()).is_empty());
    }

    #[test]
    fn a_deleted_alarm_neither_shows_nor_rings() {
        let (_, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let wake = add_seven(&alarms, None);
        alarms.delete_alarm(wake.id, 1.0).unwrap();
        assert!(alarms.alarms(0.0, UTC.to_string()).is_empty());
        assert!(alarms.ringing(SEVEN, UTC.to_string()).is_empty());
        assert_eq!(alarms.next_ring_ms(0.0, UTC.to_string()), None);
    }

    const DAY: f64 = 24.0 * 60.0 * MINUTE;

    #[test]
    fn skip_once_skips_tomorrows_ring_on_every_phone_and_undo_brings_it_back() {
        let store = Arc::new(MemoryStore::default());
        let (_, alarms) = open(store.clone(), "phone");
        let wake = add_seven(&alarms, None);
        alarms
            .skip_once(wake.id.clone(), MINUTE, UTC.to_string())
            .unwrap();
        let listed = &alarms.alarms(MINUTE, UTC.to_string())[0];
        assert_eq!(listed.skipped_ring_ms, Some(SEVEN));
        assert_eq!(listed.next_ring_ms, Some(SEVEN + DAY));
        assert!(alarms.ringing(SEVEN, UTC.to_string()).is_empty());

        // The skip is part of the alarm, so another phone that rings it skips it too.
        let (_, other) = open(store, "other-phone");
        other
            .set_ring_here(wake.id.clone(), true, MINUTE, UTC.to_string())
            .unwrap();
        assert!(other.ringing(SEVEN, UTC.to_string()).is_empty());
        assert_eq!(
            other.ringing(SEVEN + DAY, UTC.to_string())[0].alarm_id,
            wake.id
        );

        alarms.undo_skip(wake.id, 2.0 * MINUTE).unwrap();
        let listed = &alarms.alarms(2.0 * MINUTE, UTC.to_string())[0];
        assert_eq!(listed.skipped_ring_ms, None);
        assert_eq!(listed.next_ring_ms, Some(SEVEN));
    }

    #[test]
    fn the_upcoming_alarm_notification_shows_two_hours_before_the_next_ring() {
        let (_, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let wake = add_seven(&alarms, None);
        let upcoming = alarms.upcoming(MINUTE, UTC.to_string()).unwrap();
        assert_eq!(upcoming.alarm.alarm.id, wake.id);
        assert_eq!(upcoming.ring_ms, SEVEN);
        assert_eq!(upcoming.notify_at_ms, SEVEN - 120.0 * MINUTE);
        assert!(upcoming.alarm.can_skip);

        alarms.skip_once(wake.id, MINUTE, UTC.to_string()).unwrap();
        let upcoming = alarms.upcoming(MINUTE, UTC.to_string()).unwrap();
        assert_eq!(
            upcoming.ring_ms,
            SEVEN + DAY,
            "after skipping, it's the next one"
        );
    }

    #[test]
    fn a_one_time_alarm_in_no_set_deletes_itself_once_dismissed_but_one_in_a_set_stays() {
        let (sets, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let once = alarms
            .add_alarm(None, 7 * 60, vec![], None, None, None, 0.0)
            .unwrap();
        let mornings = sets
            .add_set(
                "Mornings".to_string(),
                Sound::PhoneAlarm,
                crate::ring::Vibration::Standard,
                0.0,
            )
            .unwrap();
        let kept = alarms
            .add_alarm(None, 7 * 60, vec![], None, Some(mornings.id), None, 0.0)
            .unwrap();
        alarms.dismiss(once.id.clone(), SEVEN + MINUTE).unwrap();
        alarms.dismiss(kept.id.clone(), SEVEN + MINUTE).unwrap();
        let left: Vec<String> = alarms
            .alarms(SEVEN + MINUTE, UTC.to_string())
            .into_iter()
            .map(|a| a.alarm.id)
            .collect();
        assert_eq!(left, vec![kept.id]);
    }

    fn one_time_in_a_set(sets: &SetBook, alarms: &AlarmBook, on_day: Option<Day>) -> Alarm {
        let mornings = sets
            .add_set(
                "Mornings".to_string(),
                Sound::PhoneAlarm,
                crate::ring::Vibration::Standard,
                0.0,
            )
            .unwrap();
        alarms
            .add_alarm(None, 7 * 60, vec![], on_day, Some(mornings.id), None, 0.0)
            .unwrap()
    }

    fn on_here(alarms: &AlarmBook, id: &str, now_ms: f64) -> bool {
        alarms
            .alarms(now_ms, UTC.to_string())
            .into_iter()
            .find(|a| a.alarm.id == id)
            .unwrap()
            .ring_here
    }

    #[test]
    fn a_one_time_alarm_in_a_set_switches_itself_off_once_it_has_rung() {
        let (sets, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let once = one_time_in_a_set(&sets, &alarms, None);
        assert!(on_here(&alarms, &once.id, MINUTE));
        // Still on while it rings, so the switch doesn't flip under the user's finger.
        assert!(on_here(&alarms, &once.id, SEVEN + MINUTE));
        alarms.dismiss(once.id.clone(), SEVEN + MINUTE).unwrap();
        assert!(!on_here(&alarms, &once.id, SEVEN + MINUTE));
    }

    #[test]
    fn a_one_time_alarm_in_a_set_missed_while_the_phone_was_off_is_off_too() {
        let (sets, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let once = one_time_in_a_set(&sets, &alarms, None);
        let later = SEVEN + 60.0 * MINUTE;
        alarms.skip_missed(later, UTC.to_string()).unwrap();
        assert!(!on_here(&alarms, &once.id, later));
    }

    #[test]
    fn switching_a_rung_one_time_alarm_back_on_rings_it_at_its_next_time() {
        let (sets, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let once = one_time_in_a_set(&sets, &alarms, None);
        alarms.dismiss(once.id.clone(), SEVEN + MINUTE).unwrap();
        let noon = 12.0 * 60.0 * MINUTE;
        alarms
            .set_ring_here(once.id.clone(), true, noon, UTC.to_string())
            .unwrap();
        assert!(on_here(&alarms, &once.id, noon));
        assert_eq!(
            alarms.next_ring_ms(noon, UTC.to_string()),
            Some(DAY + SEVEN)
        );
    }

    #[test]
    fn switching_back_on_a_one_time_alarm_whose_day_has_passed_rings_it_at_its_next_time() {
        let (sets, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        // 1 January 1970 is the day the clock starts on in these tests.
        let first = Day {
            year: 1970,
            month: 1,
            day: 2,
        };
        let once = one_time_in_a_set(&sets, &alarms, Some(first));
        alarms
            .dismiss(once.id.clone(), DAY + SEVEN + MINUTE)
            .unwrap();
        let later = 3.0 * DAY;
        assert!(!on_here(&alarms, &once.id, later));
        alarms
            .set_ring_here(once.id.clone(), true, later, UTC.to_string())
            .unwrap();
        assert!(on_here(&alarms, &once.id, later));
        assert_eq!(
            alarms.next_ring_ms(later, UTC.to_string()),
            Some(later + SEVEN)
        );
    }

    #[test]
    fn a_one_time_alarm_missed_while_the_phone_was_off_goes_too() {
        let (_, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        alarms
            .add_alarm(None, 7 * 60, vec![], None, None, None, 0.0)
            .unwrap();
        alarms
            .skip_missed(SEVEN + 60.0 * MINUTE, UTC.to_string())
            .unwrap();
        assert!(alarms
            .alarms(SEVEN + 60.0 * MINUTE, UTC.to_string())
            .is_empty());
    }

    #[test]
    fn an_alarm_set_less_than_two_hours_ahead_shows_its_notice_at_once_until_swiped_away() {
        let (_, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let wake = add_seven(&alarms, None);
        let early = SEVEN - 150.0 * MINUTE;
        assert!(
            !alarms
                .upcoming(early, UTC.to_string())
                .unwrap()
                .notice_shows
        );
        let hour_before = SEVEN - 60.0 * MINUTE;
        assert!(
            alarms
                .upcoming(hour_before, UTC.to_string())
                .unwrap()
                .notice_shows
        );

        alarms.dismiss_notice(wake.id, SEVEN, hour_before).unwrap();
        assert!(
            !alarms
                .upcoming(hour_before, UTC.to_string())
                .unwrap()
                .notice_shows
        );
        // The next day's ring gets its own notice.
        assert!(
            alarms
                .upcoming(SEVEN + DAY - 60.0 * MINUTE, UTC.to_string())
                .unwrap()
                .notice_shows
        );
    }

    #[test]
    fn unskipping_within_two_hours_brings_the_notice_back_at_once() {
        let (_, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        let wake = add_seven(&alarms, None);
        let hour_before = SEVEN - 60.0 * MINUTE;
        alarms
            .skip_once(wake.id.clone(), hour_before, UTC.to_string())
            .unwrap();
        assert!(
            !alarms
                .upcoming(hour_before, UTC.to_string())
                .unwrap()
                .notice_shows
        );
        alarms.undo_skip(wake.id, hour_before).unwrap();
        let upcoming = alarms.upcoming(hour_before, UTC.to_string()).unwrap();
        assert_eq!(upcoming.ring_ms, SEVEN);
        assert!(upcoming.notice_shows);
    }

    #[test]
    fn the_times_set_most_often_come_back_as_picks_even_from_alarms_that_deleted_themselves() {
        let (_, alarms) = open(Arc::new(MemoryStore::default()), "phone");
        // 6:40 three times (one-time alarms that went after ringing), 7:30 once.
        for day in 0..3 {
            let at = f64::from(day) * DAY;
            let once = alarms
                .add_alarm(None, 6 * 60 + 40, vec![], None, None, None, at)
                .unwrap();
            alarms.dismiss(once.id, at + 7.0 * 60.0 * MINUTE).unwrap();
        }
        alarms
            .add_alarm(None, 7 * 60 + 30, vec![], None, None, None, 3.0 * DAY)
            .unwrap();
        let picks: Vec<u16> = alarms
            .learned_times(3.0 * DAY + MINUTE, UTC.to_string())
            .into_iter()
            .map(|t| t.minute_of_day)
            .collect();
        assert_eq!(picks, vec![6 * 60 + 40, 7 * 60 + 30]);
    }

    #[test]
    fn another_phones_alarm_times_dont_become_picks_here() {
        let store = Arc::new(MemoryStore::default());
        let (_, theirs) = open(store.clone(), "their-phone");
        theirs
            .add_alarm(None, 5 * 60, vec![], None, None, None, 0.0)
            .unwrap();
        let (_, mine) = open(store, "my-phone");
        assert!(mine.learned_times(MINUTE, UTC.to_string()).is_empty());
    }
}
