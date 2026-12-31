//! Alarms: a time of day, optionally repeating on chosen weekdays, in the change log; and
//! the rules for when one rings. Whether an alarm rings on a phone, and what that phone has
//! already rung, is that phone's own business (`AlarmHere`), kept apart and never shared.

use change_graph::{merge, Change, Edit, Record};
use jiff::civil::Date;
use jiff::tz::TimeZone;
use jiff::Timestamp;
use serde::{Deserialize, Serialize};

use crate::error::UserFacing;
use crate::ring::Sound;
use crate::runs::Weekday;
use crate::versions::{clashes, deleted_while_edited};

/// An alarm, as the app shows it.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct Alarm {
    pub id: String,
    pub name: Option<String>,
    /// When it rings: minutes after local midnight (0 to 1439).
    pub minute_of_day: u16,
    /// The days it repeats on, Monday first; none means it rings once.
    pub weekdays: Vec<Weekday>,
    pub set_id: Option<String>,
    /// Its own sound, instead of its set's.
    pub sound: Option<Sound>,
    /// When it was set (or its time or days last changed): it rings only after this.
    pub armed_at_ms: f64,
    /// The local day whose ring the user chose to skip ("Skip once"), if any. Only a ring
    /// still to come matters: once that day is past, the alarm simply rings as before.
    pub skipped_on: Option<Day>,
    /// For an alarm that rings once: the local day it rings on ("next Friday"). None rings at
    /// the first time of day after it was set. An alarm that repeats has none.
    pub on_day: Option<Day>,
}

/// A day on the calendar, in the phone's local time.
#[derive(uniffi::Record, Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
pub struct Day {
    pub year: i16,
    /// 1 (January) to 12.
    pub month: u8,
    /// 1 to 31.
    pub day: u8,
}

impl From<Date> for Day {
    fn from(date: Date) -> Self {
        Day {
            year: date.year(),
            month: date.month() as u8,
            day: date.day() as u8,
        }
    }
}

impl Day {
    fn date(self) -> Option<Date> {
        Date::new(self.year, self.month as i8, self.day as i8).ok()
    }
}

/// One field of an alarm, set to a new value.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum AlarmEdit {
    Name(Option<String>),
    MinuteOfDay(u16),
    Weekdays(Vec<Weekday>),
    SetId(Option<String>),
    Sound(Option<Sound>),
    ArmedAt(f64),
    /// "Skip once": the day whose ring is skipped, or none to ring as usual. A user decision
    /// about the alarm itself, so it syncs like the alarm (unlike dismiss and snooze).
    SkippedOn(Option<Day>),
    /// The day a one-time alarm rings on, or none for the first time of day after it was set.
    OnDay(Option<Day>),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum AlarmField {
    Name,
    MinuteOfDay,
    Weekdays,
    SetId,
    Sound,
    ArmedAt,
    SkippedOn,
    OnDay,
}

pub type AlarmChange = Change<AlarmEdit>;

/// An alarm part-way through the log; it exists once it has a time and has been set.
#[derive(Default, Clone)]
pub struct AlarmDraft {
    name: Option<String>,
    minute_of_day: Option<u16>,
    weekdays: Vec<Weekday>,
    set_id: Option<String>,
    sound: Option<Sound>,
    armed_at_ms: Option<f64>,
    skipped_on: Option<Day>,
    on_day: Option<Day>,
}

impl Record for AlarmDraft {
    type Edit = AlarmEdit;
    type Field = AlarmField;

    fn field(edit: &AlarmEdit) -> AlarmField {
        match edit {
            AlarmEdit::Name(_) => AlarmField::Name,
            AlarmEdit::MinuteOfDay(_) => AlarmField::MinuteOfDay,
            AlarmEdit::Weekdays(_) => AlarmField::Weekdays,
            AlarmEdit::SetId(_) => AlarmField::SetId,
            AlarmEdit::Sound(_) => AlarmField::Sound,
            AlarmEdit::ArmedAt(_) => AlarmField::ArmedAt,
            AlarmEdit::SkippedOn(_) => AlarmField::SkippedOn,
            AlarmEdit::OnDay(_) => AlarmField::OnDay,
        }
    }

