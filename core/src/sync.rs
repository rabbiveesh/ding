//! Sync: this phone's saves meet the cloud. A pull takes in what each space holds that
//! this phone hasn't seen; a push sends each space the saves it should hold and doesn't
//! yet. Saves are immutable and their keys unique, so both are plain copies: nothing is
//! overwritten on either side, and the change logs merge the result.
//!
//! What each space is known to hold (sent there or taken from there) and where the last
//! pull got to are kept on this phone as sync's own entries (`SYNCED`), append-only like
//! everything else, so a save is sent to a space once.

use std::collections::{BTreeMap, BTreeSet};
use std::sync::{Arc, Mutex};

use serde::{Deserialize, Serialize};

use crate::bundle::{decode_bundle, encode_bundle, into_bundles, sendable, BundleError, Entry};
use crate::cloud::{Cloud, Space};
use crate::error::DingError;
use crate::store::ChangeStore;
use crate::stored::{syncs, SYNCED, SYNCED_KINDS};

/// What one sync did.
#[derive(uniffi::Record, Clone, Debug, PartialEq, Default)]
pub struct SyncReport {
    /// Saves taken in from the cloud that this phone didn't have.
    pub pulled: u32,
    /// Saves sent to the cloud.
    pub pushed: u32,
    /// The cloud holds saves from a newer version of the app: pulling stopped before them,
    /// and goes on once this app is updated.
    pub needs_update: bool,
}

/// Syncs this phone's saves with the cloud. One sync at a time.
#[derive(uniffi::Object)]
pub struct Syncer {
    store: Arc<dyn ChangeStore>,
    running: Mutex<()>,
}

/// When sync runs: configuration, not code.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct SyncRules {
    /// Edits are sent once nothing has changed for this long (or when the app is put away).
    pub quiet_secs: u32,
}

impl Default for SyncRules {
    fn default() -> Self {
        SyncRules { quiet_secs: 30 }
    }
}

/// The rules sync runs by.
#[uniffi::export]
pub fn sync_rules() -> SyncRules {
    SyncRules::default()
}

/// Whether the entry stored under `key` syncs, so a change to it calls for a push.
#[uniffi::export]
pub fn syncs_to_cloud(key: String) -> bool {
    syncs(&key)
}

#[uniffi::export]
impl Syncer {
    #[uniffi::constructor]
    pub fn new(store: Arc<dyn ChangeStore>) -> Arc<Self> {
        Arc::new(Syncer {
            store,
            running: Mutex::new(()),
        })
    }

    /// Pulls what's new in each of `spaces` into this phone's storage, then pushes to each
    /// the saves it should hold and doesn't yet. Pulled saves are in storage when this
    /// returns; the books take them in on `reload`.
    pub fn sync(&self, cloud: Arc<dyn Cloud>, spaces: Vec<Space>) -> Result<SyncReport, DingError> {
        let _one_at_a_time = self.running.lock().expect("sync lock");
        let mut state = State::read(self.store.as_ref())?;
        let mut report = SyncReport::default();
        for space in &spaces {
            self.pull(cloud.as_ref(), space, &mut state, &mut report)?;
        }
        for space in &spaces {
            report.pushed += self.push(cloud.as_ref(), space, &mut state)?;
        }
        Ok(report)
    }
}

impl Syncer {
    fn pull(
        &self,
        cloud: &dyn Cloud,
        space: &Space,
        state: &mut State,
        report: &mut SyncReport,
    ) -> Result<(), DingError> {
        loop {
            let page = cloud.bundles_after(space.clone(), state.cursor(space))?;
            let mut seen = Vec::new();
            let mut cursor = state.cursor(space);
            let mut stopped = false;
            for bundle in page.bundles {
                let entries = match decode_bundle(&bundle.bytes) {
                    Ok(entries) => entries,
                    // From a newer app: stop before it, so it is read once this app is
                    // updated rather than skipped for good.
                    Err(BundleError::TooNew(_)) => {
                        report.needs_update = true;
                        stopped = true;
                        break;
                    }
                    // Damaged: it will never read, so it is passed over.
                    Err(BundleError::Unreadable(_)) => Vec::new(),
                };
                for entry in entries {
                    // The cloud only ever holds synced kinds; anything else is refused,
                    // so the cloud can't write this phone's own state.
                    if !syncs(&entry.key) {
                        continue;
                    }
                    if self.store.get(entry.key.clone())?.is_none() {
                        self.store.put(entry.key.clone(), entry.value)?;
                        report.pulled += 1;
                    }
                    seen.push(entry.key);
                }
                cursor = Some(bundle.cursor);
            }
            if cursor != state.cursor(space) {
                state.record(self.store.as_ref(), space, seen, cursor)?;
            }
            if stopped || !page.more {
                return Ok(());
            }
        }
    }

