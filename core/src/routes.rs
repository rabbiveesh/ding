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
use crate::runs::{RunDraft, RunEdit};
use crate::sets::SetEdit;
use crate::sharing::set_places;
use crate::store::ChangeStore;
use crate::stored::{decode, ALARMS, RUNS, SETS, TIMERS};
use crate::timers::{TimerDraft, TimerEdit};

/// Where shared things are, by record id.
#[derive(Default, Debug)]
pub struct Routes {
    /// The household each set, timer, alarm and run is in now.
    now: BTreeMap<String, String>,
    /// Every household each set, timer and alarm has been in.
    ever: BTreeMap<String, BTreeSet<String>>,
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
        let timers: Vec<Change<TimerEdit>> = read(store, TIMERS)?;
        routes.place(&timers, |e| match e {
            TimerEdit::SetId(set) => Some(set.as_ref()),
            _ => None,
        });
        let now: Vec<(String, Option<String>)> = merge::<TimerDraft>(&timers)
            .into_iter()
            .map(|m| (m.id, m.record.set_id().cloned()))
            .collect();
        routes.follow(now);
        let alarms: Vec<Change<AlarmEdit>> = read(store, ALARMS)?;
        routes.place(&alarms, |e| match e {
            AlarmEdit::SetId(set) => Some(set.as_ref()),
            _ => None,
        });
        let now: Vec<(String, Option<String>)> = merge::<AlarmDraft>(&alarms)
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
        } else {
            BTreeSet::new()
        }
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
