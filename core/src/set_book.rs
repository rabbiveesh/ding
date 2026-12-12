//! This device's sets, kept in their own change log, and what each timer rings with.

use std::sync::Arc;

use change_graph::Edit;

use crate::error::{DingError, UserFacing};
use crate::log::{edits_of, Log};
use crate::ring::{ring_for, Ring, Sound, Vibration};
use crate::sets::{
    set_clashes, set_edits, sets, sets_deleted_while_edited, Set, SetClash, SetEdit,
};
use crate::sharing::{made_by, Sharing};
use crate::timer_book::TimerBook;

/// Why a set can't be saved as it is.
#[derive(Debug, thiserror::Error, PartialEq)]
pub enum SetError {
    #[error("a set needs a name")]
    NoName,
    #[error("set {0} is gone")]
    Gone(String),
}

impl UserFacing for SetError {
    fn user_message(&self) -> String {
        match self {
            SetError::NoName => "Give the set a name.",
            SetError::Gone(_) => "That set has been deleted.",
        }
        .to_string()
    }
}

/// This device's sets.
#[derive(uniffi::Object)]
pub struct SetBook {
    sharing: Arc<Sharing>,
    timers: Arc<TimerBook>,
}

#[uniffi::export]
impl SetBook {
    /// The sets, which `sharing` keeps (they decide what else its user sees). `timers` are
    /// the saved timers whose rings it works out.
    #[uniffi::constructor]
    pub fn open(sharing: Arc<Sharing>, timers: Arc<TimerBook>) -> Result<Arc<Self>, DingError> {
        Ok(Arc::new(SetBook { sharing, timers }))
    }

    /// How many stored saves of sets this app couldn't read.
    pub fn unreadable_saves(&self) -> u32 {
        self.log().unreadable()
    }

    /// Takes in saves that arrived in storage from elsewhere (through sync).
    pub fn reload(&self) -> Result<(), DingError> {
        self.sharing.reload()
    }

    /// Sets changed in the same way on two phones that hadn't seen each other's change.
    pub fn clashes(&self) -> Vec<SetClash> {
        self.log().read(set_clashes)
    }

    /// Sets deleted on one phone while another was still changing them, as they were:
    /// the user decides whether they stay deleted.
    pub fn deleted_while_edited(&self) -> Vec<Set> {
        self.log().read(sets_deleted_while_edited)
    }

    /// Settles a clash on the version `change_id` made.
    pub fn settle(&self, change_id: String, at_ms: f64) -> Result<(), DingError> {
        self.log().settle(&change_id, at_ms)
    }

    /// Brings back a set that was deleted while it was being changed elsewhere.
    pub fn restore(&self, set_id: String, at_ms: f64) -> Result<(), DingError> {
        self.log().restore(&set_id, at_ms)
    }

    /// The sets the user sees, by name.
    pub fn sets(&self) -> Vec<Set> {
        let (_, hidden) = self.sharing.set_view();
        self.log()
            .read(sets)
            .into_iter()
            .filter(|s| !hidden.contains(&s.id))
            .collect()
    }

    /// Shares a set with `household`, or (none) takes it back to private, along with its
    /// timers and alarms. The other person's run history of them is theirs to keep.
    pub fn share(
        &self,
        set_id: String,
        household: Option<String>,
        at_ms: f64,
    ) -> Result<(), DingError> {
        self.log().save(at_ms, |changes| {
            sets(changes)
                .into_iter()
                .find(|s| s.id == set_id)
                .ok_or_else(|| SetError::Gone(set_id.clone()))?;
            Ok((
                edits_of(&set_id, [Edit::Set(SetEdit::Household(household))]),
                (),
            ))
        })
    }

    /// Saves a new set.
    pub fn add_set(
        &self,
        name: String,
        sound: Sound,
        vibration: Vibration,
        at_ms: f64,
    ) -> Result<Set, DingError> {
        let set = checked(Set {
            id: uuid::Uuid::new_v4().to_string(),
            name,
            sound,
            vibration,
            household: None,
        })?;
        self.log().save(at_ms, |_| {
            Ok((edits_of(&set.id, set_edits(None, &set)), ()))
        })?;
        Ok(set)
    }

    /// Saves changes to a set, recording only the fields that changed.
    pub fn edit_set(&self, set: Set, at_ms: f64) -> Result<Set, DingError> {
        let set = checked(set)?;
        self.log().save(at_ms, |changes| {
            let before = sets(changes)
                .into_iter()
                .find(|s| s.id == set.id)
                .ok_or_else(|| SetError::Gone(set.id.clone()))?;
            Ok((edits_of(&set.id, set_edits(Some(&before), &set)), ()))
        })?;
        Ok(set)
    }

    /// Before the user leaves `household`: the sets they made that are shared there are taken
    /// back to private, so they stay with them; the other person's stay with the other person.
    pub fn take_back_own(&self, household: String, at_ms: f64) -> Result<(), DingError> {
        let Some(viewer) = self.sharing.viewer() else {
            return Ok(());
        };
        self.log().save(at_ms, |changes| {
            let made_by = made_by(changes, |_| false);
            let edits = sets(changes)
                .into_iter()
                .filter(|s| s.household.as_ref() == Some(&household))
                .filter(|s| {
                    made_by
                        .get(&s.id)
                        .is_some_and(|d| viewer.devices.contains(d))
                })
                .flat_map(|s| edits_of(&s.id, [Edit::Set(SetEdit::Household(None))]))
                .collect();
            Ok((edits, ()))
        })
    }

