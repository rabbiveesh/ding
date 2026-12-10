//! One kind of data's change log on this device: read from the app's storage under its
//! own key prefix, and extended by new saves. Each save is stored as one entry.

use std::sync::{Arc, Mutex};

use change_graph::{record_all, Change, RecordEdit, Stamp};
use serde::{de::DeserializeOwned, Serialize};

use crate::error::DingError;
use crate::store::ChangeStore;
use crate::stored::{decode, encode, save_key};

pub struct Log<E> {
    store: Arc<dyn ChangeStore>,
    device: String,
    prefix: &'static str,
    changes: Mutex<Vec<Change<E>>>,
    unreadable: u32,
}

impl<E: Serialize + DeserializeOwned + Clone> Log<E> {
    /// Reads every save stored under `prefix`. `device` names this device in every change
    /// it records.
    pub fn open(
        store: Arc<dyn ChangeStore>,
        prefix: &'static str,
        device: String,
    ) -> Result<Self, DingError> {
        let mut changes = Vec::new();
        let mut unreadable = 0;
        for bytes in store.values_under(prefix.to_string())? {
            match decode(&bytes) {
                Ok(saved) => changes.extend(saved),
                Err(_) => unreadable += 1,
            }
        }
        Ok(Log {
            store,
            device,
            prefix,
            changes: Mutex::new(changes),
            unreadable,
        })
    }

    /// How many stored saves couldn't be read (damaged, or from a newer app). They are
    /// left in storage untouched and skipped.
    pub fn unreadable(&self) -> u32 {
        self.unreadable
    }

    /// Reads the log as it is now.
    pub fn read<T>(&self, f: impl FnOnce(&[Change<E>]) -> T) -> T {
        f(&self.changes.lock().expect("change log lock"))
    }

    /// Saves the edits `edits_for` returns, given the log as it is now, as one entry:
    /// stored whole or not at all, and only added to the log once stored.
    pub fn save<T>(
        &self,
        at_ms: f64,
        edits_for: impl FnOnce(&[Change<E>]) -> Result<(Vec<RecordEdit<E>>, T), DingError>,
    ) -> Result<T, DingError> {
        let mut changes = self.changes.lock().expect("change log lock");
        let (edits, result) = edits_for(&changes)?;
        // Change ids are `<device>.<at>.<n>`: two saves in the same millisecond (or after
        // the clock went back) would share ids, so each save is stamped after the last.
        let last_own = changes
            .iter()
            .filter(|c| c.device == self.device)
            .map(|c| c.at)
            .fold(f64::NEG_INFINITY, f64::max);
        let stamp = Stamp {
            at: at_ms.max(last_own + 1.0),
            device: self.device.clone(),
        };
        let new = record_all(&changes, edits, &stamp);
        if let Some(key) = save_key(self.prefix, &new) {
            self.store.put(key, encode(&new))?;
        }
        changes.extend(new);
        Ok(result)
    }
}

/// Edits to one record, in the shape `Log::save` takes.
pub fn edits_of<E>(
    record_id: &str,
    edits: impl IntoIterator<Item = change_graph::Edit<E>>,
) -> Vec<RecordEdit<E>> {
    edits
        .into_iter()
        .map(|edit| RecordEdit {
            record_id: record_id.to_string(),
            edit,
        })
        .collect()
}