    fn push(&self, cloud: &dyn Cloud, space: &Space, state: &mut State) -> Result<u32, DingError> {
        let mut missing = Vec::new();
        for prefix in SYNCED_KINDS {
            for key in self.store.keys_under(prefix.to_string())? {
                if belongs_in(space, &key) && !state.holds(space, &key) {
                    if let Some(value) = self.store.get(key.clone())? {
                        let entry = Entry { key, value };
                        if sendable(&entry) {
                            missing.push(entry);
                        }
                    }
                }
            }
        }
        let mut pushed = 0;
        for bundle in into_bundles(missing) {
            cloud.add_bundle(
                space.clone(),
                uuid::Uuid::new_v4().to_string(),
                encode_bundle(&bundle),
            )?;
            pushed += bundle.len() as u32;
            let keys = bundle.into_iter().map(|entry| entry.key).collect();
            let cursor = state.cursor(space);
            state.record(self.store.as_ref(), space, keys, cursor)?;
        }
        Ok(pushed)
    }
}

/// Whether the save stored under `key` belongs in `space`. Everything that syncs goes to
/// the user's own space.
fn belongs_in(space: &Space, key: &str) -> bool {
    match space {
        Space::User { .. } => syncs(key),
        Space::Household { .. } => false,
    }
}

/// What each space is known to hold, and where pulling from it got to.
#[derive(Default)]
struct State {
    spaces: BTreeMap<String, SpaceState>,
}

#[derive(Default)]
struct SpaceState {
    holds: BTreeSet<String>,
    cursor: Option<String>,
    seq: u64,
}

/// One entry of sync's bookkeeping. Format 1.
#[derive(Serialize, Deserialize)]
struct Note {
    format: u32,
    space: String,
    /// Orders a space's notes: the latest cursor wins.
    seq: u64,
    /// Keys the space now holds.
    keys: Vec<String>,
    cursor: Option<String>,
}

impl State {
    fn read(store: &dyn ChangeStore) -> Result<Self, DingError> {
        let mut state = State::default();
        for bytes in store.values_under(SYNCED.to_string())? {
            // A damaged note only means some saves are sent again: harmless.
            let Ok(note) = serde_json::from_slice::<Note>(&bytes) else {
                continue;
            };
            if note.format != 1 {
                continue;
            }
            let space = state.spaces.entry(note.space).or_default();
            space.holds.extend(note.keys);
            if note.seq >= space.seq {
                space.seq = note.seq;
                space.cursor = note.cursor;
            }
        }
        Ok(state)
    }

    fn holds(&self, space: &Space, key: &str) -> bool {
        self.spaces
            .get(&space.name())
            .is_some_and(|s| s.holds.contains(key))
    }

    fn cursor(&self, space: &Space) -> Option<String> {
        self.spaces
            .get(&space.name())
            .and_then(|s| s.cursor.clone())
    }

    /// Notes that `space` holds `keys` and pulling from it got to `cursor`.
    fn record(
        &mut self,
        store: &dyn ChangeStore,
        space: &Space,
        keys: Vec<String>,
        cursor: Option<String>,
    ) -> Result<(), DingError> {
        let name = space.name();
        let known = self.spaces.entry(name.clone()).or_default();
        let note = Note {
            format: 1,
            space: name,
            seq: known.seq + 1,
            keys,
            cursor,
        };
        store.put(
            format!("{SYNCED}{}", uuid::Uuid::new_v4()),
            serde_json::to_vec(&note).expect("notes always serialize"),
        )?;
        known.seq = note.seq;
        known.cursor = note.cursor;
        known.holds.extend(note.keys);
        Ok(())
    }
}

