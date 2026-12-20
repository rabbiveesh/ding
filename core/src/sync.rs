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
use crate::routes::Routes;
use crate::sounds::{audio_key, joined, pieces};
use crate::store::ChangeStore;
use crate::stored::{save_parts, syncs, DEVICES, SYNCED, SYNCED_KINDS};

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
    /// Imported sounds whose audio arrived on this phone.
    pub sounds_pulled: u32,
    /// Imported sounds whose audio was sent to the cloud.
    pub sounds_pushed: u32,
}

/// Syncs this phone's saves with the cloud. One sync at a time.
#[derive(uniffi::Object)]
pub struct Syncer {
    store: Arc<dyn ChangeStore>,
    device: String,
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
    /// Syncs `store`, the phone whose saves are made by `device`.
    #[uniffi::constructor]
    pub fn new(store: Arc<dyn ChangeStore>, device: String) -> Arc<Self> {
        Arc::new(Syncer {
            store,
            device,
            running: Mutex::new(()),
        })
    }

    /// Pulls what's new in each of `spaces` into this phone's storage, then pushes to each
    /// the saves it should hold and doesn't yet. Pulled saves are in storage when this
    /// returns; the books take them in on `reload`.
    /// `now_ms` is the phone's clock, which paces looking again for audio not found yet.
    pub fn sync(
        &self,
        cloud: Arc<dyn Cloud>,
        spaces: Vec<Space>,
        now_ms: f64,
    ) -> Result<SyncReport, DingError> {
        let _one_at_a_time = self.running.lock().expect("sync lock");
        let mut state = State::read(self.store.as_ref(), &self.device)?;
        let mut report = SyncReport::default();
        for space in &spaces {
            self.pull(cloud.as_ref(), space, &mut state, &mut report)?;
        }
        // Where things go follows from everything on the phone, pulled saves included.
        let routes = Routes::read(self.store.as_ref())?;
        report.sounds_pulled =
            self.pull_audio(cloud.as_ref(), &spaces, &routes, &mut state, now_ms)?;
        for space in &spaces {
            report.pushed += self.push(cloud.as_ref(), space, &routes, &mut state)?;
            report.sounds_pushed += self.push_audio(cloud.as_ref(), space, &routes, &mut state)?;
        }
        state.save(self.store.as_ref())?;
        Ok(report)
    }
}

impl Syncer {
    /// Fetches the audio of the imported sounds this phone knows of but doesn't have, from
    /// whichever space has it. Until it arrives, what rings with it rings with the default.
    fn pull_audio(
        &self,
        cloud: &dyn Cloud,
        spaces: &[Space],
        routes: &Routes,
        state: &mut State,
        now_ms: f64,
    ) -> Result<u32, DingError> {
        let mut pulled = 0;
        for hash in routes.sounds() {
            let key = audio_key(hash.clone());
            if self.store.get(key.clone())?.is_some() {
                continue;
            }
            // Not found last time: look again only after a while, longer each time.
            if state
                .looked_for
                .get(hash)
                .is_some_and(|look| now_ms < look.next_ms())
            {
                continue;
            }
            let found_before = pulled;
            for space in spaces {
                let Some(pieces) = cloud.pieces(space.clone(), hash.clone())? else {
                    continue;
                };
                // Pieces that don't add up to the sound its hash names are never kept.
                if let Some(audio) = joined(hash, &pieces) {
                    self.store.put(key.clone(), audio)?;
                    let cursor = state.cursor(space);
                    state.record(self.store.as_ref(), space, vec![key], cursor)?;
                    pulled += 1;
                    break;
                }
            }
            if pulled == found_before {
                let tries = state.looked_for.get(hash).map_or(0, |look| look.tries) + 1;
                state.looked_for.insert(
                    hash.clone(),
                    Look {
                        at_ms: now_ms,
                        tries,
                    },
                );
            } else {
                state.looked_for.remove(hash);
            }
        }
        Ok(pulled)
    }

