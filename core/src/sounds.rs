//! Imported sounds: audio the user brought in, compressed (Opus) by the app, kept by the
//! hash of its bytes so the same sound is stored (and sent) once, whoever imports it. Its
//! name and length are a record in the change log, keyed by that hash; the audio itself is
//! one stored entry (`AUDIO`), sent to the cloud in pieces small enough for a document.

use std::collections::BTreeMap;

use change_graph::{merge, Change, Edit, Record};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::error::UserFacing;
use crate::stored::AUDIO;

/// The longest sound that can be imported: about 2.4 MB at 32 kbps.
pub const MAX_SOUND_MS: u32 = 10 * 60 * 1000;

/// The longest sound that can be imported, in milliseconds (the app cuts a longer one there).
#[uniffi::export]
pub fn max_sound_ms() -> u32 {
    MAX_SOUND_MS
}

/// The bit rate the app compresses imported sounds to (mono Opus).
#[uniffi::export]
pub fn sound_bit_rate() -> u32 {
    32_000
}

/// The sample rate the app compresses imported sounds at: 24 kHz carries alarm sounds well
/// (Opus "super-wideband") and takes about a third less time to compress than 48 kHz.
#[uniffi::export]
pub fn sound_sample_rate() -> u32 {
    24_000
}

/// The most bytes of compressed audio one sound may take.
pub const MAX_SOUND_BYTES: usize = 3_000_000;

/// The most bytes of audio in one piece sent to the cloud (a document holds 1 MiB).
pub const PIECE_BYTES: usize = 900_000;

/// An imported sound, as the app shows it.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct ImportedSound {
    pub hash: String,
    pub name: String,
    pub duration_ms: u32,
    /// Whether its audio is on this phone (if not, what uses it rings with the default).
    pub here: bool,
}

/// One field of an imported sound.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum SoundEdit {
    Name(String),
    DurationMs(u32),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum SoundField {
    Name,
    DurationMs,
}

pub type SoundChange = Change<SoundEdit>;

#[derive(Default)]
pub struct SoundDraft {
    name: Option<String>,
    duration_ms: Option<u32>,
}

impl Record for SoundDraft {
    type Edit = SoundEdit;
    type Field = SoundField;

    fn field(edit: &SoundEdit) -> SoundField {
        match edit {
            SoundEdit::Name(_) => SoundField::Name,
            SoundEdit::DurationMs(_) => SoundField::DurationMs,
        }
    }

    fn apply(&mut self, edit: &SoundEdit) {
        match edit {
            SoundEdit::Name(name) => self.name = Some(name.clone()),
            SoundEdit::DurationMs(ms) => self.duration_ms = Some(*ms),
        }
    }
}

/// The imported sounds the log adds up to (by hash: name and length), by name.
pub fn sounds(changes: &[SoundChange]) -> BTreeMap<String, (String, u32)> {
    merge::<SoundDraft>(changes)
        .into_iter()
        .filter(|m| !m.deleted)
        .filter_map(|m| Some((m.id, (m.record.name?, m.record.duration_ms?))))
        .collect()
}

/// The edits that record a sound under `name`, `duration_ms` long.
pub fn new_sound_edits(name: &str, duration_ms: u32) -> Vec<Edit<SoundEdit>> {
    vec![
        Edit::Set(SoundEdit::Name(name.to_string())),
        Edit::Set(SoundEdit::DurationMs(duration_ms)),
    ]
}

/// The hash a sound is known by: SHA-256 of its bytes, in hex.
pub fn hash_of(audio: &[u8]) -> String {
    hex::encode(Sha256::digest(audio))
}

/// Where a sound's audio is stored on the phone.
#[uniffi::export]
pub fn audio_key(hash: String) -> String {
    format!("{AUDIO}{hash}")
}

/// The audio in pieces, each small enough for one cloud document.
pub fn pieces(audio: &[u8]) -> Vec<&[u8]> {
    audio.chunks(PIECE_BYTES).collect()
}

/// The audio back from its pieces, if they add up to the sound `hash` names (pieces that
/// are missing, damaged or from another sound don't).
pub fn joined(hash: &str, pieces: &[Vec<u8>]) -> Option<Vec<u8>> {
    let audio = pieces.concat();
    (hash_of(&audio) == hash).then_some(audio)
}

/// Why a sound can't be imported.
#[derive(Debug, thiserror::Error, PartialEq)]
pub enum SoundError {
    #[error("sound is {0} ms long")]
    TooLong(u32),
    #[error("sound is {0} bytes")]
    TooBig(usize),
    #[error("empty sound")]
    Empty,
    #[error("a sound needs a name")]
    NoName,
    #[error("sound {0} is gone")]
    Gone(String),
}

impl UserFacing for SoundError {
    fn user_message(&self) -> String {
        match self {
            SoundError::TooLong(_) => {
                "That sound is too long: up to 10 minutes can be imported.".to_string()
            }
            SoundError::TooBig(_) => "That sound is too big to import.".to_string(),
            SoundError::Empty => "That file has no sound in it.".to_string(),
            SoundError::NoName => "Give the sound a name.".to_string(),
            SoundError::Gone(_) => "That sound has been deleted.".to_string(),
        }
    }
}

/// Checks a sound can be imported as it is.
pub fn checked(audio: &[u8], name: &str, duration_ms: u32) -> Result<String, SoundError> {
    let name = name.trim();
    if name.is_empty() {
        return Err(SoundError::NoName);
    }
    if audio.is_empty() || duration_ms == 0 {
        return Err(SoundError::Empty);
    }
    if duration_ms > MAX_SOUND_MS {
        return Err(SoundError::TooLong(duration_ms));
    }
    if audio.len() > MAX_SOUND_BYTES {
        return Err(SoundError::TooBig(audio.len()));
    }
    Ok(name.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_same_audio_is_always_known_by_the_same_hash() {
        assert_eq!(hash_of(b"ding"), hash_of(b"ding"));
        assert_ne!(hash_of(b"ding"), hash_of(b"dong"));
        assert_eq!(hash_of(b"").len(), 64);
    }

    #[test]
    fn a_sound_split_into_pieces_joins_back_only_whole_and_in_order() {
        let audio: Vec<u8> = (0..2_000_000u32).map(|n| (n % 251) as u8).collect();
        let hash = hash_of(&audio);
        let pieces: Vec<Vec<u8>> = pieces(&audio).into_iter().map(<[u8]>::to_vec).collect();
        assert_eq!(pieces.len(), 3);
        assert!(pieces.iter().all(|p| p.len() <= PIECE_BYTES));
        assert_eq!(joined(&hash, &pieces), Some(audio));
        assert_eq!(joined(&hash, &pieces[..2]), None);
        let mut swapped = pieces.clone();
        swapped.swap(0, 1);
        assert_eq!(joined(&hash, &swapped), None);
    }
}
