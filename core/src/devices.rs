//! Whose each device is. A device notes, once someone signs in on it, that it is theirs; the
//! note syncs to the user's own space and their households, so every phone can tell the
//! user's own changes from the other person's.

use std::collections::BTreeMap;

use change_graph::{merge, Change, Record};
use serde::{Deserialize, Serialize};

/// One field of a device.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum DeviceEdit {
    /// The user (by uid) signed in on it.
    Owner(String),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum DeviceField {
    Owner,
}

pub type DeviceChange = Change<DeviceEdit>;

#[derive(Default, Clone)]
pub struct DeviceDraft {
    owner: Option<String>,
}

impl Record for DeviceDraft {
    type Edit = DeviceEdit;
    type Field = DeviceField;

    fn field(_: &DeviceEdit) -> DeviceField {
        DeviceField::Owner
    }

    fn apply(&mut self, edit: &DeviceEdit) {
        match edit {
            DeviceEdit::Owner(uid) => self.owner = Some(uid.clone()),
        }
    }
}

/// Each device's user, by device id.
pub fn owners(changes: &[DeviceChange]) -> BTreeMap<String, String> {
    merge::<DeviceDraft>(changes)
        .into_iter()
        .filter(|m| !m.deleted)
        .filter_map(|m| Some((m.id, m.record.owner?)))
        .collect()
}
