//! The saved timers on this device: their change log read through the app's storage, and
//! new edits recorded into it. Storage is the app's (`ChangeStore`); the rules are here.

use std::collections::BTreeSet;
use std::sync::Arc;

use change_graph::Edit;

use crate::error::DingError;
use crate::log::{edits_of, Log};
use crate::sharing::{hidden_placed, made_by, Sharing};
use crate::store::ChangeStore;
use crate::stored::TIMERS;
use crate::timers::{
    checked, timer_clashes, timer_edits, timers, timers_deleted_while_edited, Timer, TimerClash,
    TimerEdit, TimerError,
};

/// This device's saved timers.
#[derive(uniffi::Object)]
pub struct TimerBook {
    log: Log<TimerEdit>,
    sharing: Arc<Sharing>,
}

#[uniffi::export]
impl TimerBook {
    /// Reads the stored log. `device` names this device in every change it records;
    /// `sharing` says which timers its user sees.
    #[uniffi::constructor]
    pub fn open(
        store: Arc<dyn ChangeStore>,
        device: String,
        sharing: Arc<Sharing>,
    ) -> Result<Arc<Self>, DingError> {
        Ok(Arc::new(TimerBook {
            log: Log::open(store, TIMERS, device)?,
            sharing,
        }))
    }

    /// How many stored saves this app couldn't read (damaged, or from a newer version of
    /// the app). They are left in storage untouched and skipped.
    pub fn unreadable_saves(&self) -> u32 {
        self.log.unreadable()
    }

    /// Takes in saves that arrived in storage from elsewhere (through sync).
    pub fn reload(&self) -> Result<(), DingError> {
        self.log.reload()
    }

    /// Timers changed in the same way on two phones that hadn't seen each other's change.
    pub fn clashes(&self) -> Vec<TimerClash> {
        let hidden = self.hidden();
        self.log
            .read(timer_clashes)
            .into_iter()
            .filter(|c| !hidden.contains(&c.timer_id))
            .collect()
    }

    /// Timers deleted on one phone while another was still changing them, as they were:
    /// the user decides whether they stay deleted.
    pub fn deleted_while_edited(&self) -> Vec<Timer> {
        self.log.read(timers_deleted_while_edited)
    }

    /// Settles a clash on the version `change_id` made.
    pub fn settle(&self, change_id: String, at_ms: f64) -> Result<(), DingError> {
        self.log.settle(&change_id, at_ms)
    }

    /// Brings back a timer that was deleted while it was being changed elsewhere.
    pub fn restore(&self, timer_id: String, at_ms: f64) -> Result<(), DingError> {
        self.log.restore(&timer_id, at_ms)
    }

    /// The saved timers the user sees, by name.
    pub fn timers(&self) -> Vec<Timer> {
        let hidden = self.hidden();
        self.log
            .read(timers)
            .into_iter()
            .filter(|t| !hidden.contains(&t.id))
            .collect()
    }

    /// Saves a new timer, in the set `set_id` (or in none). `at_ms` is the device clock, in
    /// milliseconds since the epoch.
    pub fn add_timer(
        &self,
        name: String,
        duration_secs: u32,
        set_id: Option<String>,
        at_ms: f64,
    ) -> Result<Timer, DingError> {
        let timer = checked(Timer {
            id: uuid::Uuid::new_v4().to_string(),
            name,
            duration_secs,
            set_id,
            sound: None,
            pinned: false,
        })?;
        self.log.save(at_ms, |_| {
            Ok((edits_of(&timer.id, timer_edits(None, &timer)), ()))
        })?;
        Ok(timer)
    }

    /// Saves changes to a timer (its name, length, set or own sound), recording only the
    /// fields that changed.
    pub fn edit_timer(&self, timer: Timer, at_ms: f64) -> Result<Timer, DingError> {
        let timer = checked(timer)?;
        self.log.save(at_ms, |changes| {
            let before = timers(changes)
                .into_iter()
                .find(|t| t.id == timer.id)
                .ok_or_else(|| TimerError::Gone(timer.id.clone()))?;
            Ok((edits_of(&timer.id, timer_edits(Some(&before), &timer)), ()))
        })?;
        Ok(timer)
    }

    /// Deletes a saved timer.
    pub fn delete_timer(&self, id: String, at_ms: f64) -> Result<(), DingError> {
        self.log
            .save(at_ms, |_| Ok((edits_of(&id, [Edit::Deleted(true)]), ())))
    }
}

impl TimerBook {
    /// Who looks at these timers, and the sets that decide what they see.
    #[cfg(test)]
    pub(crate) fn sharing(&self) -> Arc<Sharing> {
        self.sharing.clone()
    }

