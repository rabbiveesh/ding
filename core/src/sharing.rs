//! Who sees what. Sets are private to their user unless shared with a household, and the
//! timers and alarms in a set go where it goes. The phone may hold more than its user should
//! see (a set the other person took back to private, a timer they moved out of a shared set);
//! those are hidden here. Signed out, or before the phone's first unlock, the phone's user is
//! unknown and everything on the phone shows (and rings).
//!
//! The viewer's own changes are told apart from the other person's by device: each device
//! notes whose it is (`devices`).

use std::collections::{BTreeMap, BTreeSet};
use std::sync::{Arc, RwLock};

use change_graph::{merge, Change, Edit};

use crate::alarms::AlarmEdit;
use crate::devices::{owners, DeviceEdit};
use crate::error::DingError;
use crate::log::{edits_of, Log};
use crate::sets::{SetDraft, SetEdit};
use crate::store::ChangeStore;
use crate::stored::{decode, device_of, ALARMS, DEVICES, SEEN, SETS, TIMERS};
use crate::sync::held_in_household;
use crate::timers::TimerEdit;

/// Who is looking: their households, and the devices that are theirs.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Viewer {
    pub households: BTreeSet<String>,
    pub devices: BTreeSet<String>,
}

/// Where each set is (by id, deleted sets too): its household, if shared.
pub fn set_places(changes: &[Change<SetEdit>]) -> BTreeMap<String, Option<String>> {
    merge::<SetDraft>(changes)
        .into_iter()
        .map(|merged| (merged.id, merged.record.household().cloned()))
        .collect()
}

/// The device that made the latest change matching `edit` to each record (by its clock),
/// or, if none, the record's first change.
pub fn made_by<E>(changes: &[Change<E>], edit: impl Fn(&E) -> bool) -> BTreeMap<String, String> {
    let mut by: BTreeMap<&str, (&Change<E>, bool)> = BTreeMap::new();
    for change in changes {
        let matches = matches!(&change.edit, Edit::Set(e) if edit(e));
        let replace = match by.get(change.record_id.as_str()) {
            None => true,
            Some((best, best_matches)) => match (matches, best_matches) {
                (true, false) => true,
                (false, true) => false,
                // Among matching changes the latest; among the rest the first.
                (true, true) => change.at > best.at,
                (false, false) => change.at < best.at,
            },
        };
        if replace {
            by.insert(&change.record_id, (change, matches));
        }
    }
    by.into_iter()
        .map(|(id, (change, _))| (id.to_string(), change.device.clone()))
        .collect()
}

/// The sets hidden from `viewer`: shared with a household they aren't in, or made private
/// by someone else.
pub fn hidden_sets(changes: &[Change<SetEdit>], viewer: &Viewer) -> BTreeSet<String> {
    let shared_by = made_by(changes, |e| matches!(e, SetEdit::Household(_)));
    let ever_shared: BTreeSet<&str> = changes
        .iter()
        .filter(|c| matches!(c.edit, Edit::Set(SetEdit::Household(_))))
        .map(|c| c.record_id.as_str())
        .collect();
    set_places(changes)
        .into_iter()
        .filter(|(id, household)| match household {
            Some(h) => !viewer.households.contains(h),
            // Never shared: it reached this phone through the user's own space.
            None if !ever_shared.contains(id.as_str()) => false,
            None => shared_by
                .get(id)
                .is_some_and(|device| !viewer.devices.contains(device)),
        })
        .map(|(id, _)| id)
        .collect()
}

/// Whether a timer or alarm in `set_id`, last placed there by `placed_by`, is hidden from
/// `viewer`. In a set this phone knows of, it goes with its set; in no set (or one this
/// phone has never seen), it is the user's only if one of their devices put it there.
pub fn hidden_placed(
    set_id: Option<&str>,
    placed_by: Option<&str>,
    sets: &BTreeMap<String, Option<String>>,
    hidden_sets: &BTreeSet<String>,
    viewer: &Viewer,
) -> bool {
    match set_id {
        Some(set) if sets.contains_key(set) => hidden_sets.contains(set),
        _ => placed_by.is_some_and(|device| !viewer.devices.contains(device)),
    }
}

