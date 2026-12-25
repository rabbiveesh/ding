//! Times of day for alarms as people type and say them: which day a ring falls on ("Tonight",
//! "Tomorrow"), and the times a few typed digits can mean ("7", "730", "1930").

use jiff::civil::Date;
use jiff::tz::TimeZone;
use jiff::Timestamp;

use std::collections::BTreeMap;

use change_graph::Edit;

use crate::alarms::{next_ring, Alarm, AlarmChange, AlarmEdit, Day};
use crate::runs::Weekday;

/// Which day a ring is, as people say it.
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq)]
pub enum RingDay {
    /// Today, before noon.
    ThisMorning,
    /// Today, from noon until the evening.
    Today,
    /// Today, in the evening (from 18:00).
    Tonight,
    Tomorrow,
    /// Within the coming week: by its weekday.
    On {
        weekday: Weekday,
    },
    /// A week or more away: by its date.
    OnDate {
        day: Day,
    },
}

/// When the evening starts, for "Tonight": minutes after midnight.
const EVENING: u16 = 18 * 60;
/// Noon, which ends "This morning".
const NOON: u16 = 12 * 60;

fn local(ms: f64, tz: &TimeZone) -> Option<(Date, u16)> {
    let at = Timestamp::from_millisecond(ms as i64)
        .ok()?
        .to_zoned_datetime(tz.clone());
    Some((at.date(), at.hour() as u16 * 60 + at.minute() as u16))
}

/// Which day `ring_ms` is, seen from `now_ms` in `tz`.
pub fn ring_day(ring_ms: f64, now_ms: f64, tz: &TimeZone) -> RingDay {
    let (Some((today, _)), Some((day, minute))) = (local(now_ms, tz), local(ring_ms, tz)) else {
        return RingDay::Today;
    };
    if day == today {
        if minute < NOON {
            RingDay::ThisMorning
        } else if minute >= EVENING {
            RingDay::Tonight
        } else {
            RingDay::Today
        }
    } else if today.tomorrow().ok() == Some(day) {
        RingDay::Tomorrow
    } else if (day - today).get_days() < 7 {
        RingDay::On {
            weekday: Weekday::from(day.weekday()),
        }
    } else {
        RingDay::OnDate {
            day: Day::from(day),
        }
    }
}

/// Which day `ring_ms` is, seen from `now_ms` in the time zone named `time_zone`.
#[uniffi::export]
pub fn ring_day_in(ring_ms: f64, now_ms: f64, time_zone: String) -> RingDay {
    let tz = TimeZone::get(&time_zone).unwrap_or_else(|_| TimeZone::system());
    ring_day(ring_ms, now_ms, &tz)
}

/// A way to repeat an alarm offered after setting one ("Repeat it?").
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq)]
pub enum Repeat {
    Weekdays,
    EveryDay,
    /// Sunday to Thursday: the working week where the weekend is Friday and Saturday.
    SunToThu,
}

/// The days each way of repeating rings on, Monday first.
#[uniffi::export]
pub fn repeat_days(repeat: Repeat) -> Vec<Weekday> {
    use Weekday::*;
    match repeat {
        Repeat::Weekdays => vec![Monday, Tuesday, Wednesday, Thursday, Friday],
        Repeat::EveryDay => Weekday::all(),
        Repeat::SunToThu => vec![Monday, Tuesday, Wednesday, Thursday, Sunday],
    }
}

/// Which day a one-time alarm at `minute_of_day` on `day` rings, seen from `now_ms` in the
/// time zone named `time_zone` ("Tomorrow", "Fri", "24 Dec").
#[uniffi::export]
pub fn ring_day_on(day: Day, minute_of_day: u16, now_ms: f64, time_zone: String) -> RingDay {
    let tz = TimeZone::get(&time_zone).unwrap_or_else(|_| TimeZone::system());
    let at = Date::new(day.year, day.month as i8, day.day as i8)
        .ok()
        .and_then(|date| {
            date.at((minute_of_day / 60) as i8, (minute_of_day % 60) as i8, 0, 0)
                .to_zoned_datetime(tz.clone())
                .ok()
        })
        .map_or(now_ms, |at| at.timestamp().as_millisecond() as f64);
    ring_day(at, now_ms, &tz)
}

/// One time of day a typed number can mean, for a one-time alarm set now.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct AlarmTime {
    /// Minutes after local midnight.
    pub minute_of_day: u16,
    /// When it would ring: the first time of day after now.
    pub ring_ms: f64,
    pub day: RingDay,
}

/// The most digits a typed time takes ("1930").
pub const TIME_DIGITS: usize = 4;