    fn apply(&mut self, edit: &AlarmEdit) {
        match edit {
            AlarmEdit::Name(name) => self.name = name.clone(),
            AlarmEdit::MinuteOfDay(minute) => self.minute_of_day = Some(*minute),
            AlarmEdit::Weekdays(days) => self.weekdays = days.clone(),
            AlarmEdit::SetId(set_id) => self.set_id = set_id.clone(),
            AlarmEdit::Sound(sound) => self.sound = sound.clone(),
            AlarmEdit::ArmedAt(at) => self.armed_at_ms = Some(*at),
            AlarmEdit::SkippedOn(day) => self.skipped_on = *day,
            AlarmEdit::OnDay(day) => self.on_day = *day,
        }
    }
}

impl AlarmDraft {
    /// Its own sound, if any.
    pub fn sound(&self) -> Option<&Sound> {
        self.sound.as_ref()
    }

    /// The set it is in, if any.
    pub fn set_id(&self) -> Option<&String> {
        self.set_id.as_ref()
    }

    fn finish(self, id: String) -> Option<Alarm> {
        Some(Alarm {
            id,
            name: self.name,
            minute_of_day: self.minute_of_day?,
            weekdays: self.weekdays,
            set_id: self.set_id,
            sound: self.sound,
            armed_at_ms: self.armed_at_ms?,
            skipped_on: self.skipped_on,
            on_day: self.on_day,
        })
    }
}

/// One version of an alarm in a clash: settle on it by its change id. No alarm: deleted.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct AlarmVersion {
    pub change_id: String,
    pub alarm: Option<Alarm>,
}

/// An alarm changed in the same way on two devices that hadn't seen each other's change.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct AlarmClash {
    pub alarm_id: String,
    pub versions: Vec<AlarmVersion>,
}

/// Every alarm clash waiting for the user. When it rings (`armed_at`) follows from the
/// other fields, so only clashes the user can see are offered.
pub fn alarm_clashes(changes: &[AlarmChange]) -> Vec<AlarmClash> {
    clashes::<AlarmDraft>(changes)
        .into_iter()
        .filter(|clash| clash.field != Some(AlarmField::ArmedAt))
        .filter_map(|clash| clash.finished(|draft, id| draft.finish(id)))
        .map(|(alarm_id, versions)| AlarmClash {
            alarm_id,
            versions: versions
                .into_iter()
                .map(|v| AlarmVersion {
                    change_id: v.change_id,
                    alarm: v.record,
                })
                .collect(),
        })
        .collect()
}

/// Alarms deleted on one device while another was still changing them, as they were.
pub fn alarms_deleted_while_edited(changes: &[AlarmChange]) -> Vec<Alarm> {
    deleted_while_edited::<AlarmDraft>(changes)
        .into_iter()
        .filter_map(|(id, draft)| draft.finish(id))
        .collect()
}

/// The alarms the log adds up to, by time of day.
pub fn alarms(changes: &[AlarmChange]) -> Vec<Alarm> {
    let mut alarms: Vec<Alarm> = merge::<AlarmDraft>(changes)
        .into_iter()
        .filter(|merged| !merged.deleted)
        .filter_map(|merged| merged.record.finish(merged.id))
        .collect();
    alarms.sort_by(|a, b| {
        a.minute_of_day
            .cmp(&b.minute_of_day)
            .then_with(|| a.id.cmp(&b.id))
    });
    alarms
}

/// Why an alarm can't be saved as it is.
#[derive(Debug, thiserror::Error, PartialEq)]
pub enum AlarmError {
    #[error("minute of day {0} is past midnight")]
    BadTime(u16),
    #[error("alarm {0} is gone")]
    Gone(String),
    #[error("alarm {0} rings once, so it has no ring to skip")]
    RingsOnce(String),
}

impl UserFacing for AlarmError {
    fn user_message(&self) -> String {
        match self {
            AlarmError::BadTime(_) => "Pick a time of day for the alarm.",
            AlarmError::Gone(_) => "That alarm has been deleted.",
            AlarmError::RingsOnce(_) => {
                "This alarm rings only once. Switch it off instead of skipping it."
            }
        }
        .to_string()
    }
}

/// The alarm as it would be saved: a trimmed name (none if blank), its days in order.
pub fn checked(mut alarm: Alarm) -> Result<Alarm, AlarmError> {
    if alarm.minute_of_day >= 24 * 60 {
        return Err(AlarmError::BadTime(alarm.minute_of_day));
    }
    alarm.name = alarm
        .name
        .map(|name| name.trim().to_string())
        .filter(|name| !name.is_empty());
    alarm.weekdays.sort();
    alarm.weekdays.dedup();
    // An alarm that repeats rings on its weekdays, never on one date.
    if !alarm.weekdays.is_empty() {
        alarm.on_day = None;
    }
    Ok(alarm)
}

