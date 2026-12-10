//! Sets in the change log: named groups of timers, each with the sound and vibration its
//! timers ring with.

use change_graph::{merge, Change, Edit, Record};
use serde::{Deserialize, Serialize};

use crate::ring::{Sound, Vibration};
use crate::versions::{clashes, deleted_while_edited};

/// A set, as the app shows it.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct Set {
    pub id: String,
    pub name: String,
    pub sound: Sound,
    pub vibration: Vibration,
    /// The household it is shared with; none while it is private.
    pub household: Option<String>,
}

/// One field of a set, set to a new value.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum SetEdit {
    Name(String),
    Sound(Sound),
    Vibration(Vibration),
    /// Shared with a household, or (none) private to whoever made this change.
    Household(Option<String>),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum SetField {
    Name,
    Sound,
    Vibration,
    Household,
}

pub type SetChange = Change<SetEdit>;

/// A set part-way through the log; it exists once it has a name.
#[derive(Default, Clone)]
pub struct SetDraft {
    name: Option<String>,
    sound: Option<Sound>,
    vibration: Option<Vibration>,
    household: Option<String>,
}

impl Record for SetDraft {
    type Edit = SetEdit;
    type Field = SetField;

    fn field(edit: &SetEdit) -> SetField {
        match edit {
            SetEdit::Name(_) => SetField::Name,
            SetEdit::Sound(_) => SetField::Sound,
            SetEdit::Vibration(_) => SetField::Vibration,
            SetEdit::Household(_) => SetField::Household,
        }
    }

    fn apply(&mut self, edit: &SetEdit) {
        match edit {
            SetEdit::Name(name) => self.name = Some(name.clone()),
            SetEdit::Sound(sound) => self.sound = Some(sound.clone()),
            SetEdit::Vibration(vibration) => self.vibration = Some(*vibration),
            SetEdit::Household(household) => self.household = household.clone(),
        }
    }
}

impl SetDraft {
    /// Its sound, if set.
    pub fn sound(&self) -> Option<&Sound> {
        self.sound.as_ref()
    }

    /// The household it is shared with, if any.
    pub fn household(&self) -> Option<&String> {
        self.household.as_ref()
    }

    fn finish(self, id: String) -> Option<Set> {
        Some(Set {
            id,
            name: self.name?,
            sound: self.sound.unwrap_or(Sound::PhoneAlarm),
            vibration: self.vibration.unwrap_or(Vibration::Standard),
            household: self.household,
        })
    }
}

/// One version of a set in a clash: settle on it by its change id. No set: deleted.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct SetVersion {
    pub change_id: String,
    pub set: Option<Set>,
}

/// A set changed in the same way on two devices that hadn't seen each other's change.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct SetClash {
    pub set_id: String,
    pub versions: Vec<SetVersion>,
}

/// Every set clash waiting for the user.
pub fn set_clashes(changes: &[SetChange]) -> Vec<SetClash> {
    clashes::<SetDraft>(changes)
        .into_iter()
        .filter_map(|clash| clash.finished(|draft, id| draft.finish(id)))
        .map(|(set_id, versions)| SetClash {
            set_id,
            versions: versions
                .into_iter()
                .map(|v| SetVersion {
                    change_id: v.change_id,
                    set: v.record,
                })
                .collect(),
        })
        .collect()
}

/// Sets deleted on one device while another was still changing them, as they were.
pub fn sets_deleted_while_edited(changes: &[SetChange]) -> Vec<Set> {
    deleted_while_edited::<SetDraft>(changes)
        .into_iter()
        .filter_map(|(id, draft)| draft.finish(id))
        .collect()
}

/// The sets the log adds up to, by name.
pub fn sets(changes: &[SetChange]) -> Vec<Set> {
    let mut sets: Vec<Set> = merge::<SetDraft>(changes)
        .into_iter()
        .filter(|merged| !merged.deleted)
        .filter_map(|merged| merged.record.finish(merged.id))
        .collect();
    sets.sort_by(|a, b| a.name.cmp(&b.name).then_with(|| a.id.cmp(&b.id)));
    sets
}

/// The edits that change `before` into `after`: only the fields that differ, so edits to
/// different fields on two phones combine instead of clashing.
pub fn set_edits(before: Option<&Set>, after: &Set) -> Vec<Edit<SetEdit>> {
    let mut edits = Vec::new();
    if before.map(|s| &s.name) != Some(&after.name) {
        edits.push(Edit::Set(SetEdit::Name(after.name.clone())));
    }
    if before.map(|s| &s.sound) != Some(&after.sound) {
        edits.push(Edit::Set(SetEdit::Sound(after.sound.clone())));
    }
    if before.map(|s| s.vibration) != Some(after.vibration) {
        edits.push(Edit::Set(SetEdit::Vibration(after.vibration)));
    }
    // A new set is private without saying so; only a change of household is recorded.
    if before.map_or(after.household.is_some(), |s| {
        s.household != after.household
    }) {
        edits.push(Edit::Set(SetEdit::Household(after.household.clone())));
    }
    edits
}