/// The most digits a typed time takes, for the pad.
#[uniffi::export]
pub fn alarm_time_digits() -> u32 {
    TIME_DIGITS as u32
}

/// The times of day typed `digits` can mean, sooner first. One or two digits are an hour ("7"),
/// three or four are hours and minutes ("730", "1930"). An hour from 1 to 12 means either half
/// of the day, so there are two, on any phone: someone typing 7:30 can mean the evening even
/// where clocks read 19:30. An hour that can only be one (0, 13 to 23) gives one. Nothing if
/// the digits can't be a time.
#[uniffi::export]
pub fn alarm_times(digits: String, now_ms: f64, time_zone: String) -> Vec<AlarmTime> {
    let tz = TimeZone::get(&time_zone).unwrap_or_else(|_| TimeZone::system());
    let Some((hour, minute)) = typed_time(&digits) else {
        return Vec::new();
    };
    let hours: Vec<u16> = match hour {
        1..=12 => vec![hour % 12, hour % 12 + 12],
        _ => vec![hour],
    };
    let mut times: Vec<AlarmTime> = hours
        .into_iter()
        .filter_map(|hour| alarm_time_at(hour * 60 + minute, now_ms, &tz))
        .collect();
    times.sort_by(|a, b| a.ring_ms.total_cmp(&b.ring_ms));
    times
}

/// A one-time alarm set now for `minute_of_day`: when it rings.
fn alarm_time_at(minute_of_day: u16, now_ms: f64, tz: &TimeZone) -> Option<AlarmTime> {
    let once = Alarm {
        id: String::new(),
        name: None,
        minute_of_day,
        weekdays: Vec::new(),
        set_id: None,
        sound: None,
        armed_at_ms: now_ms,
        skipped_on: None,
        on_day: None,
    };
    let ring_ms = next_ring(&once, now_ms, now_ms, tz)?;
    Some(AlarmTime {
        minute_of_day,
        ring_ms,
        day: ring_day(ring_ms, now_ms, tz),
    })
}

/// How alarm times are learned from the alarms set before, as data so it can be tuned.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct LearnRules {
    /// Alarms set this many days back count.
    pub days: f64,
    /// This many times are offered.
    pub count: usize,
}

impl Default for LearnRules {
    fn default() -> Self {
        LearnRules {
            days: 60.0,
            count: 4,
        }
    }
}

/// The times of day alarms were set for most often lately on `device` (more recently first
/// among equals), as one-time alarms set now, by time of day. Every time an alarm was set for
/// a time counts, including alarms since deleted (a delete is a tombstone, so they are still
/// in the log): the one-time alarms that delete themselves after ringing teach this too.
/// Only this phone's own alarms teach it, so nobody else's times show up as picks.
pub fn learned_times(
    changes: &[AlarmChange],
    device: &str,
    rules: LearnRules,
    now_ms: f64,
    tz: &TimeZone,
) -> Vec<AlarmTime> {
    let since = now_ms - rules.days * 86_400_000.0;
    let mut counts: BTreeMap<u16, (usize, f64)> = BTreeMap::new();
    for change in changes
        .iter()
        .filter(|c| c.device == device && c.at >= since)
    {
        if let Edit::Set(AlarmEdit::MinuteOfDay(minute)) = change.edit {
            let entry = counts.entry(minute).or_insert((0, f64::NEG_INFINITY));
            entry.0 += 1;
            entry.1 = entry.1.max(change.at);
        }
    }
    let mut ranked: Vec<(u16, (usize, f64))> = counts.into_iter().collect();
    ranked.sort_by(|(_, (a, at_a)), (_, (b, at_b))| b.cmp(a).then(at_b.total_cmp(at_a)));
    let mut times: Vec<AlarmTime> = ranked
        .into_iter()
        .take(rules.count)
        .filter_map(|(minute, _)| alarm_time_at(minute, now_ms, tz))
        .collect();
    times.sort_by_key(|t| t.minute_of_day);
    times
}

/// The hour and minute typed digits stand for, if they can be a time of day.
pub(crate) fn typed_time(digits: &str) -> Option<(u16, u16)> {
    if digits.is_empty()
        || digits.len() > TIME_DIGITS
        || !digits.bytes().all(|b| b.is_ascii_digit())
    {
        return None;
    }
    let number: u16 = digits.parse().ok()?;
    let (hour, minute) = if digits.len() <= 2 {
        (number, 0)
    } else {
        (number / 100, number % 100)
    };
    (hour < 24 && minute < 60).then_some((hour, minute))
}

#[cfg(test)]
mod tests {
    use super::*;
    use jiff::civil::date;