/// The edits that change `before` into `after`: only the fields that differ. Changing the
/// time or days sets the alarm afresh from `now_ms`.
pub fn alarm_edits(before: Option<&Alarm>, after: &Alarm, now_ms: f64) -> Vec<Edit<AlarmEdit>> {
    let mut edits = Vec::new();
    let mut set = |changed: bool, edit: AlarmEdit| {
        if changed {
            edits.push(Edit::Set(edit));
        }
    };
    set(
        before.map_or(after.name.is_some(), |b| b.name != after.name),
        AlarmEdit::Name(after.name.clone()),
    );
    let time_changed = before.is_none_or(|b| b.minute_of_day != after.minute_of_day);
    set(time_changed, AlarmEdit::MinuteOfDay(after.minute_of_day));
    let days_changed = before.map_or(!after.weekdays.is_empty(), |b| b.weekdays != after.weekdays)
        || before.map_or(after.on_day.is_some(), |b| b.on_day != after.on_day);
    set(
        before.map_or(!after.weekdays.is_empty(), |b| b.weekdays != after.weekdays),
        AlarmEdit::Weekdays(after.weekdays.clone()),
    );
    set(
        before.map_or(after.on_day.is_some(), |b| b.on_day != after.on_day),
        AlarmEdit::OnDay(after.on_day),
    );
    set(
        before.map_or(after.set_id.is_some(), |b| b.set_id != after.set_id),
        AlarmEdit::SetId(after.set_id.clone()),
    );
    set(
        before.map_or(after.sound.is_some(), |b| b.sound != after.sound),
        AlarmEdit::Sound(after.sound.clone()),
    );
    set(
        before.is_none() || time_changed || days_changed,
        AlarmEdit::ArmedAt(now_ms),
    );
    // Moving the alarm sets it afresh, so a skip chosen for its old time goes too.
    let skipped_on = if time_changed || days_changed {
        None
    } else {
        after.skipped_on
    };
    set(
        before.map_or(skipped_on.is_some(), |b| b.skipped_on != skipped_on),
        AlarmEdit::SkippedOn(skipped_on),
    );
    edits
}

/// Whether the alarm deletes itself once it has rung: one that rings once and is in no set
/// was only ever for that one time. Its time stays in the alarm log (a delete is a tombstone).
pub fn goes_after_ringing(alarm: &Alarm) -> bool {
    alarm.weekdays.is_empty() && alarm.set_id.is_none()
}

/// The edits that let a one-time alarm switched on again at `now_ms` ring: a day it was
/// given that has passed (or whose ring has) goes, so it rings at its next time of day.
/// Nothing for an alarm that repeats or still has its ring to come.
pub fn day_passed_edits(alarm: &Alarm, now_ms: f64, tz: &TimeZone) -> Vec<Edit<AlarmEdit>> {
    let passed = alarm.weekdays.is_empty()
        && alarm.on_day.is_some()
        && next_ring(alarm, now_ms, now_ms, tz).is_none();
    if passed {
        vec![Edit::Set(AlarmEdit::OnDay(None))]
    } else {
        Vec::new()
    }
}

/// The edits for "Skip once": the alarm's ring at `ring_ms` (its next one) doesn't happen,
/// and it rings as usual after that. Only a repeating alarm has a ring to skip; one that
/// rings once is switched off instead.
pub fn skip_edits(
    alarm: &Alarm,
    ring_ms: f64,
    tz: &TimeZone,
) -> Result<Vec<Edit<AlarmEdit>>, AlarmError> {
    if alarm.weekdays.is_empty() {
        return Err(AlarmError::RingsOnce(alarm.id.clone()));
    }
    let day = local_date(ring_ms, tz).map(Day::from);
    Ok(vec![Edit::Set(AlarmEdit::SkippedOn(day))])
}

/// The edits that undo "Skip once": the alarm rings at its next time after all.
pub fn unskip_edits() -> Vec<Edit<AlarmEdit>> {
    vec![Edit::Set(AlarmEdit::SkippedOn(None))]
}