#[cfg(test)]
pub mod fake {
    use super::*;
    use crate::cloud::{BundlePage, CloudBundle, CloudError};

    /// A cloud kept in memory: each space's bundles in the order they were added.
    #[derive(Default)]
    pub struct FakeCloud {
        pub spaces: Mutex<BTreeMap<Space, Vec<Vec<u8>>>>,
        pub page_size: usize,
    }

    impl FakeCloud {
        pub fn new() -> Arc<Self> {
            Arc::new(FakeCloud {
                spaces: Mutex::default(),
                page_size: 2,
            })
        }

        /// Every key the space holds, in the order sent.
        pub fn keys(&self, space: &Space) -> Vec<String> {
            self.spaces
                .lock()
                .unwrap()
                .get(space)
                .into_iter()
                .flatten()
                .flat_map(|bundle| decode_bundle(bundle).unwrap())
                .map(|entry| entry.key)
                .collect()
        }
    }

    impl Cloud for FakeCloud {
        fn add_bundle(&self, space: Space, _: String, bundle: Vec<u8>) -> Result<(), CloudError> {
            self.spaces
                .lock()
                .unwrap()
                .entry(space)
                .or_default()
                .push(bundle);
            Ok(())
        }

        fn bundles_after(
            &self,
            space: Space,
            cursor: Option<String>,
        ) -> Result<BundlePage, CloudError> {
            let spaces = self.spaces.lock().unwrap();
            let all = spaces.get(&space).cloned().unwrap_or_default();
            let from: usize = cursor.map_or(0, |c| c.parse().unwrap());
            let to = (from + self.page_size).min(all.len());
            Ok(BundlePage {
                bundles: (from..to)
                    .map(|n| CloudBundle {
                        bytes: all[n].clone(),
                        cursor: (n + 1).to_string(),
                    })
                    .collect(),
                more: to < all.len(),
            })
        }
    }

    /// A cloud that can't be reached.
    pub struct OfflineCloud;

    impl Cloud for OfflineCloud {
        fn add_bundle(&self, _: Space, _: String, _: Vec<u8>) -> Result<(), CloudError> {
            Err(CloudError::Offline {
                reason: "no network".to_string(),
            })
        }
        fn bundles_after(&self, _: Space, _: Option<String>) -> Result<BundlePage, CloudError> {
            Err(CloudError::Offline {
                reason: "no network".to_string(),
            })
        }
    }
}

#[cfg(test)]
mod tests {
    use super::fake::{FakeCloud, OfflineCloud};
    use super::*;
    use crate::alarm_book::AlarmBook;
    use crate::set_book::SetBook;
    use crate::store::memory::MemoryStore;
    use crate::timer_book::TimerBook;
    use crate::timers::Timer;

    fn me() -> Vec<Space> {
        vec![Space::User {
            uid: "u1".to_string(),
        }]
    }

    struct Phone {
        store: Arc<MemoryStore>,
        timers: Arc<TimerBook>,
        syncer: Arc<Syncer>,
    }

    fn phone(name: &str) -> Phone {
        let store = Arc::new(MemoryStore::default());
        Phone {
            timers: TimerBook::open(store.clone(), name.to_string()).unwrap(),
            syncer: Syncer::new(store.clone()),
            store,
        }
    }

