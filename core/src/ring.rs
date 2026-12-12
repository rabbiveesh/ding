//! How a timer rings: which sound, and which vibration. A timer can choose its own sound;
//! otherwise it rings with its set's, and a timer outside any set (or a one-off) rings with
//! the phone's alarm sound and the standard vibration.

use serde::{Deserialize, Serialize};

use crate::sets::Set;
use crate::timers::Timer;

/// A sound to ring with. Every one rings the same on every phone the set reaches: there is
/// no way to name a file that is only on one phone (a ringtone picked from the phone is
/// imported first). Whatever the phone's alarm sound is counts, by design, as the same sound.
#[derive(uniffi::Enum, Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(tag = "kind", rename_all = "camelCase", from = "StoredSound")]
pub enum Sound {
    /// Whatever the phone's alarm sound is.
    PhoneAlarm,
    /// One of the sounds that come with the app, by its id.
    Bundled { id: String },
    /// A stretch (a clip) of a sound the user imported, by the hash of its compressed
    /// audio: from `start_ms` to `end_ms` into it. One sound can give many clips.
    #[serde(rename_all = "camelCase")]
    Imported {
        hash: String,
        start_ms: u32,
        end_ms: u32,
    },
}

/// A sound as storage may hold it: every kind ever saved, including those no longer made.
#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
enum StoredSound {
    PhoneAlarm,
    /// A ringtone on the phone that picked it, by its content URI: saved by versions that
    /// didn't import ringtones. It names a file other phones don't have, so it reads as the
    /// phone's alarm sound everywhere.
    Phone {},
    Bundled {
        id: String,
    },
    #[serde(rename_all = "camelCase")]
    Imported {
        hash: String,
        start_ms: u32,
        end_ms: u32,
    },
}

impl From<StoredSound> for Sound {
    fn from(stored: StoredSound) -> Self {
        match stored {
            StoredSound::PhoneAlarm | StoredSound::Phone {} => Sound::PhoneAlarm,
            StoredSound::Bundled { id } => Sound::Bundled { id },
            StoredSound::Imported {
                hash,
                start_ms,
                end_ms,
            } => Sound::Imported {
                hash,
                start_ms,
                end_ms,
            },
        }
    }
}

/// How the phone vibrates while ringing.
#[derive(uniffi::Enum, Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub enum Vibration {
    None,
    Standard,
    ShortPulses,
    Long,
    Heartbeat,
}

/// Every vibration, in the order to offer them.
#[uniffi::export]
pub fn vibrations() -> Vec<Vibration> {
    vec![
        Vibration::Standard,
        Vibration::ShortPulses,
        Vibration::Long,
        Vibration::Heartbeat,
        Vibration::None,
    ]
}

/// The vibration as alternating off and on times in milliseconds, starting with off,
/// repeated while ringing. Empty means don't vibrate.
#[uniffi::export]
pub fn vibration_pattern(vibration: Vibration) -> Vec<u64> {
    match vibration {
        Vibration::None => vec![],
        Vibration::Standard => vec![0, 800, 600],
        Vibration::ShortPulses => vec![0, 200, 200],
        Vibration::Long => vec![0, 1500, 500],
        Vibration::Heartbeat => vec![0, 100, 100, 100, 700],
    }
}

/// What a timer rings with.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct Ring {
    pub sound: Sound,
    pub vibration: Vibration,
}

/// What a timer outside any set (or a one-off) rings with.
#[uniffi::export]
pub fn default_ring() -> Ring {
    Ring::default()
}

impl Default for Ring {
    fn default() -> Self {
        Ring {
            sound: Sound::PhoneAlarm,
            vibration: Vibration::Standard,
        }
    }
}

/// What the timer `timer_id` rings with (none: a one-off), given the saved timers and sets.
pub fn ring_for(timer_id: Option<&str>, timers: &[Timer], sets: &[Set]) -> Ring {
    let timer = timer_id.and_then(|id| timers.iter().find(|t| t.id == id));
    ring_with(
        timer.and_then(|t| t.sound.as_ref()),
        timer.and_then(|t| t.set_id.as_deref()),
        sets,
    )
}

/// What something with its own sound (if any) in the set `set_id` (if any) rings with:
/// its own sound, else its set's; its set's vibration.
pub fn ring_with(own_sound: Option<&Sound>, set_id: Option<&str>, sets: &[Set]) -> Ring {
    let set = set_id.and_then(|id| sets.iter().find(|s| s.id == id));
    let inherited = set.map_or_else(Ring::default, |set| Ring {
        sound: set.sound.clone(),
        vibration: set.vibration,
    });
    Ring {
        sound: own_sound.cloned().unwrap_or(inherited.sound),
        vibration: inherited.vibration,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn set() -> Set {
        Set {
            id: "s1".to_string(),
            name: "Baking".to_string(),
            sound: Sound::Bundled {
                id: "chime".to_string(),
            },
            vibration: Vibration::Heartbeat,
            household: None,
        }
    }

    fn timer(set_id: Option<&str>, sound: Option<Sound>) -> Timer {
        Timer {
            id: "t1".to_string(),
            name: "Bread".to_string(),
            duration_secs: 1800,
            set_id: set_id.map(str::to_string),
            sound,
            pinned: false,
            position: None,
        }
    }

    #[test]
    fn a_timer_in_a_set_rings_with_the_sets_sound_and_vibration() {
        let ring = ring_for(Some("t1"), &[timer(Some("s1"), None)], &[set()]);
        assert_eq!(ring.sound, set().sound);
        assert_eq!(ring.vibration, Vibration::Heartbeat);
    }

    #[test]
    fn a_timer_with_its_own_sound_rings_with_it_and_still_vibrates_like_its_set() {
        let own = Sound::Bundled {
            id: "bell".to_string(),
        };
        let ring = ring_for(
            Some("t1"),
            &[timer(Some("s1"), Some(own.clone()))],
            &[set()],
        );
        assert_eq!(ring.sound, own);
        assert_eq!(ring.vibration, Vibration::Heartbeat);
    }

    #[test]
    fn a_one_off_rings_with_the_phones_alarm_sound() {
        assert_eq!(ring_for(None, &[], &[set()]), Ring::default());
    }

    #[test]
    fn a_timer_whose_set_was_deleted_rings_with_the_phones_alarm_sound() {
        assert_eq!(
            ring_for(Some("t1"), &[timer(Some("gone"), None)], &[set()]),
            Ring::default()
        );
    }

    #[test]
    fn every_vibration_but_none_actually_vibrates() {
        for vibration in vibrations() {
            let pattern = vibration_pattern(vibration);
            let vibrates = pattern.iter().skip(1).step_by(2).any(|&on| on > 0);
            assert_eq!(vibrates, vibration != Vibration::None, "{vibration:?}");
        }
    }

    #[test]
    fn a_ringtone_saved_by_an_older_version_rings_as_the_phones_alarm_sound_everywhere() {
        let old = r#"{"kind":"phone","uri":"content://media/external/audio/media/110963"}"#;
        assert_eq!(
            serde_json::from_str::<Sound>(old).unwrap(),
            Sound::PhoneAlarm
        );
    }

    #[test]
    fn every_sound_reads_back_as_saved() {
        for sound in [
            Sound::PhoneAlarm,
            Sound::Bundled {
                id: "bell".to_string(),
            },
            Sound::Imported {
                hash: "ab".to_string(),
                start_ms: 1,
                end_ms: 2,
            },
        ] {
            let json = serde_json::to_string(&sound).unwrap();
            assert_eq!(serde_json::from_str::<Sound>(&json).unwrap(), sound);
        }
    }
}