/// The kinds of things that can be new from the other person.
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    Timers,
    Sets,
    Alarms,
}

impl Kind {
    fn prefix(self) -> &'static str {
        match self {
            Kind::Timers => TIMERS,
            Kind::Sets => SETS,
            Kind::Alarms => ALARMS,
        }
    }
}

/// Who is looking at this phone's data, and what they see of it.
#[derive(uniffi::Object)]
pub struct Sharing {
    store: Arc<dyn ChangeStore>,
    device: String,
    /// The sets: they decide what of everything else shows.
    pub(crate) sets: Log<SetEdit>,
    devices: Log<DeviceEdit>,
    viewer: RwLock<Option<Viewer>>,
}

#[uniffi::export]
impl Sharing {
    /// Opens the sets. Until `view_as`, everything shows.
    #[uniffi::constructor]
    pub fn open(store: Arc<dyn ChangeStore>, device: String) -> Result<Arc<Self>, DingError> {
        Ok(Arc::new(Sharing {
            sets: Log::open(store.clone(), SETS, device.clone())?,
            devices: Log::open(store.clone(), DEVICES, device.clone())?,
            store,
            device,
            viewer: RwLock::new(None),
        }))
    }

    /// The signed-in user (`uid`) and the households they are in; this device is noted as
    /// theirs. Call again after every sync: who the other devices belong to arrives with it.
    pub fn view_as(
        &self,
        uid: String,
        households: Vec<String>,
        at_ms: f64,
    ) -> Result<(), DingError> {
        self.devices.save(at_ms, |changes| {
            let theirs = owners(changes).get(&self.device) == Some(&uid);
            let edits = if theirs {
                vec![]
            } else {
                edits_of(&self.device, [Edit::Set(DeviceEdit::Owner(uid.clone()))])
            };
            Ok((edits, ()))
        })?;
        let mut devices: BTreeSet<String> = self
            .devices
            .read(owners)
            .into_iter()
            .filter(|(_, owner)| *owner == uid)
            .map(|(device, _)| device)
            .collect();
        devices.insert(self.device.clone());
        *self.viewer.write().expect("viewer lock") = Some(Viewer {
            households: households.into_iter().collect(),
            devices,
        });
        Ok(())
    }

    /// Nobody is signed in: everything on the phone shows.
    pub fn view_as_anyone(&self) {
        *self.viewer.write().expect("viewer lock") = None;
    }

    /// The households the viewer is in.
    pub fn households(&self) -> Vec<String> {
        self.viewer()
            .map(|v| v.households.into_iter().collect())
            .unwrap_or_default()
    }

    /// Whether the other person has added or changed `kind` since the user last looked.
    pub fn has_news(&self, kind: Kind) -> Result<bool, DingError> {
        Ok(!self.news_saves(kind)?.is_empty())
    }

    /// The ids of what the other person added or changed in `kind` since the user last
    /// looked, now marked seen: the screen showing them marks them once.
    pub fn take_news(&self, kind: Kind) -> Result<Vec<String>, DingError> {
        let saves = self.news_saves(kind)?;
        if saves.is_empty() {
            return Ok(Vec::new());
        }
        let mut ids = BTreeSet::new();
        for key in &saves {
            let Some(bytes) = self.store.get(key.clone())? else {
                continue;
            };
            let records = match kind {
                Kind::Timers => record_ids::<TimerEdit>(&bytes),
                Kind::Sets => record_ids::<SetEdit>(&bytes),
                Kind::Alarms => record_ids::<AlarmEdit>(&bytes),
            };
            ids.extend(records);
        }
        let mut seen = self.seen()?;
        seen.extend(saves);
        self.store.put(
            SEEN.to_string(),
            serde_json::to_vec(&seen).expect("keys always serialize"),
        )?;
        Ok(ids.into_iter().collect())
    }
}