    /// The ids of timers hidden from the user: in a set they don't see, or moved out of a
    /// shared set by the other person.
    fn hidden(&self) -> BTreeSet<String> {
        let Some(viewer) = self.sharing.viewer() else {
            return BTreeSet::new();
        };
        let (sets, hidden_sets) = self.sharing.set_view();
        self.log.read(|changes| {
            let placed = made_by(changes, |e| matches!(e, TimerEdit::SetId(_)));
            timers(changes)
                .into_iter()
                .filter(|t| {
                    let by = placed.get(&t.id).map(String::as_str);
                    hidden_placed(t.set_id.as_deref(), by, &sets, &hidden_sets, &viewer)
                })
                .map(|t| t.id)
                .collect()
        })
    }

    /// A book of timers on its own, as a phone with nobody signed in has it.
    #[cfg(test)]
    pub fn alone(store: Arc<dyn ChangeStore>, device: &str) -> Arc<Self> {
        let sharing = Sharing::open(store.clone(), device.to_string()).unwrap();
        TimerBook::open(store, device.to_string(), sharing).unwrap()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::memory::{BrokenStore, MemoryStore};

    #[test]
    fn a_saved_timer_is_still_there_after_reopening_the_app() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::alone(store.clone(), "phone");
        let eggs = book.add_timer("Eggs".to_string(), 420, None, 1.0).unwrap();

        let reopened = TimerBook::alone(store, "phone");
        assert_eq!(reopened.timers(), vec![eggs]);
    }

    #[test]
    fn a_timer_made_inside_a_set_is_in_that_set_after_reopening_the_app() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::alone(store.clone(), "phone");
        let bread = book
            .add_timer("Bread".to_string(), 2700, Some("baking".to_string()), 1.0)
            .unwrap();

        let reopened = TimerBook::alone(store, "phone");
        assert_eq!(reopened.timers(), vec![bread.clone()]);
        assert_eq!(bread.set_id.as_deref(), Some("baking"));
    }

    #[test]
    fn a_deleted_timer_stays_deleted_after_reopening_the_app() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::alone(store.clone(), "phone");
        let eggs = book.add_timer("Eggs".to_string(), 420, None, 1.0).unwrap();
        book.delete_timer(eggs.id, 2.0).unwrap();

        let reopened = TimerBook::alone(store, "phone");
        assert!(reopened.timers().is_empty());
    }

    #[test]
    fn saving_a_timer_writes_it_as_one_entry_so_it_is_never_half_saved() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::alone(store.clone(), "phone");
        book.add_timer("Eggs".to_string(), 420, None, 1.0).unwrap();
        assert_eq!(store.0.lock().unwrap().len(), 1);
    }

    #[test]
    fn a_damaged_entry_is_skipped_and_counted_without_losing_the_other_timers() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::alone(store.clone(), "phone");
        let eggs = book.add_timer("Eggs".to_string(), 420, None, 1.0).unwrap();
        store
            .put("changes:zzz".to_string(), b"not json".to_vec())
            .unwrap();
        store
            .put("changes:zzzz".to_string(), br#"{"format":99}"#.to_vec())
            .unwrap();

        let reopened = TimerBook::alone(store, "phone");
        assert_eq!(reopened.timers(), vec![eggs]);
        assert_eq!(reopened.unreadable_saves(), 2);
    }

    #[test]
    fn a_timer_moved_into_a_set_with_its_own_sound_keeps_both_after_reopening_the_app() {
        let store = Arc::new(MemoryStore::default());
        let book = TimerBook::alone(store.clone(), "phone");
        let eggs = book.add_timer("Eggs".to_string(), 420, None, 1.0).unwrap();
        let edited = book
            .edit_timer(
                Timer {
                    set_id: Some("s1".to_string()),
                    sound: Some(crate::ring::Sound::Bundled {
                        id: "chime".to_string(),
                    }),
                    ..eggs
                },
                2.0,
            )
            .unwrap();

        let reopened = TimerBook::alone(store, "phone");
        assert_eq!(reopened.timers(), vec![edited]);
    }

    #[test]
    fn editing_a_deleted_timer_says_it_was_deleted() {
        let book = TimerBook::alone(Arc::new(MemoryStore::default()), "phone");
        let eggs = book.add_timer("Eggs".to_string(), 420, None, 1.0).unwrap();
        book.delete_timer(eggs.id.clone(), 2.0).unwrap();
        let error = book.edit_timer(eggs, 3.0).unwrap_err();
        assert_eq!(error.to_string(), "That timer has been deleted.");
    }

    #[test]
    fn a_timer_that_fails_to_save_is_not_shown_as_saved() {
        let book = TimerBook::alone(Arc::new(BrokenStore), "phone");
        let error = book
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap_err();
        assert_eq!(
            error.to_string(),
            "Couldn't save on this phone. Please try again."
        );
        assert!(book.timers().is_empty());
    }
}
