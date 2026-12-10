//! Where each save goes in the cloud. Everything that syncs goes to the user's own space.
//! A household's space gets the whole history of what is in a set shared with it (the set,
//! its timers and alarms, and their runs), so sharing a set shares its past too, and the
//! change that takes something out of a household goes there as well, so the other person
//! sees it leave. After that, its changes stay private.

use std::collections::{BTreeMap, BTreeSet};

use change_graph::{merge, Change, Edit};
use serde::de::DeserializeOwned;

use crate::alarms::{AlarmDraft, AlarmEdit};
use crate::error::DingError;
use crate::ring::Sound;
use crate::runs::{RunDraft, RunEdit};
use crate::sets::{SetDraft, SetEdit};
use crate::sharing::set_places;
use crate::sounds::{sounds, SoundEdit};
use crate::store::ChangeStore;
use crate::stored::{decode, ALARMS, RUNS, SETS, SOUNDS, TIMERS};
use crate::timers::{TimerDraft, TimerEdit};

/// Where shared things are, by record id.
#[derive(Default, Debug)]
pub struct Routes {
    /// The household each set, timer, alarm and run is in now.
    now: BTreeMap<String, String>,
    /// Every household each set, timer and alarm has been in.
    ever: BTreeMap<String, BTreeSet<String>>,
    /// The imported sounds (by hash) in use or in the user's sounds, and the households
    /// where something now rings with each.
    sounds: BTreeMap<String, BTreeSet<String>>,
}

/// The imported sound `sound` is a clip of, if it is one.
fn imported(sound: Option<&Sound>) -> Option<&String> {
    match sound {
        Some(Sound::Imported { hash, .. }) => Some(hash),
        _ => None,
    }
}

fn read<E: DeserializeOwned>(
    store: &dyn ChangeStore,
    prefix: &str,
) -> Result<Vec<Change<E>>, DingError> {
    Ok(store
        .values_under(prefix.to_string())?
        .iter()
        .filter_map(|bytes| decode::<E>(bytes).ok())
        .flatten()
        .collect())
}

impl Routes {
    /// Works out where everything on the phone is.
    pub fn read(store: &dyn ChangeStore) -> Result<Self, DingError> {
        let mut routes = Routes::default();
        let sets: Vec<Change<SetEdit>> = read(store, SETS)?;
        for (id, household) in set_places(&sets) {
            if let Some(h) = household {
                routes.now.insert(id, h);
            }
        }
        for change in &sets {
            if let Edit::Set(SetEdit::Household(Some(h))) = &change.edit {
                routes.ever_in(&change.record_id, h.clone());
            }
        }
        let set_sounds: Vec<(String, Option<String>)> = merge::<SetDraft>(&sets)
            .into_iter()
            .map(|m| (m.id, imported(m.record.sound()).cloned()))
            .collect();
        let timers: Vec<Change<TimerEdit>> = read(store, TIMERS)?;
        routes.place(&timers, |e| match e {
            TimerEdit::SetId(set) => Some(set.as_ref()),
            _ => None,
        });
        let merged = merge::<TimerDraft>(&timers);
        let timer_sounds: Vec<(String, Option<String>)> = merged
            .iter()
            .map(|m| (m.id.clone(), imported(m.record.sound()).cloned()))
            .collect();
        let now: Vec<(String, Option<String>)> = merged
            .into_iter()
            .map(|m| (m.id, m.record.set_id().cloned()))
            .collect();
        routes.follow(now);
        let alarms: Vec<Change<AlarmEdit>> = read(store, ALARMS)?;
        routes.place(&alarms, |e| match e {
            AlarmEdit::SetId(set) => Some(set.as_ref()),
            _ => None,
        });
        let merged = merge::<AlarmDraft>(&alarms);
        let alarm_sounds: Vec<(String, Option<String>)> = merged
            .iter()
            .map(|m| (m.id.clone(), imported(m.record.sound()).cloned()))
            .collect();
        let now: Vec<(String, Option<String>)> = merged
            .into_iter()
            .map(|m| (m.id, m.record.set_id().cloned()))
            .collect();
        routes.follow(now);
        let runs: Vec<Change<RunEdit>> = read(store, RUNS)?;
        let now: Vec<(String, Option<String>)> = merge::<RunDraft>(&runs)
            .into_iter()
            .map(|m| (m.id, m.record.timer_id().cloned()))
            .collect();
        routes.follow(now);
        for (record, hash) in set_sounds
            .into_iter()
            .chain(timer_sounds)
            .chain(alarm_sounds)
        {
            if let Some(hash) = hash {
                let households = routes.sounds.entry(hash).or_default();
                households.extend(routes.now.get(&record).cloned());
            }
        }
        let library: Vec<Change<SoundEdit>> = read(store, SOUNDS)?;
        for hash in sounds(&library).into_keys() {
            routes.sounds.entry(hash).or_default();
        }
        Ok(routes)
    }