impl Sharing {
    pub(crate) fn viewer(&self) -> Option<Viewer> {
        self.viewer.read().expect("viewer lock").clone()
    }

    /// Reads the sets again, taking in what sync stored.
    pub(crate) fn reload(&self) -> Result<(), DingError> {
        self.sets.reload()?;
        self.devices.reload()
    }

    /// Where each set is, and which are hidden from the viewer (none if nobody is signed in).
    pub(crate) fn set_view(&self) -> (BTreeMap<String, Option<String>>, BTreeSet<String>) {
        self.sets.read(|changes| {
            let places = set_places(changes);
            let hidden = self
                .viewer()
                .map(|viewer| hidden_sets(changes, &viewer))
                .unwrap_or_default();
            (places, hidden)
        })
    }

    /// The other person's saves the user has seen: one entry, replaced whole.
    fn seen(&self) -> Result<BTreeSet<String>, DingError> {
        Ok(self
            .store
            .get(SEEN.to_string())?
            .and_then(|bytes| serde_json::from_slice(&bytes).ok())
            .unwrap_or_default())
    }

    /// The saves of `kind` from the other person's devices, in the viewer's households,
    /// not yet seen.
    fn news_saves(&self, kind: Kind) -> Result<Vec<String>, DingError> {
        let Some(viewer) = self.viewer() else {
            return Ok(Vec::new());
        };
        let seen = self.seen()?;
        let mut news = Vec::new();
        for household in &viewer.households {
            for key in held_in_household(self.store.as_ref(), household)? {
                let theirs = device_of(&key).is_some_and(|d| !viewer.devices.contains(d));
                if theirs && key.starts_with(kind.prefix()) && !seen.contains(&key) {
                    news.push(key);
                }
            }
        }
        Ok(news)
    }
}

