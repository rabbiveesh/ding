//! Saved timers in the change log: their fields, and the list the log adds up to.

use change_graph::{merge, Change, Edit, Record};
use serde::{Deserialize, Serialize};

/// A saved timer, as the app shows it.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct Timer {
    pub id: String,
    pub name: String,
    pub duration_secs: u32,
}

/// One field of a timer, set to a new value.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum TimerEdit {
    Name(String),
    DurationSecs(u32),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
#[serde(rename_all = "camelCase")]
pub enum TimerField {
    Name,
    DurationSecs,
}

/// A change to a timer, as storage keeps it.
pub type TimerChange = Change<TimerEdit>;

/// A timer part-way through the log; it exists once it has a name and a duration.
#[derive(Default, Debug, PartialEq)]
pub struct TimerDraft {
    name: Option<String>,
    duration_secs: Option<u32>,
}

impl Record for TimerDraft {
    type Edit = TimerEdit;
    type Field = TimerField;

    fn field(edit: &TimerEdit) -> TimerField {
        match edit {
            TimerEdit::Name(_) => TimerField::Name,
            TimerEdit::DurationSecs(_) => TimerField::DurationSecs,
        }
    }

    fn apply(&mut self, edit: &TimerEdit) {
        match edit {
            TimerEdit::Name(name) => self.name = Some(name.clone()),
            TimerEdit::DurationSecs(secs) => self.duration_secs = Some(*secs),
        }
    }
}

impl TimerDraft {
    fn finish(self, id: String) -> Option<Timer> {
        Some(Timer {
            id,
            name: self.name?,
            duration_secs: self.duration_secs?,
        })
    }
}

/// The saved timers the log adds up to, by name.
pub fn timers(changes: &[TimerChange]) -> Vec<Timer> {
    let mut timers: Vec<Timer> = merge::<TimerDraft>(changes)
        .into_iter()
        .filter(|merged| !merged.deleted)
        .filter_map(|merged| merged.record.finish(merged.id))
        .collect();
    timers.sort_by(|a, b| a.name.cmp(&b.name).then_with(|| a.id.cmp(&b.id)));
    timers
}

/// The edits that create a timer with this name and duration.
pub fn new_timer_edits(name: &str, duration_secs: u32) -> Vec<Edit<TimerEdit>> {
    vec![
        Edit::Set(TimerEdit::Name(name.to_string())),
        Edit::Set(TimerEdit::DurationSecs(duration_secs)),
    ]
}

#[cfg(test)]
mod tests {
    use super::*;
    use change_graph::{record, Stamp};

    fn stamp(at: f64) -> Stamp {
        Stamp {
            at,
            device: "phone".to_string(),
        }
    }

    #[test]
    fn a_new_timer_shows_up_with_its_name_and_duration() {
        let changes = record(&[], "t1", new_timer_edits("Eggs", 420), &stamp(1.0));
        assert_eq!(
            timers(&changes),
            vec![Timer {
                id: "t1".to_string(),
                name: "Eggs".to_string(),
                duration_secs: 420,
            }]
        );
    }

    #[test]
    fn renaming_a_timer_keeps_its_duration() {
        let mut changes = record(&[], "t1", new_timer_edits("Eggs", 420), &stamp(1.0));
        let rename = record(
            &changes,
            "t1",
            vec![Edit::Set(TimerEdit::Name("Soft eggs".to_string()))],
            &stamp(2.0),
        );
        changes.extend(rename);
        let list = timers(&changes);
        assert_eq!(list[0].name, "Soft eggs");
        assert_eq!(list[0].duration_secs, 420);
    }

    #[test]
    fn a_deleted_timer_disappears() {
        let mut changes = record(&[], "t1", new_timer_edits("Eggs", 420), &stamp(1.0));
        let delete = record(&changes, "t1", vec![Edit::Deleted(true)], &stamp(2.0));
        changes.extend(delete);
        assert!(timers(&changes).is_empty());
    }

    #[test]
    fn timers_are_listed_by_name() {
        let mut changes = record(&[], "a", new_timer_edits("Tea", 180), &stamp(1.0));
        let more = record(&changes, "b", new_timer_edits("Pasta", 600), &stamp(2.0));
        changes.extend(more);
        let names: Vec<String> = timers(&changes).into_iter().map(|t| t.name).collect();
        assert_eq!(names, vec!["Pasta", "Tea"]);
    }
}
