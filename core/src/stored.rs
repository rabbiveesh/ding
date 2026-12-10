//! How a change is kept in storage: one entry per change, keyed by its id, with the
//! format version stored alongside so later versions can migrate old entries.

use serde::{Deserialize, Serialize};

use crate::timers::TimerChange;

/// The storage format of a timer change written today.
pub const TIMER_CHANGE_FORMAT: u32 = 1;

/// The storage key of a change.
pub fn change_key(change: &TimerChange) -> String {
    format!("changes:{}", change.id)
}

/// The prefix every stored timer change's key starts with.
pub const CHANGE_KEY_PREFIX: &str = "changes:";

#[derive(Serialize, Deserialize)]
struct Envelope<T> {
    format: u32,
    change: T,
}

#[derive(Debug, thiserror::Error)]
pub enum DecodeError {
    #[error("unreadable stored change: {0}")]
    Unreadable(#[from] serde_json::Error),
    #[error("stored change has format {0}, newer than this app understands")]
    TooNew(u32),
}

pub fn encode(change: &TimerChange) -> Vec<u8> {
    serde_json::to_vec(&Envelope {
        format: TIMER_CHANGE_FORMAT,
        change,
    })
    .expect("a timer change always serializes")
}

pub fn decode(bytes: &[u8]) -> Result<TimerChange, DecodeError> {
    #[derive(Deserialize)]
    struct Format {
        format: u32,
    }
    let Format { format } = serde_json::from_slice(bytes)?;
    match format {
        TIMER_CHANGE_FORMAT => {
            let envelope: Envelope<TimerChange> = serde_json::from_slice(bytes)?;
            Ok(envelope.change)
        }
        newer => Err(DecodeError::TooNew(newer)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::timers::new_timer_edits;
    use change_graph::{record, Stamp};

    #[test]
    fn a_stored_change_reads_back_the_same() {
        let stamp = Stamp {
            at: 1.0,
            device: "phone".to_string(),
        };
        for change in record(&[], "t1", new_timer_edits("Eggs", 420), &stamp) {
            assert_eq!(decode(&encode(&change)).unwrap(), change);
        }
    }

    #[test]
    fn a_change_from_a_newer_app_is_refused_rather_than_misread() {
        let bytes = br#"{"format":99,"change":{}}"#;
        assert!(matches!(decode(bytes), Err(DecodeError::TooNew(99))));
    }
}