    /// The user's own sets shared with a household they are no longer in (say one they
    /// started alone and left by joining someone else's) move to the household they are in
    /// now, or, in none or several, back to private. Returns how many moved.
    pub fn rehome_strays(&self, at_ms: f64) -> Result<u32, DingError> {
        let Some(viewer) = self.sharing.viewer() else {
            return Ok(0);
        };
        let home = match viewer.households.len() {
            1 => viewer.households.iter().next().cloned(),
            _ => None,
        };
        self.log().save(at_ms, |changes| {
            let made_by = made_by(changes, |_| false);
            let edits: Vec<_> = sets(changes)
                .into_iter()
                .filter(|s| {
                    s.household
                        .as_ref()
                        .is_some_and(|h| !viewer.households.contains(h))
                })
                .filter(|s| {
                    made_by
                        .get(&s.id)
                        .is_some_and(|d| viewer.devices.contains(d))
                })
                .flat_map(|s| edits_of(&s.id, [Edit::Set(SetEdit::Household(home.clone()))]))
                .collect();
            let moved = edits.len() as u32;
            Ok((edits, moved))
        })
    }

    /// Deletes a set. Its timers stay, in no set.
    pub fn delete_set(&self, id: String, at_ms: f64) -> Result<(), DingError> {
        self.log()
            .save(at_ms, |_| Ok((edits_of(&id, [Edit::Deleted(true)]), ())))
    }

    /// What a timer rings with: its own sound or its set's, and its set's vibration. A
    /// one-off (no timer id) rings with the phone's alarm sound.
    pub fn ring_for(&self, timer_id: Option<String>) -> Ring {
        ring_for(timer_id.as_deref(), &self.timers.timers(), &self.sets())
    }
}

impl SetBook {
    /// Who looks at the sets, and so at their timers and alarms.
    pub(crate) fn sharing(&self) -> &Arc<Sharing> {
        &self.sharing
    }

    fn log(&self) -> &Log<SetEdit> {
        &self.sharing.sets
    }
}

fn checked(mut set: Set) -> Result<Set, SetError> {
    set.name = set.name.trim().to_string();
    if set.name.is_empty() {
        return Err(SetError::NoName);
    }
    Ok(set)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::memory::MemoryStore;
    use crate::timers::Timer;

    fn open(store: Arc<MemoryStore>) -> (Arc<TimerBook>, Arc<SetBook>) {
        let timers = TimerBook::alone(store.clone(), "phone");
        let sets = SetBook::open(timers.sharing(), timers.clone()).unwrap();
        (timers, sets)
    }

    fn chime() -> Sound {
        Sound::Bundled {
            id: "chime".to_string(),
        }
    }

    #[test]
    fn a_new_set_is_still_there_after_reopening_the_app() {
        let store = Arc::new(MemoryStore::default());
        let (_, book) = open(store.clone());
        let baking = book
            .add_set("Baking".to_string(), chime(), Vibration::Long, 1.0)
            .unwrap();
        let (_, reopened) = open(store);
        assert_eq!(reopened.sets(), vec![baking]);
    }

    #[test]
    fn a_timer_put_in_a_set_rings_with_the_sets_sound() {
        let (timers, sets) = open(Arc::new(MemoryStore::default()));
        let baking = sets
            .add_set("Baking".to_string(), chime(), Vibration::Long, 1.0)
            .unwrap();
        let bread = timers
            .add_timer("Bread".to_string(), 1800, None, 2.0)
            .unwrap();
        timers
            .edit_timer(
                Timer {
                    set_id: Some(baking.id),
                    ..bread.clone()
                },
                3.0,
            )
            .unwrap();
        let ring = sets.ring_for(Some(bread.id));
        assert_eq!(ring.sound, chime());
        assert_eq!(ring.vibration, Vibration::Long);
    }

    #[test]
    fn changing_a_sets_sound_changes_what_its_timers_ring_with() {
        let (timers, sets) = open(Arc::new(MemoryStore::default()));
        let baking = sets
            .add_set("Baking".to_string(), chime(), Vibration::Long, 1.0)
            .unwrap();
        let bread = timers
            .add_timer("Bread".to_string(), 1800, None, 2.0)
            .unwrap();
        timers
            .edit_timer(
                Timer {
                    set_id: Some(baking.id.clone()),
                    ..bread.clone()
                },
                3.0,
            )
            .unwrap();
        sets.edit_set(
            Set {
                sound: Sound::PhoneAlarm,
                ..baking
            },
            4.0,
        )
        .unwrap();
        assert_eq!(sets.ring_for(Some(bread.id)).sound, Sound::PhoneAlarm);
    }

    #[test]
    fn a_deleted_set_disappears_and_its_timers_stay() {
        let (timers, sets) = open(Arc::new(MemoryStore::default()));
        let baking = sets
            .add_set("Baking".to_string(), chime(), Vibration::Long, 1.0)
            .unwrap();
        let bread = timers
            .add_timer("Bread".to_string(), 1800, None, 2.0)
            .unwrap();
        timers
            .edit_timer(
                Timer {
                    set_id: Some(baking.id.clone()),
                    ..bread
                },
                3.0,
            )
            .unwrap();
        sets.delete_set(baking.id, 4.0).unwrap();
        assert!(sets.sets().is_empty());
        assert_eq!(timers.timers().len(), 1);
    }

    #[test]
    fn a_set_without_a_name_is_refused() {
        let (_, sets) = open(Arc::new(MemoryStore::default()));
        let error = sets
            .add_set(" ".to_string(), chime(), Vibration::Long, 1.0)
            .unwrap_err();
        assert_eq!(error.to_string(), "Give the set a name.");
    }
}