    /// Sends `space` the audio of the imported sounds it should hold and doesn't, once each.
    fn push_audio(
        &self,
        cloud: &dyn Cloud,
        space: &Space,
        routes: &Routes,
        state: &mut State,
    ) -> Result<u32, DingError> {
        let hashes: Vec<String> = match space {
            Space::User { .. } => routes.private_sounds().cloned().collect(),
            Space::Household { id } => routes.sounds_in(id).cloned().collect(),
        };
        let mut pushed = 0;
        for hash in hashes {
            let key = audio_key(hash.clone());
            if state.holds(space, &key) {
                continue;
            }
            let Some(audio) = self.store.get(key.clone())? else {
                continue;
            };
            let pieces = pieces(&audio);
            for (index, piece) in pieces.iter().enumerate() {
                cloud.add_piece(
                    space.clone(),
                    hash.clone(),
                    index as u32,
                    pieces.len() as u32,
                    piece.to_vec(),
                )?;
            }
            let cursor = state.cursor(space);
            state.record(self.store.as_ref(), space, vec![key], cursor)?;
            pushed += 1;
        }
        Ok(pushed)
    }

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

    fn push(
        &self,
        cloud: &dyn Cloud,
        space: &Space,
        routes: &Routes,
        state: &mut State,
    ) -> Result<u32, DingError> {
        let mut missing = Vec::new();
        for prefix in SYNCED_KINDS {
            for key in self.store.keys_under(prefix.to_string())? {
                if state.holds(space, &key) {
                    continue;
                }
                let Some(value) = self.store.get(key.clone())? else {
                    continue;
                };
                let belongs = match space {
                    Space::User { .. } => true,
                    // Whose each device is goes to every household, so the other person can
                    // tell the user's changes from their own.
                    Space::Household { id } => {
                        key.starts_with(DEVICES) || routes.households_for(&key, &value).contains(id)
                    }
                };
                let entry = Entry { key, value };
                if belongs && sendable(&entry) {
                    missing.push(entry);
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

/// The keys a household's space is known to hold (sent there, or taken from there).
pub(crate) fn held_in_household(
    store: &dyn ChangeStore,
    household: &str,
) -> Result<BTreeSet<String>, DingError> {
    let space = Space::Household {
        id: household.to_string(),
    };
    // Households are kept key by key (no high-water mark), so no device is needed.
    Ok(State::read(store, "")?
        .spaces
        .remove(&space.name())
        .map(|s| s.keys)
        .unwrap_or_default())
}

/// The key of sync's bookkeeping: one entry, replaced whole each time it changes.
const STATE: &str = "synced:state";

/// What each space is known to hold, and where pulling from it got to.
///
/// Kept small: the saves this phone made go to the user's own space in the order they were
/// made, so for those it keeps only how far (by the save's time) the space holds them all.
/// Everything else (other devices' saves, and households, which get saves out of order as
/// sets are shared) is kept key by key.
#[derive(Default, Serialize, Deserialize)]
struct State {
    format: u32,
    spaces: BTreeMap<String, SpaceState>,
    /// Imported sounds whose audio was looked for in the cloud and not found (yet).
    #[serde(default, rename = "lookedFor")]
    looked_for: BTreeMap<String, Look>,
    /// This phone's id, whose saves are kept as a high-water mark.
    #[serde(skip)]
    device: String,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct SpaceState {
    cursor: Option<String>,
    /// The user's own space holds every save this phone made, of each kind, up to this time.
    own_up_to: BTreeMap<String, f64>,
    /// Other keys the space holds.
    keys: BTreeSet<String>,
}

/// When audio not found in the cloud was last looked for, and how many times.
#[derive(Clone, Copy, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Look {
    at_ms: f64,
    tries: u32,
}

impl Look {
    /// When to look again: a minute after the first try, doubling each time, at most a day.
    fn next_ms(&self) -> f64 {
        const MINUTE: f64 = 60_000.0;
        const DAY: f64 = 24.0 * 60.0 * MINUTE;
        self.at_ms + (MINUTE * 2f64.powi(self.tries.saturating_sub(1).min(16) as i32)).min(DAY)
    }
}

/// Sync's bookkeeping as the first version kept it: one note per change, never compacted.
#[derive(Deserialize)]
struct NoteV1 {
    format: u32,
    space: String,
    seq: u64,
    keys: Vec<String>,
    cursor: Option<String>,
}

impl State {
    fn read(store: &dyn ChangeStore, device: &str) -> Result<Self, DingError> {
        // A damaged state only means some saves are sent or read again: harmless.
        let mut state = store
            .get(STATE.to_string())?
            .and_then(|bytes| serde_json::from_slice::<State>(&bytes).ok())
            .filter(|state| state.format == 2)
            .unwrap_or_default();
        state.device = device.to_string();
        let mut seqs = BTreeMap::new();
        for key in store.keys_under(SYNCED.to_string())? {
            if key == STATE {
                continue;
            }
            let Some(note) = store
                .get(key)?
                .and_then(|bytes| serde_json::from_slice::<NoteV1>(&bytes).ok())
                .filter(|note| note.format == 1)
            else {
                continue;
            };
            let space = state.spaces.entry(note.space.clone()).or_default();
            space.keys.extend(note.keys);
            if note.seq >= *seqs.get(&note.space).unwrap_or(&0) {
                seqs.insert(note.space, note.seq);
                space.cursor = note.cursor;
            }
        }
        Ok(state)
    }

    fn holds(&self, space: &Space, key: &str) -> bool {
        let Some(known) = self.spaces.get(&space.name()) else {
            return false;
        };
        known.keys.contains(key) || self.own_up_to(space, known, key)
    }

    /// Whether `key` is a save of this phone's that the user's own space holds by its mark.
    fn own_up_to(&self, space: &Space, known: &SpaceState, key: &str) -> bool {
        let Space::User { .. } = space else {
            return false;
        };
        let Some((prefix, device, at)) = save_parts(key) else {
            return false;
        };
        device == self.device
            && known
                .own_up_to
                .get(prefix)
                .is_some_and(|&up_to| at <= up_to)
    }

    fn cursor(&self, space: &Space) -> Option<String> {
        self.spaces
            .get(&space.name())
            .and_then(|s| s.cursor.clone())
    }

    /// Notes that `space` holds `keys` and pulling from it got to `cursor`, then stores the
    /// bookkeeping, compacted, in place of what was there.
    fn record(
        &mut self,
        store: &dyn ChangeStore,
        space: &Space,
        keys: Vec<String>,
        cursor: Option<String>,
    ) -> Result<(), DingError> {
        let known = self.spaces.entry(space.name()).or_default();
        known.cursor = cursor;
        known.keys.extend(keys);
        if let Space::User { .. } = space {
            self.compact(store, space)?;
        }
        self.save(store)
    }

    /// Stores the bookkeeping in place of what was there.
    fn save(&mut self, store: &dyn ChangeStore) -> Result<(), DingError> {
        self.format = 2;
        store.put(
            STATE.to_string(),
            serde_json::to_vec(self).expect("sync state always serializes"),
        )?;
        // Notes the first version left behind are in the state now.
        for key in store.keys_under(SYNCED.to_string())? {
            if key != STATE {
                store.remove(key)?;
            }
        }
        Ok(())
    }

    /// Raises the user's space's marks over this phone's saves it holds without a gap, and
    /// forgets those saves' keys.
    fn compact(&mut self, store: &dyn ChangeStore, space: &Space) -> Result<(), DingError> {
        let name = space.name();
        for prefix in SYNCED_KINDS {
            let mut own: Vec<(f64, String)> = store
                .keys_under(prefix.to_string())?
                .into_iter()
                .filter_map(|key| {
                    let (_, device, at) = save_parts(&key)?;
                    (device == self.device).then_some((at, key))
                })
                .collect();
            own.sort_by(|a, b| a.0.total_cmp(&b.0));
            let mut up_to = None;
            for (at, key) in &own {
                if self.holds(space, key) {
                    up_to = Some(*at);
                } else {
                    break;
                }
            }
            let known = self.spaces.entry(name.clone()).or_default();
            if let Some(up_to) = up_to {
                known.own_up_to.insert(prefix.to_string(), up_to);
                for (at, key) in own {
                    if at <= up_to {
                        known.keys.remove(&key);
                    }
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
pub mod fake {
    use super::*;
    use crate::cloud::{BundlePage, CloudBundle, CloudError};

    /// One sound's pieces of audio in one space: by index, with how many there are.
    pub type Pieces = BTreeMap<u32, (u32, Vec<u8>)>;

    /// A cloud kept in memory: each space's bundles in the order they were added, and its
    /// pieces of audio by (hash, index).
    #[derive(Default)]
    pub struct FakeCloud {
        pub spaces: Mutex<BTreeMap<Space, Vec<Vec<u8>>>>,
        pub pieces: Mutex<BTreeMap<(Space, String), Pieces>>,
        /// How many times audio was asked for.
        pub piece_reads: std::sync::atomic::AtomicU32,
        pub page_size: usize,
    }

    impl FakeCloud {
        pub fn new() -> Arc<Self> {
            Arc::new(FakeCloud {
                page_size: 2,
                ..FakeCloud::default()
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
        fn add_piece(
            &self,
            space: Space,
            hash: String,
            index: u32,
            count: u32,
            piece: Vec<u8>,
        ) -> Result<(), CloudError> {
            self.pieces
                .lock()
                .unwrap()
                .entry((space, hash))
                .or_default()
                .insert(index, (count, piece));
            Ok(())
        }

        fn pieces(&self, space: Space, hash: String) -> Result<Option<Vec<Vec<u8>>>, CloudError> {
            self.piece_reads
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            let all = self.pieces.lock().unwrap();
            let Some(pieces) = all.get(&(space, hash)) else {
                return Ok(None);
            };
            let count = pieces.values().next().map_or(0, |(count, _)| *count);
            Ok((0..count)
                .map(|n| pieces.get(&n).map(|(_, p)| p.clone()))
                .collect())
        }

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
        fn add_piece(
            &self,
            _: Space,
            _: String,
            _: u32,
            _: u32,
            _: Vec<u8>,
        ) -> Result<(), CloudError> {
            Err(CloudError::Offline {
                reason: "no network".to_string(),
            })
        }
        fn pieces(&self, _: Space, _: String) -> Result<Option<Vec<Vec<u8>>>, CloudError> {
            Err(CloudError::Offline {
                reason: "no network".to_string(),
            })
        }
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
            timers: TimerBook::alone(store.clone(), name),
            syncer: Syncer::new(store.clone(), name.to_string()),
            store,
        }
    }

    #[test]
    fn a_timer_saved_on_one_phone_shows_on_the_other_after_both_sync() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        let eggs = a
            .timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
        a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        let report = b.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        b.timers.reload().unwrap();
        assert_eq!(report.pulled, 1);
        assert_eq!(b.timers.timers(), vec![eggs]);
    }

    #[test]
    fn a_save_is_sent_to_the_cloud_once() {
        let cloud = FakeCloud::new();
        let a = phone("a");
        a.timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
        assert_eq!(a.syncer.sync(cloud.clone(), me(), 0.0).unwrap().pushed, 1);
        assert_eq!(a.syncer.sync(cloud.clone(), me(), 0.0).unwrap().pushed, 0);
        // Also after the app restarts: what was sent is remembered on the phone.
        let again = Syncer::new(a.store.clone(), "a".to_string());
        assert_eq!(again.sync(cloud.clone(), me(), 0.0).unwrap().pushed, 0);
        assert_eq!(cloud.keys(&me()[0]).len(), 1);
    }

    #[test]
    fn saves_taken_from_the_cloud_are_not_sent_back() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        a.timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
        a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        assert_eq!(b.syncer.sync(cloud.clone(), me(), 0.0).unwrap().pushed, 0);
    }

    #[test]
    fn edits_made_offline_on_two_phones_both_arrive_everywhere() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        a.timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
        b.timers
            .add_timer("Tea".to_string(), 180, None, 2.0)
            .unwrap();
        for _ in 0..2 {
            a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
            b.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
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
        let sets = SetBook::open(a.timers.sharing(), a.timers.clone()).unwrap();
        let alarms = AlarmBook::open(a.store.clone(), "a".to_string(), sets).unwrap();
        alarms
            .add_alarm(
                Some("Up".to_string()),
                7 * 60,
                vec![],
                None,
                None,
                None,
                1.0,
            )
            .unwrap();
        a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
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
        assert_eq!(a.syncer.sync(cloud, me(), 0.0).unwrap().pulled, 0);
        assert!(a.store.0.lock().unwrap().get("alarms-here:x").is_none());
    }

    #[test]
    fn pulling_reads_on_from_where_it_got_to() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        for n in 0..5 {
            a.timers
                .add_timer(format!("T{n}"), 60, None, f64::from(n))
                .unwrap();
            a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        }
        assert_eq!(b.syncer.sync(cloud.clone(), me(), 0.0).unwrap().pulled, 5);
        a.timers
            .add_timer("Last".to_string(), 60, None, 9.0)
            .unwrap();
        a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        let state = State::read(b.store.as_ref(), "b").unwrap();
        assert_eq!(state.cursor(&me()[0]), Some("5".to_string()));
        assert_eq!(b.syncer.sync(cloud.clone(), me(), 0.0).unwrap().pulled, 1);
    }

    #[test]
    fn being_offline_loses_nothing_and_the_next_sync_sends_it() {
        let cloud = FakeCloud::new();
        let a = phone("a");
        a.timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
        let error = a
            .syncer
            .sync(Arc::new(OfflineCloud), me(), 0.0)
            .unwrap_err();
        assert!(error.to_string().contains("safe on this phone"));
        assert_eq!(a.syncer.sync(cloud, me(), 0.0).unwrap().pushed, 1);
    }

    fn both_sync(cloud: &Arc<FakeCloud>, phones: &[&Phone]) {
        for _ in 0..2 {
            for phone in phones {
                phone.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
                phone.timers.reload().unwrap();
            }
        }
    }

    #[test]
    fn renaming_a_timer_on_two_phones_at_once_shows_two_versions_until_one_is_picked() {
        let cloud = FakeCloud::new();
        let (a, b) = (phone("a"), phone("b"));
        let eggs = a
            .timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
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
        let eggs = a
            .timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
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
        let eggs = a
            .timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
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
        a.timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
        a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        let mut newer = DeflateEncoder::new(Vec::new(), Compression::default());
        newer.write_all(br#"{"format":9}"#).unwrap();
        cloud
            .add_bundle(me()[0].clone(), "n".to_string(), newer.finish().unwrap())
            .unwrap();

        let b = phone("b");
        let report = b.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        assert!(report.needs_update);
        assert_eq!(report.pulled, 1);
        // Still waiting the next time: it is never skipped.
        assert!(b.syncer.sync(cloud, me(), 0.0).unwrap().needs_update);
    }

    #[test]
    fn sync_keeps_one_small_entry_of_bookkeeping_however_much_it_sends() {
        let cloud = FakeCloud::new();
        let a = phone("a");
        for n in 0..30 {
            a.timers
                .add_timer(format!("T{n}"), 60, None, f64::from(n))
                .unwrap();
            a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        }
        let synced = a.store.keys_under(SYNCED.to_string()).unwrap();
        assert_eq!(synced, [STATE]);
        let state = State::read(a.store.as_ref(), "a").unwrap();
        let user = &state.spaces[&me()[0].name()];
        assert!(user.keys.is_empty());
        assert_eq!(user.own_up_to[crate::stored::TIMERS], 29.0);
        // And nothing is sent twice.
        assert_eq!(a.syncer.sync(cloud.clone(), me(), 0.0).unwrap().pushed, 0);
        assert_eq!(cloud.keys(&me()[0]).len(), 30);
    }

    #[test]
    fn what_the_first_version_noted_as_sent_is_not_sent_again() {
        let cloud = FakeCloud::new();
        let a = phone("a");
        a.timers
            .add_timer("Eggs".to_string(), 420, None, 1.0)
            .unwrap();
        let key = a
            .store
            .keys_under("changes:".to_string())
            .unwrap()
            .remove(0);
        let note = serde_json::json!({
            "format": 1, "space": me()[0].name(), "seq": 1, "keys": [key], "cursor": "7"
        });
        a.store
            .put("synced:old".to_string(), note.to_string().into_bytes())
            .unwrap();
        a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        assert!(cloud.keys(&me()[0]).is_empty());
        assert_eq!(a.store.keys_under(SYNCED.to_string()).unwrap(), [STATE]);
    }

    #[test]
    fn audio_not_in_the_cloud_yet_is_looked_for_less_and_less_often() {
        use crate::sound_book::SoundBook;
        use std::sync::atomic::Ordering;
        let cloud = FakeCloud::new();
        let a = phone("a");
        let sounds = SoundBook::open(a.store.clone(), "a".to_string()).unwrap();
        sounds
            .import(b"song".to_vec(), "Song".to_string(), 1000, 1.0)
            .unwrap();
        a.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        let audio = std::mem::take(&mut *cloud.pieces.lock().unwrap());

        let b = phone("b");
        let reads = || cloud.piece_reads.load(Ordering::Relaxed);
        let minute = 60_000.0;
        b.syncer.sync(cloud.clone(), me(), 0.0).unwrap();
        assert_eq!(reads(), 1);
        b.syncer.sync(cloud.clone(), me(), 0.5 * minute).unwrap();
        assert_eq!(reads(), 1, "not again within a minute");
        b.syncer.sync(cloud.clone(), me(), 1.0 * minute).unwrap();
        assert_eq!(reads(), 2);
        b.syncer.sync(cloud.clone(), me(), 2.5 * minute).unwrap();
        assert_eq!(reads(), 2, "then not within two minutes");

        *cloud.pieces.lock().unwrap() = audio;
        let report = b.syncer.sync(cloud.clone(), me(), 3.0 * minute).unwrap();
        assert_eq!(report.sounds_pulled, 1);
        b.syncer.sync(cloud.clone(), me(), 10.0 * minute).unwrap();
        assert_eq!(reads(), 3, "and never once it is here");
    }
}
