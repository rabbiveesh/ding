//! Saved timers in the change log: their fields, and the list the log adds up to.

use change_graph::{merge, Change, Edit, Record};
use serde::{Deserialize, Serialize};

use crate::error::UserFacing;
use crate::ring::Sound;
use crate::versions::{clashes, deleted_while_edited};

/// A saved timer, as the app shows it.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct Timer {
    pub id: String,
    pub name: String,
    pub duration_secs: u32,
    /// The set it belongs to, if any.
    pub set_id: Option<String>,
    /// Its own sound, instead of its set's.
    pub sound: Option<Sound>,
    /// Shown on the home screen widget.
    pub pinned: bool,
    /// Where it comes in its set, once the user has put the set's timers in order; those
    /// without one come after, by name.
    pub position: Option<u32>,
}

/// One field of a timer, set to a new value.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum TimerEdit {
    Name(String),
    DurationSecs(u32),
    SetId(Option<String>),
    Sound(Option<Sound>),
    Pinned(bool),
    Position(Option<u32>),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
#[serde(rename_all = "camelCase")]
pub enum TimerField {
    Name,
    DurationSecs,
    SetId,
    Sound,
    Pinned,
    Position,
}

/// A change to a timer, as storage keeps it.
pub type TimerChange = Change<TimerEdit>;

/// A timer part-way through the log; it exists once it has a name and a duration.
#[derive(Default, Debug, PartialEq, Clone)]
pub struct TimerDraft {
    name: Option<String>,
    duration_secs: Option<u32>,
    set_id: Option<String>,
    sound: Option<Sound>,
    pinned: bool,
    position: Option<u32>,
}

impl Record for TimerDraft {
    type Edit = TimerEdit;
    type Field = TimerField;

    fn field(edit: &TimerEdit) -> TimerField {
        match edit {
            TimerEdit::Name(_) => TimerField::Name,
            TimerEdit::DurationSecs(_) => TimerField::DurationSecs,
            TimerEdit::SetId(_) => TimerField::SetId,
            TimerEdit::Sound(_) => TimerField::Sound,
            TimerEdit::Pinned(_) => TimerField::Pinned,
            TimerEdit::Position(_) => TimerField::Position,
        }
    }

    fn apply(&mut self, edit: &TimerEdit) {
        match edit {
            TimerEdit::Name(name) => self.name = Some(name.clone()),
            TimerEdit::DurationSecs(secs) => self.duration_secs = Some(*secs),
            TimerEdit::SetId(set_id) => self.set_id = set_id.clone(),
            TimerEdit::Sound(sound) => self.sound = sound.clone(),
            TimerEdit::Pinned(pinned) => self.pinned = *pinned,
            TimerEdit::Position(position) => self.position = *position,
        }
    }
}

impl TimerDraft {
    /// Its own sound, if any.
    pub fn sound(&self) -> Option<&Sound> {
        self.sound.as_ref()
    }

    /// The set it is in, if any.
    pub fn set_id(&self) -> Option<&String> {
        self.set_id.as_ref()
    }

    fn finish(self, id: String) -> Option<Timer> {
        Some(Timer {
            id,
            name: self.name?,
            duration_secs: self.duration_secs?,
            set_id: self.set_id,
            sound: self.sound,
            pinned: self.pinned,
            position: self.position,
        })
    }
}

/// The saved timers the log adds up to, in the order the user put them (by position), then
/// the rest by name, numbers by their value ("2 Rise" before "10 Bake"). This is also the
/// order a set's timers run in as a series.
pub fn timers(changes: &[TimerChange]) -> Vec<Timer> {
    let mut timers: Vec<Timer> = merge::<TimerDraft>(changes)
        .into_iter()
        .filter(|merged| !merged.deleted)
        .filter_map(|merged| merged.record.finish(merged.id))
        .collect();
    timers.sort_by(|a, b| {
        a.position
            .unwrap_or(u32::MAX)
            .cmp(&b.position.unwrap_or(u32::MAX))
            .then_with(|| natord::compare(&a.name, &b.name))
            .then_with(|| a.id.cmp(&b.id))
    });
    timers
}

/// One version of a timer in a clash: settle on it by its change id. No timer: deleted.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct TimerVersion {
    pub change_id: String,
    pub timer: Option<Timer>,
}

/// A timer changed in the same way on two devices that hadn't seen each other's change:
/// the versions to pick from, newest (the one showing) first.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct TimerClash {
    pub timer_id: String,
    pub versions: Vec<TimerVersion>,
}

/// Every timer clash waiting for the user.
pub fn timer_clashes(changes: &[TimerChange]) -> Vec<TimerClash> {
    clashes::<TimerDraft>(changes)
        .into_iter()
        .filter_map(|clash| clash.finished(|draft, id| draft.finish(id)))
        .map(|(timer_id, versions)| TimerClash {
            timer_id,
            versions: versions
                .into_iter()
                .map(|v| TimerVersion {
                    change_id: v.change_id,
                    timer: v.record,
                })
                .collect(),
        })
        .collect()
}

/// Timers deleted on one device while another was still changing them, as they were.
pub fn timers_deleted_while_edited(changes: &[TimerChange]) -> Vec<Timer> {
    deleted_while_edited::<TimerDraft>(changes)
        .into_iter()
        .filter_map(|(id, draft)| draft.finish(id))
        .collect()
}

