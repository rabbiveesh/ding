//! How changes are kept in storage. One save (the changes made together) is one entry,
//! so a save is stored whole or not at all. Each entry carries its format version, and
//! every format ever written stays readable.
//!
//! - Format 1: `{"format":1,"change":{..}}`, one change per entry.
//! - Format 2: `{"format":2,"changes":[..]}`, the changes of one save in one entry.
//!
//! Each kind of data keeps its saves under its own key prefix (`TIMERS`, `RUNS`).

use change_graph::Change;
use serde::{de::DeserializeOwned, Deserialize, Serialize};

/// The storage format written today.
pub const FORMAT: u32 = 2;

/// The key prefix of saved timers' changes (named before there was other data).
pub const TIMERS: &str = "changes:";

/// The key prefix of run history.
pub const RUNS: &str = "runs:";

/// The key prefix of alarms.
pub const ALARMS: &str = "alarms:";

/// The key prefix of this phone's own state for each alarm (whether it rings here, what
/// has rung). Never shared: sync must leave it out.
pub const ALARMS_HERE: &str = "alarms-here:";

/// The key prefix of sets.
pub const SETS: &str = "sets:";

/// The key prefix of answers to "Save this timer?".
pub const RECENTS: &str = "recents:";

/// The key prefix of imported sounds' names and lengths (by the hash of their audio).
pub const SOUNDS: &str = "sounds:";

/// The key prefix of imported sounds' audio (compressed, by its hash). It reaches other
/// devices in pieces of its own (`sync`), not as saves.
pub const AUDIO: &str = "audio:";

/// The key prefix of whose each device is.
pub const DEVICES: &str = "devices:";

/// The key prefix of sync's own bookkeeping: what each cloud space is known to hold, and
/// where pulling from it got to. Never shared.
pub const SYNCED: &str = "synced:";

/// The kinds of data that sync between devices, by key prefix. This phone's own alarm
/// state and sync's bookkeeping stay on the phone.
pub const SYNCED_KINDS: [&str; 7] = [TIMERS, SETS, ALARMS, RUNS, RECENTS, DEVICES, SOUNDS];

/// Whether the entry under `key` is one that syncs to the cloud.
pub fn syncs(key: &str) -> bool {
    SYNCED_KINDS.iter().any(|prefix| key.starts_with(prefix))
}

/// A save's key in its parts: its kind's prefix, the device that made it, and when (by that
/// device's clock). Keys are the prefix and the save's first change id, `<device>.<at>.<n>`.
pub fn save_parts(key: &str) -> Option<(&'static str, &str, f64)> {
    let prefix = SYNCED_KINDS.iter().find(|p| key.starts_with(*p))?;
    let (device, rest) = key[prefix.len()..].split_once('.')?;
    let (at, _) = rest.rsplit_once('.')?;
    Some((prefix, device, at.parse().ok()?))
}

/// The key of what the user has seen of the other person's changes (for the "new" marks):
/// one entry, replaced whole. Never shared.
pub const SEEN: &str = "seen";

/// The device that made the save stored under `key`.
pub fn device_of(key: &str) -> Option<&str> {
    save_parts(key).map(|(_, device, _)| device)
}

/// The storage key of a save: its kind's prefix and its first change, which is unique.
pub fn save_key<E>(prefix: &str, changes: &[Change<E>]) -> Option<String> {
    changes.first().map(|first| format!("{prefix}{}", first.id))
}

#[derive(Serialize)]
struct Save<'a, E> {
    format: u32,
    changes: &'a [Change<E>],
}

#[derive(Debug, thiserror::Error)]
pub enum DecodeError {
    #[error("unreadable stored changes: {0}")]
    Unreadable(#[from] serde_json::Error),
    #[error("stored changes have format {0}, newer than this app understands")]
    TooNew(u32),
}

pub fn encode<E: Serialize>(changes: &[Change<E>]) -> Vec<u8> {
    serde_json::to_vec(&Save {
        format: FORMAT,
        changes,
    })
    .expect("changes always serialize")
}

pub fn decode<E: DeserializeOwned>(bytes: &[u8]) -> Result<Vec<Change<E>>, DecodeError> {
    #[derive(Deserialize)]
    struct Format {
        format: u32,
    }
    #[derive(Deserialize)]
    #[serde(bound = "E: DeserializeOwned")]
    struct V1<E> {
        change: Change<E>,
    }
    #[derive(Deserialize)]
    #[serde(bound = "E: DeserializeOwned")]
    struct V2<E> {
        changes: Vec<Change<E>>,
    }
    match serde_json::from_slice::<Format>(bytes)?.format {
        1 => Ok(vec![serde_json::from_slice::<V1<E>>(bytes)?.change]),
        2 => Ok(serde_json::from_slice::<V2<E>>(bytes)?.changes),
        newer => Err(DecodeError::TooNew(newer)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::timers::{new_timer_edits, TimerChange};
    use change_graph::{record, Stamp};

    fn eggs() -> Vec<TimerChange> {
        let stamp = Stamp {
            at: 1.0,
            device: "phone".to_string(),
        };
        record(&[], "t1", new_timer_edits("Eggs", 420), &stamp)
    }

    #[test]
    fn a_stored_save_reads_back_the_same() {
        let changes = eggs();
        assert_eq!(decode::<_>(&encode(&changes)).unwrap(), changes);
    }

    #[test]
    fn changes_saved_by_the_first_version_of_the_app_still_read() {
        for change in eggs() {
            let v1 = serde_json::json!({ "format": 1, "change": change }).to_string();
            assert_eq!(decode(v1.as_bytes()).unwrap(), vec![change]);
        }
    }

    #[test]
    fn this_phones_own_alarm_state_never_syncs() {
        assert!(syncs("alarms:phone.1.000000"));
        assert!(!syncs("alarms-here:phone.1.000000"));
        assert!(!syncs("synced:abc"));
        assert!(syncs("changes:phone.1.000000"));
    }

    #[test]
    fn a_saves_key_says_which_device_made_it_and_when() {
        assert_eq!(
            save_parts("runs:9f2c-41.1733.5.000000"),
            Some((RUNS, "9f2c-41", 1733.5))
        );
        assert_eq!(save_parts("synced:abc"), None);
    }

    #[test]
    fn changes_from_a_newer_app_are_refused_rather_than_misread() {
        let bytes = br#"{"format":99,"changes":[]}"#;
        assert!(matches!(
            decode::<crate::timers::TimerEdit>(bytes),
            Err(DecodeError::TooNew(99))
        ));
    }
}
