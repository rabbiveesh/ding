//! Sets in the change log: named groups of timers, each with the sound and vibration its
//! timers ring with.

use change_graph::{merge, Change, Edit, Record};
use serde::{Deserialize, Serialize};

use crate::ring::{Sound, Vibration};

/// A set, as the app shows it.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct Set {
    pub id: String,
    pub name: String,
    pub sound: Sound,
    pub vibration: Vibration,
}

/// One field of a set, set to a new value.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum SetEdit {
    Name(String),
    Sound(Sound),
    Vibration(Vibration),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum SetField {
    Name,
    Sound,
    Vibration,
}

pub type SetChange = Change<SetEdit>;

/// A set part-way through the log; it exists once it has a name.
#[derive(Default)]
pub struct SetDraft {
    name: Option<String>,
    sound: Option<Sound>,
    vibration: Option<Vibration>,
}

impl Record for SetDraft {
    type Edit = SetEdit;
    type Field = SetField;

    fn field(edit: &SetEdit) -> SetField {
        match edit {
            SetEdit::Name(_) => SetField::Name,
            SetEdit::Sound(_) => SetField::Sound,
            SetEdit::Vibration(_) => SetField::Vibration,
        }
    }

    fn apply(&mut self, edit: &SetEdit) {
        match edit {
            SetEdit::Name(name) => self.name = Some(name.clone()),
            SetEdit::Sound(sound) => self.sound = Some(sound.clone()),
            SetEdit::Vibration(vibration) => self.vibration = Some(*vibration),
        }
    }
}

/// The sets the log adds up to, by name.
pub fn sets(changes: &[SetChange]) -> Vec<Set> {
    let mut sets: Vec<Set> = merge::<SetDraft>(changes)
        .into_iter()
        .filter(|merged| !merged.deleted)
        .filter_map(|merged| {
            let draft = merged.record;
            Some(Set {
                id: merged.id,
                name: draft.name?,
                sound: draft.sound.unwrap_or(Sound::PhoneAlarm),
                vibration: draft.vibration.unwrap_or(Vibration::Standard),
            })
        })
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
    edits
}
