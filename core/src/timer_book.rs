//! The saved timers on this device: their change log read through the app's storage, and
//! new edits recorded into it. Storage is the app's (`ChangeStore`); the rules are here.

use std::sync::Arc;

use change_graph::Edit;

use crate::error::DingError;
use crate::log::{edits_of, Log};
use crate::store::ChangeStore;
use crate::stored::TIMERS;
use crate::timers::{new_timer_edits, timers, Timer, TimerEdit};

/// This device's saved timers.
#[derive(uniffi::Object)]
pub struct TimerBook {
    log: Log<TimerEdit>,
}

#[uniffi::export]
impl TimerBook {
    /// Reads the stored log. `device` names this device in every change it records.
    #[uniffi::constructor]
    pub fn open(store: Arc<dyn ChangeStore>, device: String) -> Result<Arc<Self>, DingError> {
        Ok(Arc::new(TimerBook {
            log: Log::open(store, TIMERS, device)?,
        }))
    }

    /// How many stored saves this app couldn't read (damaged, or from a newer version of
    /// the app). They are left in storage untouched and skipped.
    pub fn unreadable_saves(&self) -> u32 {
        self.log.unreadable()
    }

    /// The saved timers, by name.
    pub fn timers(&self) -> Vec<Timer> {
        self.log.read(timers)
    }

    /// Saves a new timer. `at_ms` is the device clock, in milliseconds since the epoch.
    pub fn add_timer(
        &self,
        name: String,
        duration_secs: u32,
        at_ms: f64,
    ) -> Result<Timer, DingError> {
        let id = uuid::Uuid::new_v4().to_string();
        self.log.save(at_ms, |_| {
            Ok((edits_of(&id, new_timer_edits(&name, duration_secs)), ()))
        })?;
        Ok(Timer {
            id,
            name,
            duration_secs,
        })
    }

    /// Deletes a saved timer.
    pub fn delete_timer(&self, id: String, at_ms: f64) -> Result<(), DingError> {
        self.log
            .save(at_ms, |_| Ok((edits_of(&id, [Edit::Deleted(true)]), ())))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::memory::{BrokenStore, MemoryStore};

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
        let book = TimerBook::open(Arc::new(BrokenStore), "phone".to_string()).unwrap();
        let error = book.add_timer("Eggs".to_string(), 420, 1.0).unwrap_err();
        assert_eq!(
            error.to_string(),
            "Couldn't save on this phone. Please try again."
        );
        assert!(book.timers().is_empty());
    }
}