    const LONDON: &str = "Europe/London";

    fn at(h: i8, mi: i8) -> f64 {
        // Thursday 10 December 2026.
        date(2026, 12, 10)
            .at(h, mi, 0, 0)
            .to_zoned_datetime(TimeZone::get(LONDON).unwrap())
            .unwrap()
            .timestamp()
            .as_millisecond() as f64
    }

    fn times(digits: &str, now: f64) -> Vec<(u16, RingDay)> {
        alarm_times(digits.to_string(), now, LONDON.to_string())
            .into_iter()
            .map(|t| (t.minute_of_day, t.day))
            .collect()
    }

    #[test]
    fn seven_three_oh_typed_at_three_in_the_afternoon_is_tonight_first_then_tomorrow_morning() {
        assert_eq!(
            times("730", at(15, 0)),
            vec![
                (19 * 60 + 30, RingDay::Tonight),
                (7 * 60 + 30, RingDay::Tomorrow)
            ]
        );
    }

    #[test]
    fn typed_early_in_the_morning_the_sooner_is_this_morning() {
        assert_eq!(
            times("7", at(5, 0)),
            vec![(7 * 60, RingDay::ThisMorning), (19 * 60, RingDay::Tonight)]
        );
    }

    #[test]
    fn a_time_only_one_half_of_the_day_has_gives_one_choice() {
        assert_eq!(
            times("1930", at(9, 0)),
            vec![(19 * 60 + 30, RingDay::Tonight)]
        );
        assert_eq!(times("030", at(9, 0)), vec![(30, RingDay::Tomorrow)]);
    }

    #[test]
    fn seven_thirty_is_either_half_of_the_day_whatever_the_phones_clock_reads() {
        // A phone set to 24-hour time only writes the times differently (19:30, 07:30).
        assert_eq!(
            times("0730", at(15, 0)),
            vec![
                (19 * 60 + 30, RingDay::Tonight),
                (7 * 60 + 30, RingDay::Tomorrow)
            ]
        );
    }

    #[test]
    fn twelve_means_noon_or_midnight() {
        assert_eq!(
            times("12", at(9, 0)),
            vec![(12 * 60, RingDay::Today), (0, RingDay::Tomorrow)]
        );
    }

    #[test]
    fn digits_that_cant_be_a_time_give_none() {
        assert!(times("75", at(9, 0)).is_empty());
        assert!(times("1275", at(9, 0)).is_empty());
        assert!(times("2400", at(9, 0)).is_empty());
        assert!(times("", at(9, 0)).is_empty());
    }

    #[test]
    fn a_ring_three_days_away_is_named_by_its_weekday() {
        assert_eq!(
            ring_day(
                at(9, 0) + 3.0 * 86_400_000.0,
                at(9, 0),
                &TimeZone::get(LONDON).unwrap()
            ),
            RingDay::On {
                weekday: Weekday::Sunday
            }
        );
    }

    #[test]
    fn a_ring_a_week_or_more_away_is_named_by_its_date() {
        assert_eq!(
            ring_day(
                at(9, 0) + 14.0 * 86_400_000.0,
                at(9, 0),
                &TimeZone::get(LONDON).unwrap()
            ),
            RingDay::OnDate {
                day: Day {
                    year: 2026,
                    month: 12,
                    day: 24
                }
            }
        );
    }

    #[test]
    fn learned_times_count_only_lately_and_offer_at_most_four() {
        let rules = LearnRules::default();
        let day = 86_400_000.0;
        let now = at(15, 0);
        let set = |minute: u16, at: f64, n: usize| -> Vec<AlarmChange> {
            (0..n)
                .map(|k| AlarmChange {
                    id: format!("phone.{at}.{k}"),
                    record_id: format!("a{minute}{k}"),
                    parents: vec![],
                    at,
                    device: "phone".to_string(),
                    edit: Edit::Set(AlarmEdit::MinuteOfDay(minute)),
                })
                .collect()
        };
        let changes: Vec<AlarmChange> = [
            set(300, now - 100.0 * day, 9), // too long ago
            set(360, now - day, 3),
            set(420, now - day, 2),
            set(480, now - day, 2),
            set(540, now - 2.0 * day, 2),
            set(600, now - day, 1),
        ]
        .concat();
        let minutes: Vec<u16> = learned_times(
            &changes,
            "phone",
            rules,
            now,
            &TimeZone::get(LONDON).unwrap(),
        )
        .into_iter()
        .map(|t| t.minute_of_day)
        .collect();
        assert_eq!(minutes, vec![360, 420, 480, 540]);
    }
}