    fn ever_in(&mut self, record: &str, household: String) {
        self.ever
            .entry(record.to_string())
            .or_default()
            .insert(household);
    }

    /// Notes every household the records have been in, through every set they were put in.
    fn place<E>(&mut self, changes: &[Change<E>], set_of: impl Fn(&E) -> Option<Option<&String>>) {
        for change in changes {
            if let Edit::Set(edit) = &change.edit {
                if let Some(Some(set)) = set_of(edit) {
                    let households: Vec<String> = self
                        .ever
                        .get(set)
                        .into_iter()
                        .flatten()
                        .cloned()
                        .chain(self.now.get(set).cloned())
                        .collect();
                    for h in households {
                        self.ever_in(&change.record_id, h);
                    }
                }
            }
        }
    }

    /// Puts each record where the thing it belongs to (its set, or its timer) is now.
    fn follow(&mut self, records: Vec<(String, Option<String>)>) {
        for (id, owner) in records {
            if let Some(h) = owner.and_then(|o| self.now.get(&o).cloned()) {
                self.now.insert(id, h);
            }
        }
    }

    /// The households the save stored under `key` (its bytes `value`) goes to.
    pub fn households_for(&self, key: &str, value: &[u8]) -> BTreeSet<String> {
        if key.starts_with(SETS) {
            self.of::<SetEdit>(value, |e| matches!(e, SetEdit::Household(_)))
        } else if key.starts_with(TIMERS) {
            self.of::<TimerEdit>(value, |e| matches!(e, TimerEdit::SetId(_)))
        } else if key.starts_with(ALARMS) {
            self.of::<AlarmEdit>(value, |e| matches!(e, AlarmEdit::SetId(_)))
        } else if key.starts_with(RUNS) {
            self.of::<RunEdit>(value, |_| false)
        } else if key.starts_with(SOUNDS) {
            // A sound's name and length go wherever something rings with it.
            decode::<SoundEdit>(value)
                .into_iter()
                .flatten()
                .flat_map(|c| self.sounds.get(&c.record_id).cloned().unwrap_or_default())
                .collect()
        } else {
            BTreeSet::new()
        }
    }

    /// Every imported sound (by hash) in use or in the user's sounds.
    pub fn sounds(&self) -> impl Iterator<Item = &String> {
        self.sounds.keys()
    }

    /// The imported sounds whose audio belongs in the user's own space: those nothing
    /// shared rings with (those go to their household, and are stored once, there).
    pub fn private_sounds(&self) -> impl Iterator<Item = &String> {
        self.sounds
            .iter()
            .filter(|(_, households)| households.is_empty())
            .map(|(hash, _)| hash)
    }

    /// The imported sounds whose audio belongs in `household`'s space: those something
    /// shared there rings with.
    pub fn sounds_in<'a>(&'a self, household: &'a str) -> impl Iterator<Item = &'a String> {
        self.sounds
            .iter()
            .filter(move |(_, households)| households.contains(household))
            .map(|(hash, _)| hash)
    }

    fn of<E: DeserializeOwned>(
        &self,
        value: &[u8],
        moves: impl Fn(&E) -> bool,
    ) -> BTreeSet<String> {
        let Ok(changes) = decode::<E>(value) else {
            return BTreeSet::new();
        };
        let mut households = BTreeSet::new();
        for change in &changes {
            households.extend(self.now.get(&change.record_id).cloned());
            if matches!(&change.edit, Edit::Set(e) if moves(e)) {
                households.extend(
                    self.ever
                        .get(&change.record_id)
                        .into_iter()
                        .flatten()
                        .cloned(),
                );
            }
        }
        households
    }
}
