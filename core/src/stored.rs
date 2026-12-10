//! How changes are kept in storage. One save (the changes made together) is one entry,
//! so a save is stored whole or not at all. Each entry carries its format version, and
//! every format ever written stays readable.
//!
//! - Format 1: `{"format":1,"change":{..}}`, one change per entry.
//! - Format 2: `{"format":2,"changes":[..]}`, the changes of one save in one entry.

use serde::{Deserialize, Serialize};

use crate::timers::TimerChange;

/// The storage format written today.
pub const FORMAT: u32 = 2;

/// The prefix every stored entry of changes starts its key with.
pub const CHANGE_KEY_PREFIX: &str = "changes:";

/// The storage key of a save: named after its first change, which is unique.
pub fn save_key(changes: &[TimerChange]) -> Option<String> {
    changes
        .first()
        .map(|first| format!("{CHANGE_KEY_PREFIX}{}", first.id))
}

#[derive(Serialize)]
struct Save<'a> {
    format: u32,
    changes: &'a [TimerChange],
}

#[derive(Debug, thiserror::Error)]
pub enum DecodeError {
    #[error("unreadable stored changes: {0}")]
    Unreadable(#[from] serde_json::Error),
    #[error("stored changes have format {0}, newer than this app understands")]
    TooNew(u32),
}

pub fn encode(changes: &[TimerChange]) -> Vec<u8> {
    serde_json::to_vec(&Save {
        format: FORMAT,
        changes,
    })
    .expect("timer changes always serialize")
}

pub fn decode(bytes: &[u8]) -> Result<Vec<TimerChange>, DecodeError> {
    #[derive(Deserialize)]
    struct Format {
        format: u32,
    }
    #[derive(Deserialize)]
    struct V1 {
        change: TimerChange,
    }
    #[derive(Deserialize)]
    struct V2 {
        changes: Vec<TimerChange>,
    }
    match serde_json::from_slice::<Format>(bytes)?.format {
        1 => Ok(vec![serde_json::from_slice::<V1>(bytes)?.change]),
        2 => Ok(serde_json::from_slice::<V2>(bytes)?.changes),
        newer => Err(DecodeError::TooNew(newer)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::timers::new_timer_edits;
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
        assert_eq!(decode(&encode(&changes)).unwrap(), changes);
    }

    #[test]
    fn changes_saved_by_the_first_version_of_the_app_still_read() {
        for change in eggs() {
            let v1 = serde_json::json!({ "format": 1, "change": change }).to_string();
            assert_eq!(decode(v1.as_bytes()).unwrap(), vec![change]);
        }
    }

    #[test]
    fn changes_from_a_newer_app_are_refused_rather_than_misread() {
        let bytes = br#"{"format":99,"changes":[]}"#;
        assert!(matches!(decode(bytes), Err(DecodeError::TooNew(99))));
    }
}
