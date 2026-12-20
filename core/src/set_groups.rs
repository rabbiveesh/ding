//! What the Sets tab shows: each set with its timers and alarms together, then what is in no
//! set.

use crate::alarm_book::AlarmOnPhone;
use crate::sets::Set;
use crate::timers::Timer;

/// One set's timers and alarms, or (with no set) those in none.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct SetGroup {
    pub set: Option<Set>,
    pub timers: Vec<Timer>,
    pub alarms: Vec<AlarmOnPhone>,
}

/// Every set in the order given, each with its timers and alarms (empty sets too, so things
/// can be added to them), then a group for what is in no set, shown only when it holds
/// something. A timer or alarm whose set is gone counts as in no set, as it rings like one.
#[uniffi::export]
pub fn group_by_set(
    sets: Vec<Set>,
    timers: Vec<Timer>,
    alarms: Vec<AlarmOnPhone>,
) -> Vec<SetGroup> {
    let in_a_set = |set_id: &Option<String>| {
        set_id
            .as_deref()
            .filter(|id| sets.iter().any(|set| set.id == *id))
            .map(str::to_string)
    };
    let group = |set_id: Option<String>| SetGroup {
        timers: timers
            .iter()
            .filter(|t| in_a_set(&t.set_id) == set_id)
            .cloned()
            .collect(),
        alarms: alarms
            .iter()
            .filter(|a| in_a_set(&a.alarm.set_id) == set_id)
            .cloned()
            .collect(),
        set: None,
    };
    let mut groups: Vec<SetGroup> = sets
        .iter()
        .map(|set| SetGroup {
            set: Some(set.clone()),
            ..group(Some(set.id.clone()))
        })
        .collect();
    let none = group(None);
    if !none.timers.is_empty() || !none.alarms.is_empty() {
        groups.push(none);
    }
    groups
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::alarms::Alarm;
    use crate::ring::{Sound, Vibration};

    fn set(id: &str) -> Set {
        Set {
            id: id.to_string(),
            name: id.to_string(),
            sound: Sound::PhoneAlarm,
            vibration: Vibration::Standard,
            household: None,
        }
    }

    fn timer(name: &str, set_id: Option<&str>) -> Timer {
        Timer {
            id: name.to_string(),
            name: name.to_string(),
            duration_secs: 60,
            set_id: set_id.map(str::to_string),
            sound: None,
            pinned: false,
            position: None,
        }
    }

    fn alarm(id: &str, set_id: Option<&str>) -> AlarmOnPhone {
        AlarmOnPhone {
            alarm: Alarm {
                id: id.to_string(),
                name: None,
                minute_of_day: 390,
                weekdays: vec![],
                set_id: set_id.map(str::to_string),
                sound: None,
                armed_at_ms: 0.0,
                skipped_on: None,
                on_day: None,
            },
            ring_here: true,
            next_ring_ms: None,
            skipped_ring_ms: None,
            can_skip: false,
        }
    }

    fn names(group: &SetGroup) -> (Option<String>, Vec<String>, Vec<String>) {
        (
            group.set.as_ref().map(|s| s.id.clone()),
            group.timers.iter().map(|t| t.id.clone()).collect(),
            group.alarms.iter().map(|a| a.alarm.id.clone()).collect(),
        )
    }

    #[test]
    fn a_set_shows_its_timers_and_its_alarms_together() {
        let groups = group_by_set(
            vec![set("mornings")],
            vec![timer("tea", Some("mornings"))],
            vec![alarm("6:30", Some("mornings"))],
        );
        assert_eq!(
            groups.iter().map(names).collect::<Vec<_>>(),
            [(
                Some("mornings".to_string()),
                vec!["tea".to_string()],
                vec!["6:30".to_string()]
            )]
        );
    }

    #[test]
    fn an_empty_set_still_shows_so_things_can_be_added_to_it() {
        let groups = group_by_set(vec![set("workout")], vec![], vec![]);
        assert_eq!(groups.len(), 1);
        assert!(groups[0].timers.is_empty());
    }

    #[test]
    fn things_in_no_set_come_last_and_only_when_there_are_some() {
        let groups = group_by_set(vec![set("kitchen")], vec![timer("laundry", None)], vec![]);
        assert_eq!(groups.last().map(names).unwrap().0, None);
        assert_eq!(group_by_set(vec![set("kitchen")], vec![], vec![]).len(), 1);
    }

    #[test]
    fn a_timer_whose_set_was_deleted_shows_in_no_set() {
        let groups = group_by_set(
            vec![set("kitchen")],
            vec![timer("bread", Some("gone"))],
            vec![alarm("8:00", Some("gone"))],
        );
        assert_eq!(
            names(&groups[1]),
            (None, vec!["bread".to_string()], vec!["8:00".to_string()])
        );
    }
}