/// The ring the user skipped, if it is still to come after `now_ms` (and the alarm would
/// otherwise ring then).
pub fn skipped_ring(alarm: &Alarm, now_ms: f64, tz: &TimeZone) -> Option<f64> {
    let date = alarm.skipped_on?.date()?;
    let unskipped = Alarm {
        skipped_on: None,
        ..alarm.clone()
    };
    on(&unskipped, date, tz).filter(|&at| at > now_ms && at > alarm.armed_at_ms)
}

/// The moment the alarm rings on local `date` in `tz`, if `date` is one of its days (and not
/// the day the user skipped). A time skipped by a clock change rings at the first moment
/// after the gap.
fn on(alarm: &Alarm, date: Date, tz: &TimeZone) -> Option<f64> {
    let day = Weekday::from(date.weekday());
    if !alarm.weekdays.is_empty() && !alarm.weekdays.contains(&day) {
        return None;
    }
    if alarm.skipped_on.and_then(Day::date) == Some(date) {
        return None;
    }
    let hour = (alarm.minute_of_day / 60) as i8;
    let minute = (alarm.minute_of_day % 60) as i8;
    let at = date
        .at(hour, minute, 0, 0)
        .to_zoned_datetime(tz.clone())
        .ok()?;
    Some(at.timestamp().as_millisecond() as f64)
}

fn local_date(ms: f64, tz: &TimeZone) -> Option<Date> {
    let at = Timestamp::from_millisecond(ms as i64).ok()?;
    Some(at.to_zoned_datetime(tz.clone()).date())
}

/// A week and a day either way covers every weekday and any clock change.
const DAYS_TO_LOOK: i64 = 8;

/// The alarm's first ring strictly after `after_ms`. One that rings once rings only at the
/// first time of day after it was set.
pub fn next_ring(alarm: &Alarm, armed_at_ms: f64, after_ms: f64, tz: &TimeZone) -> Option<f64> {
    if alarm.weekdays.is_empty() {
        once(alarm, armed_at_ms, tz).filter(|&once| once > after_ms)
    } else {
        first_after(alarm, after_ms.max(armed_at_ms), tz)
    }
}

/// When an alarm that rings once rings: on its day if it has one (if that is after it was
/// set), else at the first time of day after it was set.
fn once(alarm: &Alarm, armed_at_ms: f64, tz: &TimeZone) -> Option<f64> {
    match alarm.on_day.and_then(Day::date) {
        Some(date) => on(alarm, date, tz).filter(|&at| at > armed_at_ms),
        None => first_after(alarm, armed_at_ms, tz),
    }
}

fn first_after(alarm: &Alarm, after_ms: f64, tz: &TimeZone) -> Option<f64> {
    let start = local_date(after_ms, tz)?.yesterday().ok()?;
    (0..=DAYS_TO_LOOK)
        .filter_map(|n| start.checked_add(jiff::Span::new().days(n)).ok())
        .filter_map(|date| on(alarm, date, tz))
        .find(|&at| at > after_ms)
}

/// The alarm's latest ring at or before `now_ms` that came after `after_ms` (and after it
/// was set), if any.
pub fn last_ring(
    alarm: &Alarm,
    armed_at_ms: f64,
    after_ms: f64,
    now_ms: f64,
    tz: &TimeZone,
) -> Option<f64> {
    let from = after_ms.max(armed_at_ms);
    if alarm.weekdays.is_empty() {
        let once = once(alarm, armed_at_ms, tz)?;
        return (once > from && once <= now_ms).then_some(once);
    }
    let start = local_date(now_ms, tz)?.tomorrow().ok()?;
    (0..=DAYS_TO_LOOK)
        .filter_map(|n| start.checked_sub(jiff::Span::new().days(n)).ok())
        .filter_map(|date| on(alarm, date, tz))
        .find(|&at| at <= now_ms)
        .filter(|&at| at > from)
}

#[cfg(test)]
mod tests {
    use super::*;
    use jiff::civil::date;

    fn tz(name: &str) -> TimeZone {
        TimeZone::get(name).unwrap()
    }

    /// Milliseconds at a local time in `zone`.
    fn at(zone: &str, y: i16, mo: i8, d: i8, h: i8, mi: i8) -> f64 {
        date(y, mo, d)
            .at(h, mi, 0, 0)
            .to_zoned_datetime(tz(zone))
            .unwrap()
            .timestamp()
            .as_millisecond() as f64
    }

    fn alarm(minute_of_day: u16, weekdays: Vec<Weekday>, armed_at_ms: f64) -> Alarm {
        Alarm {
            id: "a1".to_string(),
            name: None,
            minute_of_day,
            weekdays,
            set_id: None,
            sound: None,
            armed_at_ms,
            skipped_on: None,
            on_day: None,
        }
    }