fn record_ids<E: serde::de::DeserializeOwned>(bytes: &[u8]) -> Vec<String> {
    decode::<E>(bytes)
        .map(|changes| changes.into_iter().map(|c| c.record_id).collect())
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cloud::Space;
    use crate::ring::{Sound, Vibration};
    use crate::run_book::RunBook;
    use crate::set_book::SetBook;
    use crate::sound_book::SoundBook;
    use crate::store::memory::MemoryStore;
    use crate::sync::fake::FakeCloud;
    use crate::sync::Syncer;
    use crate::timer_book::TimerBook;
    use crate::timers::Timer;

    const HOME: &str = "home";

    /// One person's phone, signed in as `uid`, in the household `home`.
    struct Phone {
        uid: String,
        sharing: Arc<Sharing>,
        timers: Arc<TimerBook>,
        sets: Arc<SetBook>,
        runs: Arc<RunBook>,
        sounds: Arc<SoundBook>,
        syncer: Arc<Syncer>,
    }

    impl Phone {
        fn new(uid: &str, device: &str) -> Phone {
            let store: Arc<dyn ChangeStore> = Arc::new(MemoryStore::default());
            let sharing = Sharing::open(store.clone(), device.to_string()).unwrap();
            let timers =
                TimerBook::open(store.clone(), device.to_string(), sharing.clone()).unwrap();
            let phone = Phone {
                uid: uid.to_string(),
                sets: SetBook::open(sharing.clone(), timers.clone()).unwrap(),
                runs: RunBook::open(store.clone(), device.to_string()).unwrap(),
                sounds: SoundBook::open(store.clone(), device.to_string()).unwrap(),
                syncer: Syncer::new(store, device.to_string()),
                sharing,
                timers,
            };
            phone.view();
            phone
        }

        fn view(&self) {
            self.sharing
                .view_as(self.uid.clone(), vec![HOME.to_string()], 0.5)
                .unwrap();
        }

        fn sync(&self, cloud: &Arc<FakeCloud>) {
            let spaces = vec![
                Space::User {
                    uid: self.uid.clone(),
                },
                Space::Household {
                    id: HOME.to_string(),
                },
            ];
            self.syncer.sync(cloud.clone(), spaces, 0.0).unwrap();
            self.timers.reload().unwrap();
            self.sets.reload().unwrap();
            self.runs.reload().unwrap();
            self.sounds.reload().unwrap();
            self.view();
        }

        fn set(&self, name: &str) -> crate::sets::Set {
            self.sets
                .add_set(
                    name.to_string(),
                    Sound::PhoneAlarm,
                    Vibration::Standard,
                    1.0,
                )
                .unwrap()
        }

        fn timer_in(&self, name: &str, set_id: Option<String>, at: f64) -> Timer {
            let timer = self
                .timers
                .add_timer(name.to_string(), 600, None, at)
                .unwrap();
            self.timers
                .edit_timer(Timer { set_id, ..timer }, at + 1.0)
                .unwrap()
        }

        fn timer_names(&self) -> Vec<String> {
            self.timers.timers().into_iter().map(|t| t.name).collect()
        }

        fn set_names(&self) -> Vec<String> {
            self.sets.sets().into_iter().map(|s| s.name).collect()
        }
    }

    fn all_sync(cloud: &Arc<FakeCloud>, phones: &[&Phone]) {
        for _ in 0..2 {
            for phone in phones {
                phone.sync(cloud);
            }
        }
    }

    #[test]
    fn a_shared_set_and_its_timers_show_for_the_other_person_and_private_ones_dont() {
        let cloud = FakeCloud::new();
        let (me, them) = (Phone::new("me", "a"), Phone::new("them", "b"));
        let baking = me.set("Baking");
        me.timer_in("Bread", Some(baking.id.clone()), 2.0);
        let mine = me.set("Mine");
        me.timer_in("Secret", Some(mine.id), 4.0);
        me.timer_in("Loose", None, 6.0);
        me.sets
            .share(baking.id, Some(HOME.to_string()), 8.0)
            .unwrap();
        all_sync(&cloud, &[&me, &them]);

        assert_eq!(them.set_names(), ["Baking"]);
        assert_eq!(them.timer_names(), ["Bread"]);
        assert_eq!(me.timer_names(), ["Bread", "Loose", "Secret"]);
        // Only the shared set's history (and whose each device is) reached the household.
        let household = cloud.keys(&Space::Household {
            id: HOME.to_string(),
        });
        let kinds: BTreeSet<&str> = household
            .iter()
            .map(|k| &k[..k.find(':').unwrap()])
            .collect();
        assert_eq!(kinds, BTreeSet::from(["changes", "devices", "sets"]));
        assert_eq!(
            household
                .iter()
                .filter(|k| k.starts_with("changes:"))
                .count(),
            2
        );
    }

    #[test]
    fn edits_to_a_shared_timer_reach_the_other_person() {
        let cloud = FakeCloud::new();
        let (me, them) = (Phone::new("me", "a"), Phone::new("them", "b"));
        let baking = me.set("Baking");
        me.sets
            .share(baking.id.clone(), Some(HOME.to_string()), 2.0)
            .unwrap();
        let bread = me.timer_in("Bread", Some(baking.id), 3.0);
        all_sync(&cloud, &[&me, &them]);
        them.timers
            .edit_timer(
                Timer {
                    duration_secs: 900,
                    ..bread
                },
                10.0,
            )
            .unwrap();
        all_sync(&cloud, &[&me, &them]);
        assert_eq!(me.timers.timers()[0].duration_secs, 900);
    }

    #[test]
    fn a_set_taken_back_to_private_disappears_for_the_other_person_who_keeps_their_runs() {
        let cloud = FakeCloud::new();
        let (me, them) = (Phone::new("me", "a"), Phone::new("them", "b"));
        let baking = me.set("Baking");
        me.sets
            .share(baking.id.clone(), Some(HOME.to_string()), 2.0)
            .unwrap();
        me.timer_in("Bread", Some(baking.id.clone()), 3.0);
        all_sync(&cloud, &[&me, &them]);
        let bread = them.timers.timers()[0].clone();
        let run = them.runs.start_timer(bread, 10.0, 0).unwrap();
        them.runs.stop(run.run_id, 20.0).unwrap();

        me.sets.share(baking.id, None, 30.0).unwrap();
        all_sync(&cloud, &[&me, &them]);
        assert!(them.set_names().is_empty());
        assert!(them.timer_names().is_empty());
        assert_eq!(them.runs.history().len(), 1);
        // Still the user's own.
        assert_eq!(me.set_names(), ["Baking"]);
        assert_eq!(me.timer_names(), ["Bread"]);
    }

    #[test]
    fn a_timer_the_other_person_moves_out_of_a_shared_set_becomes_theirs() {
        let cloud = FakeCloud::new();
        let (me, them) = (Phone::new("me", "a"), Phone::new("them", "b"));
        let baking = me.set("Baking");
        me.sets
            .share(baking.id.clone(), Some(HOME.to_string()), 2.0)
            .unwrap();
        me.timer_in("Bread", Some(baking.id), 3.0);
        all_sync(&cloud, &[&me, &them]);
        let bread = them.timers.timers()[0].clone();
        them.timers
            .edit_timer(
                Timer {
                    set_id: None,
                    ..bread
                },
                10.0,
            )
            .unwrap();
        all_sync(&cloud, &[&me, &them]);
        assert!(me.timer_names().is_empty());
        assert_eq!(them.timer_names(), ["Bread"]);
    }

    #[test]
    fn whats_new_from_the_other_person_is_marked_once() {
        let cloud = FakeCloud::new();
        let (me, them) = (Phone::new("me", "a"), Phone::new("them", "b"));
        let baking = me.set("Baking");
        me.sets
            .share(baking.id.clone(), Some(HOME.to_string()), 2.0)
            .unwrap();
        all_sync(&cloud, &[&me, &them]);
        let bread = them.timer_in("Bread", Some(baking.id), 10.0);
        all_sync(&cloud, &[&me, &them]);

        assert!(me.sharing.has_news(Kind::Timers).unwrap());
        assert_eq!(me.sharing.take_news(Kind::Timers).unwrap(), [bread.id]);
        assert!(me.sharing.take_news(Kind::Timers).unwrap().is_empty());
        // The person's own changes are never news to them.
        assert!(them.sharing.take_news(Kind::Timers).unwrap().is_empty());
        assert!(them.sharing.take_news(Kind::Sets).unwrap().len() == 1);
    }

    #[test]
    fn leaving_a_household_takes_back_the_sets_the_user_made_and_leaves_the_others() {
        let cloud = FakeCloud::new();
        let (me, them) = (Phone::new("me", "a"), Phone::new("them", "b"));
        let mine = me.set("Mine");
        me.sets.share(mine.id, Some(HOME.to_string()), 2.0).unwrap();
        all_sync(&cloud, &[&me, &them]);
        let theirs = them.set("Theirs");
        them.sets
            .share(theirs.id, Some(HOME.to_string()), 3.0)
            .unwrap();
        all_sync(&cloud, &[&me, &them]);
        assert_eq!(me.set_names(), ["Mine", "Theirs"]);

        me.sets.take_back_own(HOME.to_string(), 10.0).unwrap();
        all_sync(&cloud, &[&me, &them]);
        // Out of the household: the user keeps what they made.
        me.sharing.view_as("me".to_string(), vec![], 11.0).unwrap();
        assert_eq!(me.set_names(), ["Mine"]);
        assert_eq!(them.set_names(), ["Theirs"]);
    }

    #[test]
    fn a_set_left_in_a_household_the_user_has_left_moves_to_the_one_they_are_in() {
        let them = Phone::new("them", "b");
        let theirs = them.set("Theirs");
        // Shared with a household of their own, which they then left for ours.
        them.sets
            .share(theirs.id.clone(), Some("their-own".to_string()), 2.0)
            .unwrap();
        them.view();
        assert!(
            them.set_names().is_empty(),
            "hidden while in a household they left"
        );

        assert_eq!(them.sets.rehome_strays(3.0).unwrap(), 1);
        assert_eq!(them.set_names(), ["Theirs"]);
        assert_eq!(them.sets.sets()[0].household.as_deref(), Some(HOME));
        assert_eq!(them.sets.rehome_strays(4.0).unwrap(), 0);
    }

    #[test]
    fn signed_out_everything_on_the_phone_shows() {
        let cloud = FakeCloud::new();
        let (me, them) = (Phone::new("me", "a"), Phone::new("them", "b"));
        let baking = me.set("Baking");
        me.sets
            .share(baking.id.clone(), Some(HOME.to_string()), 2.0)
            .unwrap();
        me.timer_in("Bread", Some(baking.id.clone()), 3.0);
        all_sync(&cloud, &[&me, &them]);
        me.sets.share(baking.id, None, 4.0).unwrap();
        all_sync(&cloud, &[&me, &them]);
        assert!(them.timer_names().is_empty());
        them.sharing.view_as_anyone();
        assert_eq!(them.timer_names(), ["Bread"]);
    }

    fn clip(hash: &str, start_ms: u32, end_ms: u32) -> Sound {
        Sound::Imported {
            hash: hash.to_string(),
            start_ms,
            end_ms,
        }
    }

    #[test]
    fn a_sound_ringing_in_a_shared_set_reaches_the_other_persons_phone_once() {
        let cloud = FakeCloud::new();
        let (me, them) = (Phone::new("me", "a"), Phone::new("them", "b"));
        let song = me
            .sounds
            .import(b"song audio".to_vec(), "Song".to_string(), 180_000, 1.0)
            .unwrap();
        let secret = me
            .sounds
            .import(b"private audio".to_vec(), "Secret".to_string(), 1000, 1.5)
            .unwrap();
        let baking = me.set("Baking");
        me.sets
            .share(baking.id.clone(), Some(HOME.to_string()), 2.0)
            .unwrap();
        let bread = me.timer_in("Bread", Some(baking.id.clone()), 3.0);
        me.timers
            .edit_timer(
                Timer {
                    sound: Some(clip(&song.hash, 0, 30_000)),
                    ..bread
                },
                5.0,
            )
            .unwrap();
        let tea = me.timer_in("Tea", Some(baking.id), 6.0);
        // A second clip of the same song: its audio is still sent once.
        me.timers
            .edit_timer(
                Timer {
                    sound: Some(clip(&song.hash, 60_000, 90_000)),
                    ..tea
                },
                8.0,
            )
            .unwrap();
        all_sync(&cloud, &[&me, &them]);

        let theirs = them.sounds.sounds().unwrap();
        assert_eq!(theirs.len(), 1);
        assert_eq!((theirs[0].name.as_str(), theirs[0].here), ("Song", true));
        let household = Space::Household {
            id: HOME.to_string(),
        };
        let pieces = cloud.pieces.lock().unwrap();
        assert!(pieces.contains_key(&(household.clone(), song.hash.clone())));
        assert!(!pieces.contains_key(&(household, secret.hash.clone())));
        // Stored once: the shared song in the household, the secret in the user's own space.
        assert_eq!(pieces.len(), 2);
    }

    #[test]
    fn a_sound_whose_audio_hasnt_arrived_is_known_but_not_here() {
        let cloud = FakeCloud::new();
        let (me, other_phone) = (Phone::new("me", "a"), Phone::new("me", "c"));
        let song = me
            .sounds
            .import(b"song audio".to_vec(), "Song".to_string(), 1000, 1.0)
            .unwrap();
        all_sync(&cloud, &[&me]);
        // The audio is damaged in the cloud: it is never kept.
        for (_, piece) in cloud
            .pieces
            .lock()
            .unwrap()
            .values_mut()
            .flat_map(|p| p.values_mut())
        {
            piece[0] ^= 1;
        }
        other_phone.sync(&cloud);
        let sounds = other_phone.sounds.sounds().unwrap();
        assert_eq!(
            (sounds[0].hash.as_str(), sounds[0].here),
            (song.hash.as_str(), false)
        );
    }
}