    #[test]
    fn a_timer_saved_on_one_phone_shows_on_the_other_after_both_sync() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        let eggs = a.timers.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        a.syncer.sync(cloud.clone(), me()).unwrap();
        let report = b.syncer.sync(cloud.clone(), me()).unwrap();
        b.timers.reload().unwrap();
        assert_eq!(report.pulled, 1);
        assert_eq!(b.timers.timers(), vec![eggs]);
    }

    #[test]
    fn a_save_is_sent_to_the_cloud_once() {
        let cloud = FakeCloud::new();
        let a = phone("a");
        a.timers.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        assert_eq!(a.syncer.sync(cloud.clone(), me()).unwrap().pushed, 1);
        assert_eq!(a.syncer.sync(cloud.clone(), me()).unwrap().pushed, 0);
        // Also after the app restarts: what was sent is remembered on the phone.
        let again = Syncer::new(a.store.clone());
        assert_eq!(again.sync(cloud.clone(), me()).unwrap().pushed, 0);
        assert_eq!(cloud.keys(&me()[0]).len(), 1);
    }

    #[test]
    fn saves_taken_from_the_cloud_are_not_sent_back() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        a.timers.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        a.syncer.sync(cloud.clone(), me()).unwrap();
        assert_eq!(b.syncer.sync(cloud.clone(), me()).unwrap().pushed, 0);
    }

    #[test]
    fn edits_made_offline_on_two_phones_both_arrive_everywhere() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        a.timers.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        b.timers.add_timer("Tea".to_string(), 180, 2.0).unwrap();
        for _ in 0..2 {
            a.syncer.sync(cloud.clone(), me()).unwrap();
            b.syncer.sync(cloud.clone(), me()).unwrap();
        }
        a.timers.reload().unwrap();
        b.timers.reload().unwrap();
        assert_eq!(a.timers.timers().len(), 2);
        assert_eq!(a.timers.timers(), b.timers.timers());
    }

    #[test]
    fn whether_an_alarm_rings_on_this_phone_never_leaves_the_phone() {
        let cloud = FakeCloud::new();
        let a = phone("a");
        let sets = SetBook::open(a.store.clone(), "a".to_string(), a.timers.clone()).unwrap();
        let alarms = AlarmBook::open(a.store.clone(), "a".to_string(), sets).unwrap();
        alarms
            .add_alarm(Some("Up".to_string()), 7 * 60, vec![], None, None, 1.0)
            .unwrap();
        a.syncer.sync(cloud.clone(), me()).unwrap();
        let keys = cloud.keys(&me()[0]);
        assert!(keys.iter().any(|k| k.starts_with("alarms:")));
        assert!(!keys.iter().any(|k| k.starts_with("alarms-here:")));
    }

    #[test]
    fn the_cloud_cant_write_this_phones_own_state() {
        let cloud = FakeCloud::new();
        let sneaky = Entry {
            key: "alarms-here:x".to_string(),
            value: b"{}".to_vec(),
        };
        cloud
            .add_bundle(me()[0].clone(), "b".to_string(), encode_bundle(&[sneaky]))
            .unwrap();
        let a = phone("a");
        assert_eq!(a.syncer.sync(cloud, me()).unwrap().pulled, 0);
        assert!(a.store.0.lock().unwrap().get("alarms-here:x").is_none());
    }

    #[test]
    fn pulling_reads_on_from_where_it_got_to() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        for n in 0..5 {
            a.timers
                .add_timer(format!("T{n}"), 60, f64::from(n))
                .unwrap();
            a.syncer.sync(cloud.clone(), me()).unwrap();
        }
        assert_eq!(b.syncer.sync(cloud.clone(), me()).unwrap().pulled, 5);
        a.timers.add_timer("Last".to_string(), 60, 9.0).unwrap();
        a.syncer.sync(cloud.clone(), me()).unwrap();
        let state = State::read(b.store.as_ref()).unwrap();
        assert_eq!(state.cursor(&me()[0]), Some("5".to_string()));
        assert_eq!(b.syncer.sync(cloud.clone(), me()).unwrap().pulled, 1);
    }

    #[test]
    fn being_offline_loses_nothing_and_the_next_sync_sends_it() {
        let cloud = FakeCloud::new();
        let a = phone("a");
        a.timers.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        let error = a.syncer.sync(Arc::new(OfflineCloud), me()).unwrap_err();
        assert!(error.to_string().contains("safe on this phone"));
        assert_eq!(a.syncer.sync(cloud, me()).unwrap().pushed, 1);
    }

    fn both_sync(cloud: &Arc<FakeCloud>, phones: &[&Phone]) {
        for _ in 0..2 {
            for phone in phones {
                phone.syncer.sync(cloud.clone(), me()).unwrap();
                phone.timers.reload().unwrap();
            }
        }
    }

    #[test]
    fn renaming_a_timer_on_two_phones_at_once_shows_two_versions_until_one_is_picked() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        let eggs = a.timers.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        both_sync(&cloud, &[&a, &b]);
        a.timers
            .edit_timer(
                Timer {
                    name: "Soft eggs".to_string(),
                    ..eggs.clone()
                },
                2.0,
            )
            .unwrap();
        b.timers
            .edit_timer(
                Timer {
                    name: "Hard eggs".to_string(),
                    ..eggs.clone()
                },
                3.0,
            )
            .unwrap();
        both_sync(&cloud, &[&a, &b]);

        // The newest shows straight away, on both phones.
        assert_eq!(a.timers.timers()[0].name, "Hard eggs");
        let [clash] = a.timers.clashes().try_into().unwrap();
        let names: Vec<_> = clash
            .versions
            .iter()
            .map(|v| v.timer.as_ref().unwrap().name.clone())
            .collect();
        assert_eq!(names, ["Hard eggs", "Soft eggs"]);

        a.timers
            .settle(clash.versions[1].change_id.clone(), 4.0)
            .unwrap();
        both_sync(&cloud, &[&a, &b]);
        assert!(b.timers.clashes().is_empty());
        assert_eq!(b.timers.timers()[0].name, "Soft eggs");
    }

    #[test]
    fn changing_different_fields_on_two_phones_combines_without_a_clash() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        let eggs = a.timers.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        both_sync(&cloud, &[&a, &b]);
        a.timers
            .edit_timer(
                Timer {
                    name: "Soft eggs".to_string(),
                    ..eggs.clone()
                },
                2.0,
            )
            .unwrap();
        b.timers
            .edit_timer(
                Timer {
                    duration_secs: 360,
                    ..eggs.clone()
                },
                3.0,
            )
            .unwrap();
        both_sync(&cloud, &[&a, &b]);
        assert!(a.timers.clashes().is_empty());
        let timer = &b.timers.timers()[0];
        assert_eq!(
            (timer.name.as_str(), timer.duration_secs),
            ("Soft eggs", 360)
        );
    }

    #[test]
    fn a_timer_deleted_while_the_other_phone_changed_it_can_be_brought_back() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        let eggs = a.timers.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        both_sync(&cloud, &[&a, &b]);
        a.timers.delete_timer(eggs.id.clone(), 2.0).unwrap();
        b.timers
            .edit_timer(
                Timer {
                    duration_secs: 360,
                    ..eggs.clone()
                },
                3.0,
            )
            .unwrap();
        both_sync(&cloud, &[&a, &b]);

        assert!(b.timers.timers().is_empty());
        let [deleted] = b.timers.deleted_while_edited().try_into().unwrap();
        assert_eq!(deleted.duration_secs, 360);
        b.timers.restore(eggs.id, 4.0).unwrap();
        both_sync(&cloud, &[&a, &b]);
        assert_eq!(a.timers.timers().len(), 1);
        assert!(a.timers.deleted_while_edited().is_empty());
    }

    #[test]
    fn saves_from_a_newer_app_wait_until_this_app_is_updated() {
        use flate2::{write::DeflateEncoder, Compression};
        use std::io::Write;
        let cloud = FakeCloud::new();
        let a = phone("a");
        a.timers.add_timer("Eggs".to_string(), 420, 1.0).unwrap();
        a.syncer.sync(cloud.clone(), me()).unwrap();
        let mut newer = DeflateEncoder::new(Vec::new(), Compression::default());
        newer.write_all(br#"{"format":9}"#).unwrap();
        cloud
            .add_bundle(me()[0].clone(), "n".to_string(), newer.finish().unwrap())
            .unwrap();

        let b = phone("b");
        let report = b.syncer.sync(cloud.clone(), me()).unwrap();
        assert!(report.needs_update);
        assert_eq!(report.pulled, 1);
        // Still waiting the next time: it is never skipped.
        assert!(b.syncer.sync(cloud, me()).unwrap().needs_update);
    }
}