    const LONDON: &str = "Europe/London";
    const SEVEN: u16 = 7 * 60;

    #[test]
    fn a_daily_alarm_set_in_the_evening_rings_the_next_morning() {
        // Thursday 10 December 2026, 21:00.
        let set = at(LONDON, 2026, 12, 10, 21, 0);
        let morning = alarm(SEVEN, Weekday::all(), set);
        assert_eq!(
            next_ring(&morning, set, set, &tz(LONDON)),
            Some(at(LONDON, 2026, 12, 11, 7, 0))
        );
    }

    #[test]
    fn a_weekday_alarm_skips_the_weekend() {
        let friday_noon = at(LONDON, 2026, 12, 11, 12, 0);
        let weekdays = vec![
            Weekday::Monday,
            Weekday::Tuesday,
            Weekday::Wednesday,
            Weekday::Thursday,
            Weekday::Friday,
        ];
        let work = alarm(SEVEN, weekdays, 0.0);
        assert_eq!(
            next_ring(&work, 0.0, friday_noon, &tz(LONDON)),
            Some(at(LONDON, 2026, 12, 14, 7, 0))
        );
    }

    #[test]
    fn a_one_time_alarm_rings_once_and_then_never_again() {
        let set = at(LONDON, 2026, 12, 10, 21, 0);
        let once = alarm(SEVEN, vec![], set);
        let ring = at(LONDON, 2026, 12, 11, 7, 0);
        assert_eq!(next_ring(&once, set, set, &tz(LONDON)), Some(ring));
        assert_eq!(next_ring(&once, set, ring, &tz(LONDON)), None);
        assert_eq!(
            last_ring(&once, set, set, ring + 60_000.0, &tz(LONDON)),
            Some(ring)
        );
    }

    #[test]
    fn an_alarm_keeps_its_local_time_across_a_clock_change() {
        // UK clocks go forward on Sunday 29 March 2026.
        let saturday = at(LONDON, 2026, 3, 28, 12, 0);
        let daily = alarm(SEVEN, vec![], 0.0);
        let daily = Alarm {
            weekdays: Weekday::all(),
            ..daily
        };
        let sunday_seven = at(LONDON, 2026, 3, 29, 7, 0);
        assert_eq!(
            next_ring(&daily, 0.0, saturday, &tz(LONDON)),
            Some(sunday_seven)
        );
        assert_eq!(
            sunday_seven - at(LONDON, 2026, 3, 28, 7, 0),
            23.0 * 3_600_000.0
        );
    }

    #[test]
    fn an_alarm_in_the_hour_skipped_by_the_clock_change_rings_just_after_it() {
        // 01:30 doesn't exist in London on 29 March 2026; it rings at 02:30 BST (01:30 UTC).
        let half_one = alarm(90, Weekday::all(), 0.0);
        let saturday = at(LONDON, 2026, 3, 28, 12, 0);
        let ring = next_ring(&half_one, 0.0, saturday, &tz(LONDON)).unwrap();
        assert_eq!(ring, at("UTC", 2026, 3, 29, 1, 30));
    }

    #[test]
    fn an_alarm_rings_at_its_time_in_the_phones_time_zone() {
        let daily = alarm(SEVEN, Weekday::all(), 0.0);
        let noon_utc = at("UTC", 2026, 12, 10, 12, 0);
        assert_eq!(
            next_ring(&daily, 0.0, noon_utc, &tz("Asia/Tokyo")),
            Some(at("Asia/Tokyo", 2026, 12, 11, 7, 0))
        );
    }

    #[test]
    fn changing_an_alarms_time_sets_it_afresh_but_renaming_it_does_not() {
        let before = alarm(SEVEN, vec![], 1.0);
        let renamed = Alarm {
            name: Some("Gym".to_string()),
            ..before.clone()
        };
        assert!(!alarm_edits(Some(&before), &renamed, 5.0)
            .contains(&Edit::Set(AlarmEdit::ArmedAt(5.0))));
        let moved = Alarm {
            minute_of_day: SEVEN + 30,
            ..before.clone()
        };
        assert!(
            alarm_edits(Some(&before), &moved, 5.0).contains(&Edit::Set(AlarmEdit::ArmedAt(5.0)))
        );
    }