/// The edits that create a timer with this name and duration (for tests that build logs).
#[cfg(test)]
pub fn new_timer_edits(name: &str, duration_secs: u32) -> Vec<Edit<TimerEdit>> {
    vec![
        Edit::Set(TimerEdit::Name(name.to_string())),
        Edit::Set(TimerEdit::DurationSecs(duration_secs)),
    ]
}

/// Why a timer can't be saved as it is.
#[derive(Debug, thiserror::Error, PartialEq)]
pub enum TimerError {
    #[error("a timer needs a name")]
    NoName,
    #[error("a timer needs a length")]
    NoTime,
    #[error("timer {0} is gone")]
    Gone(String),
}

impl UserFacing for TimerError {
    fn user_message(&self) -> String {
        match self {
            TimerError::NoName => "Give the timer a name.",
            TimerError::NoTime => "Type how long the timer should run.",
            TimerError::Gone(_) => "That timer has been deleted.",
        }
        .to_string()
    }
}

/// The timer as it would be saved: a trimmed name, checked to be usable.
pub fn checked(mut timer: Timer) -> Result<Timer, TimerError> {
    timer.name = timer.name.trim().to_string();
    if timer.name.is_empty() {
        return Err(TimerError::NoName);
    }
    if timer.duration_secs == 0 {
        return Err(TimerError::NoTime);
    }
    Ok(timer)
}

/// The edits that change `before` into `after`: only the fields that differ, so edits to
/// different fields on two phones combine instead of clashing.
pub fn timer_edits(before: Option<&Timer>, after: &Timer) -> Vec<Edit<TimerEdit>> {
    let mut edits = Vec::new();
    if before.map(|t| &t.name) != Some(&after.name) {
        edits.push(Edit::Set(TimerEdit::Name(after.name.clone())));
    }
    if before.map(|t| t.duration_secs) != Some(after.duration_secs) {
        edits.push(Edit::Set(TimerEdit::DurationSecs(after.duration_secs)));
    }
    if before.map_or(after.set_id.is_some(), |t| t.set_id != after.set_id) {
        edits.push(Edit::Set(TimerEdit::SetId(after.set_id.clone())));
    }
    if before.map_or(after.sound.is_some(), |t| t.sound != after.sound) {
        edits.push(Edit::Set(TimerEdit::Sound(after.sound.clone())));
    }
    if before.map_or(after.pinned, |t| t.pinned != after.pinned) {
        edits.push(Edit::Set(TimerEdit::Pinned(after.pinned)));
    }
    // A timer moved to another set goes to the end of it, not to its old place.
    let moved = before.is_some_and(|t| t.set_id != after.set_id);
    let position = if moved { None } else { after.position };
    if before.map_or(position.is_some(), |t| t.position != position) {
        edits.push(Edit::Set(TimerEdit::Position(position)));
    }
    edits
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
                set_id: None,
                sound: None,
                pinned: false,
                position: None,
            }]
        );
    }

    #[test]
    fn numbered_steps_are_in_number_order_so_step_ten_comes_after_step_two() {
        let mut changes = record(&[], "a", new_timer_edits("10 Bake", 60), &stamp(1.0));
        let more = record(&changes, "b", new_timer_edits("2 Rise", 60), &stamp(2.0));
        changes.extend(more);
        let names: Vec<String> = timers(&changes).into_iter().map(|t| t.name).collect();
        assert_eq!(names, ["2 Rise", "10 Bake"]);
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

    #[test]
    fn timers_saved_before_sets_existed_still_read_and_belong_to_no_set() {
        let stored = r#"{"format":2,"changes":[
            {"id":"p.1.000000","recordId":"t1","parents":[],"at":1.0,"device":"p","edit":{"op":"set","value":{"field":"name","value":"Eggs"}}},
            {"id":"p.1.000001","recordId":"t1","parents":[],"at":1.0,"device":"p","edit":{"op":"set","value":{"field":"durationSecs","value":420}}}]}"#;
        let changes: Vec<TimerChange> = crate::stored::decode(stored.as_bytes()).unwrap();
        let list = timers(&changes);
        assert_eq!(list[0].name, "Eggs");
        assert_eq!(list[0].set_id, None);
        assert_eq!(list[0].sound, None);
    }

    #[test]
    fn moving_a_timer_to_a_set_records_only_that() {
        let before = timers(&record(
            &[],
            "t1",
            new_timer_edits("Eggs", 420),
            &stamp(1.0),
        ))
        .remove(0);
        let after = Timer {
            set_id: Some("s1".to_string()),
            ..before.clone()
        };
        assert_eq!(
            timer_edits(Some(&before), &after),
            vec![Edit::Set(TimerEdit::SetId(Some("s1".to_string())))]
        );
    }

    #[test]
    fn a_timer_without_a_name_or_length_is_refused() {
        let timer = |name: &str, secs| Timer {
            id: "t1".to_string(),
            name: name.to_string(),
            duration_secs: secs,
            set_id: None,
            sound: None,
            pinned: false,
            position: None,
        };
        assert_eq!(checked(timer("  ", 60)), Err(TimerError::NoName));
        assert_eq!(checked(timer("Tea", 0)), Err(TimerError::NoTime));
        assert_eq!(checked(timer(" Tea ", 60)).unwrap().name, "Tea");
    }
}
