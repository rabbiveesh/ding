//! What one phone keeps about each alarm for itself, never shared: whether the alarm rings
//! on this phone, when it was switched on here, how far its rings have been dealt with, and
//! a snooze. Together with the alarm, this says when it rings here.

use std::collections::BTreeMap;

use change_graph::{merge, Change, Record};
use jiff::tz::TimeZone;
use serde::{Deserialize, Serialize};

use crate::alarms::{last_ring, next_ring, Alarm};

/// The rules for ringing alarms, as data so they can be tuned in one place.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct AlarmRules {
    /// A ring missed by more than this while the phone was off is skipped at start-up,
    /// not rung late. (A ring that started keeps ringing until dismissed.)
    pub late_limit_ms: f64,
    /// How long a snooze lasts.
    pub snooze_ms: f64,
    /// How long before an alarm rings its "Upcoming alarm" notification shows, with
    /// "Skip once" on it.
    pub upcoming_ms: f64,
}

impl Default for AlarmRules {
    fn default() -> Self {
        AlarmRules {
            late_limit_ms: 30.0 * 60_000.0,
            snooze_ms: 10.0 * 60_000.0,
            upcoming_ms: 2.0 * 60.0 * 60_000.0,
        }
    }
}

/// This phone's own state for one alarm.
#[derive(Default, Clone, Debug, PartialEq)]
pub struct AlarmHere {
    pub ring_here: bool,
    /// When it was last switched on here; it rings only after this.
    pub armed_here_ms: f64,
    /// Rings at or before this have been dismissed or snoozed (or were missed).
    pub handled_until_ms: f64,
    pub snoozed_until_ms: Option<f64>,
    /// The ring whose "Upcoming alarm" notification the user swiped away, so it stays away.
    pub notice_dismissed_for_ms: Option<f64>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum HereEdit {
    RingHere(bool),
    ArmedHere(f64),
    HandledUntil(f64),
    SnoozedUntil(Option<f64>),
    NoticeDismissedFor(f64),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum HereField {
    RingHere,
    ArmedHere,
    HandledUntil,
    SnoozedUntil,
    NoticeDismissedFor,
}

pub type HereChange = Change<HereEdit>;

impl Record for AlarmHere {
    type Edit = HereEdit;
    type Field = HereField;

    fn field(edit: &HereEdit) -> HereField {
        match edit {
            HereEdit::RingHere(_) => HereField::RingHere,
            HereEdit::ArmedHere(_) => HereField::ArmedHere,
            HereEdit::HandledUntil(_) => HereField::HandledUntil,
            HereEdit::SnoozedUntil(_) => HereField::SnoozedUntil,
            HereEdit::NoticeDismissedFor(_) => HereField::NoticeDismissedFor,
        }
    }

    fn apply(&mut self, edit: &HereEdit) {
        match edit {
            HereEdit::RingHere(on) => self.ring_here = *on,
            HereEdit::ArmedHere(at) => self.armed_here_ms = *at,
            HereEdit::HandledUntil(at) => self.handled_until_ms = *at,
            HereEdit::SnoozedUntil(at) => self.snoozed_until_ms = *at,
            HereEdit::NoticeDismissedFor(ring) => self.notice_dismissed_for_ms = Some(*ring),
        }
    }
}

/// This phone's state for every alarm it has any, by alarm id.
pub fn alarms_here(changes: &[HereChange]) -> BTreeMap<String, AlarmHere> {
    merge::<AlarmHere>(changes)
        .into_iter()
        .map(|merged| (merged.id, merged.record))
        .collect()
}

/// When the alarm was set, for this phone: when it was set or changed, or switched on here.
fn armed(alarm: &Alarm, here: &AlarmHere) -> f64 {
    alarm.armed_at_ms.max(here.armed_here_ms)
}

/// The ring of this alarm going on at `now_ms` on this phone, if any: a snooze that is up,
/// or a ring not yet dismissed or snoozed. It rings until one of those.
pub fn ringing_since(alarm: &Alarm, here: &AlarmHere, now_ms: f64, tz: &TimeZone) -> Option<f64> {
    if !here.ring_here {
        return None;
    }
    here.snoozed_until_ms
        .filter(|&at| at <= now_ms)
        .or_else(|| last_ring(alarm, armed(alarm, here), here.handled_until_ms, now_ms, tz))
}

/// At start-up: the edits that skip a ring missed by more than the late limit while the
/// phone was off, so it isn't rung hours late. None if nothing was missed.
pub fn missed_edits(
    alarm: &Alarm,
    here: &AlarmHere,
    rules: AlarmRules,
    now_ms: f64,
    tz: &TimeZone,
) -> Option<Vec<HereEdit>> {
    let since = ringing_since(alarm, here, now_ms, tz)?;
    (now_ms - since > rules.late_limit_ms).then(|| dismiss_edits(now_ms))
}

/// When this alarm next rings on this phone after `now_ms`, if it does.
pub fn next_ring_here(alarm: &Alarm, here: &AlarmHere, now_ms: f64, tz: &TimeZone) -> Option<f64> {
    if !here.ring_here {
        return None;
    }
    let snooze = here.snoozed_until_ms.filter(|&at| at > now_ms);
    let next = next_ring(
        alarm,
        armed(alarm, here),
        now_ms.max(here.handled_until_ms),
        tz,
    );
    match (snooze, next) {
        (Some(a), Some(b)) => Some(a.min(b)),
        (a, b) => a.or(b),
    }
}

/// Whether the "Upcoming alarm" notification for the ring at `ring_ms` shows at `now_ms`: from
/// `lead_ms` before the ring until it rings, unless the user swiped it away. However the alarm
/// got to be that close (set, switched on, unskipped, synced in, the clock moved), it shows at
/// once.
pub fn notice_shows(here: &AlarmHere, ring_ms: f64, lead_ms: f64, now_ms: f64) -> bool {
    now_ms >= ring_ms - lead_ms && now_ms < ring_ms && here.notice_dismissed_for_ms != Some(ring_ms)
}

/// The edits that dismiss whatever is ringing of an alarm at `now_ms`.
pub fn dismiss_edits(now_ms: f64) -> Vec<HereEdit> {
    vec![HereEdit::HandledUntil(now_ms), HereEdit::SnoozedUntil(None)]
}

/// The edits that snooze an alarm ringing at `now_ms`.
pub fn snooze_edits(rules: AlarmRules, now_ms: f64) -> Vec<HereEdit> {
    vec![
        HereEdit::HandledUntil(now_ms),
        HereEdit::SnoozedUntil(Some(now_ms + rules.snooze_ms)),
    ]
}

/// The edits that switch ringing on this phone on or off. Switching on sets it afresh.
pub fn ring_here_edits(on: bool, now_ms: f64) -> Vec<HereEdit> {
    if on {
        vec![HereEdit::RingHere(true), HereEdit::ArmedHere(now_ms)]
    } else {
        vec![HereEdit::RingHere(false), HereEdit::SnoozedUntil(None)]
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::runs::Weekday;

    const MINUTE: f64 = 60_000.0;
    const DAY: f64 = 24.0 * 60.0 * MINUTE;

    fn utc() -> TimeZone {
        TimeZone::UTC
    }

    /// Daily at 07:00 UTC, set at the epoch (a Thursday, 00:00).
    fn daily_seven() -> Alarm {
        Alarm {
            id: "a1".to_string(),
            name: None,
            minute_of_day: 7 * 60,
            weekdays: Weekday::all(),
            set_id: None,
            sound: None,
            armed_at_ms: 0.0,
            skipped_on: None,
            on_day: None,
        }
    }

    fn on_here() -> AlarmHere {
        AlarmHere {
            ring_here: true,
            ..AlarmHere::default()
        }
    }

    const SEVEN: f64 = 7.0 * 60.0 * MINUTE;

    fn ringing(here: &AlarmHere, now: f64) -> Option<f64> {
        ringing_since(&daily_seven(), here, now, &utc())
    }

    fn apply(here: &mut AlarmHere, edits: Vec<HereEdit>) {
        edits.iter().for_each(|edit| here.apply(edit));
    }

    #[test]
    fn an_alarm_rings_at_its_time_and_keeps_ringing_until_dealt_with() {
        let here = on_here();
        assert_eq!(ringing(&here, SEVEN - MINUTE), None);
        assert_eq!(ringing(&here, SEVEN), Some(SEVEN));
        assert_eq!(ringing(&here, SEVEN + 2.0 * 60.0 * MINUTE), Some(SEVEN));
    }

    #[test]
    fn an_alarm_switched_off_on_this_phone_doesnt_ring_here() {
        let mut here = on_here();
        apply(&mut here, ring_here_edits(false, 0.0));
        assert_eq!(ringing(&here, SEVEN), None);
        assert_eq!(next_ring_here(&daily_seven(), &here, 0.0, &utc()), None);
    }

    #[test]
    fn a_dismissed_alarm_rings_again_the_next_day() {
        let mut here = on_here();
        apply(&mut here, dismiss_edits(SEVEN + MINUTE));
        assert_eq!(ringing(&here, SEVEN + 2.0 * MINUTE), None);
        assert_eq!(
            next_ring_here(&daily_seven(), &here, SEVEN + 2.0 * MINUTE, &utc()),
            Some(SEVEN + DAY)
        );
        assert_eq!(ringing(&here, SEVEN + DAY), Some(SEVEN + DAY));
    }

    #[test]
    fn a_snoozed_alarm_rings_again_ten_minutes_later() {
        let mut here = on_here();
        apply(
            &mut here,
            snooze_edits(AlarmRules::default(), SEVEN + MINUTE),
        );
        assert_eq!(ringing(&here, SEVEN + 5.0 * MINUTE), None);
        assert_eq!(
            next_ring_here(&daily_seven(), &here, SEVEN + 5.0 * MINUTE, &utc()),
            Some(SEVEN + 11.0 * MINUTE)
        );
        assert_eq!(
            ringing(&here, SEVEN + 11.0 * MINUTE),
            Some(SEVEN + 11.0 * MINUTE)
        );
    }

    #[test]
    fn an_alarm_missed_by_more_than_half_an_hour_while_the_phone_was_off_is_skipped() {
        let rules = AlarmRules::default();
        let alarm = daily_seven();
        let here = on_here();
        assert_eq!(
            missed_edits(&alarm, &here, rules, SEVEN + 29.0 * MINUTE, &utc()),
            None
        );
        let mut here = on_here();
        let skip = missed_edits(&alarm, &here, rules, SEVEN + 31.0 * MINUTE, &utc()).unwrap();
        apply(&mut here, skip);
        assert_eq!(ringing(&here, SEVEN + 31.0 * MINUTE), None);
        assert_eq!(
            next_ring_here(&alarm, &here, SEVEN + 31.0 * MINUTE, &utc()),
            Some(SEVEN + DAY)
        );
    }

    #[test]
    fn switching_an_alarm_on_here_doesnt_ring_for_a_time_already_past() {
        let mut here = AlarmHere::default();
        apply(&mut here, ring_here_edits(true, SEVEN + MINUTE));
        assert_eq!(ringing(&here, SEVEN + 2.0 * MINUTE), None);
    }
}