    #[test]
    fn an_alarm_needs_a_time_within_the_day() {
        assert_eq!(
            checked(alarm(24 * 60, vec![], 0.0)),
            Err(AlarmError::BadTime(1440))
        );
    }

    fn weekdays_only() -> Vec<Weekday> {
        vec![
            Weekday::Monday,
            Weekday::Tuesday,
            Weekday::Wednesday,
            Weekday::Thursday,
            Weekday::Friday,
        ]
    }

    #[test]
    fn a_skipped_alarm_misses_just_its_next_ring_and_rings_as_usual_after() {
        // Thursday 10 December 2026, 21:00; it would ring Friday at 07:00.
        let evening = at(LONDON, 2026, 12, 10, 21, 0);
        let work = alarm(SEVEN, weekdays_only(), 0.0);
        let friday = at(LONDON, 2026, 12, 11, 7, 0);
        let Edit::Set(AlarmEdit::SkippedOn(day)) =
            skip_edits(&work, friday, &tz(LONDON)).unwrap().remove(0)
        else {
            panic!("skipping sets the skipped day");
        };
        let skipped = Alarm {
            skipped_on: day,
            ..work
        };
        assert_eq!(
            next_ring(&skipped, 0.0, evening, &tz(LONDON)),
            Some(at(LONDON, 2026, 12, 14, 7, 0)),
            "it rings Monday, not Friday"
        );
        assert_eq!(skipped_ring(&skipped, evening, &tz(LONDON)), Some(friday));
        assert_eq!(
            last_ring(&skipped, 0.0, evening, friday + 60_000.0, &tz(LONDON)),
            None,
            "nothing rings on the skipped morning"
        );
        // Once the skipped morning is past, it no longer shows as skipped.
        assert_eq!(skipped_ring(&skipped, friday + 1.0, &tz(LONDON)), None);
    }

    #[test]
    fn an_alarm_that_rings_once_cant_be_skipped() {
        let once = alarm(SEVEN, vec![], 0.0);
        assert_eq!(
            skip_edits(&once, 1.0, &tz(LONDON)),
            Err(AlarmError::RingsOnce("a1".to_string()))
        );
    }

    #[test]
    fn moving_a_skipped_alarm_to_another_time_drops_the_skip() {
        let before = Alarm {
            skipped_on: Some(Day {
                year: 2026,
                month: 12,
                day: 11,
            }),
            ..alarm(SEVEN, weekdays_only(), 0.0)
        };
        let moved = Alarm {
            minute_of_day: SEVEN + 30,
            ..before.clone()
        };
        assert!(alarm_edits(Some(&before), &moved, 5.0)
            .contains(&Edit::Set(AlarmEdit::SkippedOn(None))));
        let renamed = Alarm {
            name: Some("Gym".to_string()),
            ..before.clone()
        };
        assert!(!alarm_edits(Some(&before), &renamed, 5.0)
            .iter()
            .any(|e| matches!(e, Edit::Set(AlarmEdit::SkippedOn(_)))));
    }

    #[test]
    fn a_one_time_alarm_on_a_date_rings_that_day_and_not_before() {
        // Set on Thursday 10 December 2026 for 20:00 on Friday the 18th.
        let set = at(LONDON, 2026, 12, 10, 12, 0);
        let friday = Alarm {
            on_day: Some(Day {
                year: 2026,
                month: 12,
                day: 18,
            }),
            ..alarm(20 * 60, vec![], set)
        };
        let ring = at(LONDON, 2026, 12, 18, 20, 0);
        assert_eq!(next_ring(&friday, set, set, &tz(LONDON)), Some(ring));
        assert_eq!(
            last_ring(
                &friday,
                set,
                set,
                at(LONDON, 2026, 12, 10, 20, 1),
                &tz(LONDON)
            ),
            None,
            "it doesn't ring tonight"
        );
        assert_eq!(
            last_ring(&friday, set, set, ring + 60_000.0, &tz(LONDON)),
            Some(ring)
        );
        assert_eq!(next_ring(&friday, set, ring, &tz(LONDON)), None);
    }

    #[test]
    fn an_alarm_made_to_repeat_drops_its_date() {
        let dated = Alarm {
            on_day: Some(Day {
                year: 2026,
                month: 12,
                day: 18,
            }),
            ..alarm(SEVEN, vec![Weekday::Monday], 0.0)
        };
        assert_eq!(checked(dated).unwrap().on_day, None);
    }
}
