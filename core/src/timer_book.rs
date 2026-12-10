//! The saved timers on this device: the stored log read through the app's storage, and
//! new edits recorded into it. Storage is the app's (`ChangeStore`); the rules are here.

use std::sync::{Arc, Mutex};

use change_graph::{record, Edit, Stamp};

use crate::error::{DingError, UserFacing};
use crate::stored::{decode, encode, save_key, CHANGE_KEY_PREFIX};
use crate::timers::{new_timer_edits, timers, Timer, TimerChange};

/// Storage failed in the app.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum StoreError {
    #[error("storage failed: {reason}")]
    Failed { reason: String },
}

impl From<uniffi::UnexpectedUniFFICallbackError> for StoreError {
    fn from(error: uniffi::UnexpectedUniFFICallbackError) -> Self {
        StoreError::Failed {
            reason: error.reason,
        }
    }
}

/// Where the app keeps the change log: plain keys and opaque values, the same shape as an
/// unstorage driver. It knows nothing about timers; implemented in Kotlin.
#[uniffi::export(with_foreign)]
pub trait ChangeStore: Send + Sync {
    /// Keeps `value` under `key`, whole or not at all. Keys are unique per save, so
    /// nothing is overwritten.
    fn put(&self, key: String, value: Vec<u8>) -> Result<(), StoreError>;
    /// Every value whose key starts with `prefix`.
    fn values_under(&self, prefix: String) -> Result<Vec<Vec<u8>>, StoreError>;
}

impl UserFacing for StoreError {
    fn user_message(&self) -> String {
        match self {
            StoreError::Failed { .. } => {
                "Couldn't save on this phone. Please try again.".to_string()
            }
        }
    }
}

/// This device's saved timers.
#[derive(uniffi::Object)]
pub struct TimerBook {
    store: Arc<dyn ChangeStore>,
    device: String,
    changes: Mutex<Vec<TimerChange>>,
    unreadable: u32,
}

#[uniffi::export]
impl TimerBook {
    /// Reads the stored log. `device` names this device in every change it records.
    #[uniffi::constructor]
    pub fn open(store: Arc<dyn ChangeStore>, device: String) -> Result<Arc<Self>, DingError> {
        let mut changes = Vec::new();
        let mut unreadable = 0;
        for bytes in store.values_under(CHANGE_KEY_PREFIX.to_string())? {
            match decode(&bytes) {
                Ok(saved) => changes.extend(saved),
                Err(_) => unreadable += 1,
            }
        }
        Ok(Arc::new(TimerBook {
            store,
            device,
            changes: Mutex::new(changes),
            unreadable,
        }))
    }

    /// How many stored saves this app couldn't read (damaged, or from a newer version of
    /// the app). They are left in storage untouched and skipped.
    pub fn unreadable_saves(&self) -> u32 {
        self.unreadable
    }

    /// The saved timers, by name.
    pub fn timers(&self) -> Vec<Timer> {
        timers(&self.changes.lock().expect("timer log lock"))
    }

    /// Saves a new timer. `at_ms` is the device clock, in milliseconds since the epoch.
    pub fn add_timer(
        &self,
        name: String,
        duration_secs: u32,
        at_ms: f64,
    ) -> Result<Timer, DingError> {
        let id = uuid::Uuid::new_v4().to_string();
        self.record(&id, new_timer_edits(&name, duration_secs), at_ms)?;
        Ok(Timer {
            id,
            name,
            duration_secs,
        })
    }

    /// Deletes a saved timer.
    pub fn delete_timer(&self, id: String, at_ms: f64) -> Result<(), DingError> {
        self.record(&id, vec![Edit::Deleted(true)], at_ms)
    }
}

impl TimerBook {
    fn record(
        &self,
        id: &str,
        edits: Vec<Edit<crate::timers::TimerEdit>>,
        at_ms: f64,
    ) -> Result<(), DingError> {
        let stamp = Stamp {
            at: at_ms,
            device: self.device.clone(),
        };
        let mut changes = self.changes.lock().expect("timer log lock");
        let new = record(&changes, id, edits, &stamp);
        if let Some(key) = save_key(&new) {
            self.store.put(key, encode(&new))?;
        }
        changes.extend(new);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeMap;

    #[derive(Default)]
    struct MemoryStore(Mutex<BTreeMap<String, Vec<u8>>>);

    impl ChangeStore for MemoryStore {
        fn put(&self, key: String, value: Vec<u8>) -> Result<(), StoreError> {
            self.0.lock().unwrap().insert(key, value);
            Ok(())
        }
        fn values_under(&self, prefix: String) -> Result<Vec<Vec<u8>>, StoreError> {
            Ok(self
                .0
                .lock()
                .unwrap()
                .iter()
                .filter(|(key, _)| key.starts_with(&prefix))
                .map(|(_, value)| value.clone())
                .collect())
        }
    }

    #[test]
    fn a_saved_timer_is_still_there_after_reopening_the_app() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::open(store.clone(), "phone".to_string()).unwrap();
        let eggs = book.add_timer("Eggs".to_string(), 420, 1.0).unwrap();

        let reopened = TimerBook::open(store, "phone".to_string()).unwrap();
        assert_eq!(reopened.timers(), vec![eggs]);
    }

    #[test]
    fn a_deleted_timer_stays_deleted_after_reopening_the_app() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::open(store.clone(), "phone".to_string()).unwrap();
        let eggs = book.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        book.delete_timer(eggs.id, 2.0).unwrap();

        let reopened = TimerBook::open(store, "phone".to_string()).unwrap();
        assert!(reopened.timers().is_empty());
    }

    #[test]
    fn saving_a_timer_writes_it_as_one_entry_so_it_is_never_half_saved() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::open(store.clone(), "phone".to_string()).unwrap();
        book.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        assert_eq!(store.0.lock().unwrap().len(), 1);
    }

    #[test]
    fn a_damaged_entry_is_skipped_and_counted_without_losing_the_other_timers() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::open(store.clone(), "phone".to_string()).unwrap();
        let eggs = book.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        store
            .put("changes:zzz".to_string(), b"not json".to_vec())
            .unwrap();
        store
            .put("changes:zzzz".to_string(), br#"{"format":99}"#.to_vec())
            .unwrap();

        let reopened = TimerBook::open(store, "phone".to_string()).unwrap();
        assert_eq!(reopened.timers(), vec![eggs]);
        assert_eq!(reopened.unreadable_saves(), 2);
    }

    #[test]
    fn a_timer_that_fails_to_save_is_not_shown_as_saved() {
        struct BrokenStore;
        impl ChangeStore for BrokenStore {
            fn put(&self, _: String, _: Vec<u8>) -> Result<(), StoreError> {
                Err(StoreError::Failed {
                    reason: "disk full".to_string(),
                })
            }
            fn values_under(&self, _: String) -> Result<Vec<Vec<u8>>, StoreError> {
                Ok(vec![])
            }
        }
        let book = TimerBook::open(Arc::new(BrokenStore), "phone".to_string()).unwrap();
        let error = book.add_timer("Eggs".to_string(), 420, 1.0).unwrap_err();
        assert_eq!(
            error.to_string(),
            "Couldn't save on this phone. Please try again."
        );
        assert!(book.timers().is_empty());
    }
}
