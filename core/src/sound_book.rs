//! This device's imported sounds: their names and lengths in a change log of their own, and
//! their audio as one stored entry each.

use std::sync::Arc;

use crate::error::DingError;
use crate::log::{edits_of, Log};
use crate::sounds::{
    audio_key, checked, hash_of, new_sound_edits, sounds, ImportedSound, SoundEdit, SoundError,
};
use crate::store::ChangeStore;
use crate::stored::SOUNDS;

/// The imported sounds.
#[derive(uniffi::Object)]
pub struct SoundBook {
    log: Log<SoundEdit>,
    store: Arc<dyn ChangeStore>,
}

#[uniffi::export]
impl SoundBook {
    #[uniffi::constructor]
    pub fn open(store: Arc<dyn ChangeStore>, device: String) -> Result<Arc<Self>, DingError> {
        Ok(Arc::new(SoundBook {
            log: Log::open(store.clone(), SOUNDS, device)?,
            store,
        }))
    }

    /// Takes in saves that arrived in storage from elsewhere (through sync).
    pub fn reload(&self) -> Result<(), DingError> {
        self.log.reload()
    }

    /// The imported sounds, by name.
    pub fn sounds(&self) -> Result<Vec<ImportedSound>, DingError> {
        let mut list = Vec::new();
        for (hash, (name, duration_ms)) in self.log.read(sounds) {
            let here = self.store.get(audio_key(hash.clone()))?.is_some();
            list.push(ImportedSound {
                hash,
                name,
                duration_ms,
                here,
            });
        }
        list.sort_by(|a, b| a.name.cmp(&b.name).then_with(|| a.hash.cmp(&b.hash)));
        Ok(list)
    }

    /// Imports `audio` (already compressed by the app), `duration_ms` long, as `name`. The
    /// same audio imported twice is one sound.
    pub fn import(
        &self,
        audio: Vec<u8>,
        name: String,
        duration_ms: u32,
        at_ms: f64,
    ) -> Result<ImportedSound, DingError> {
        let name = checked(&audio, &name, duration_ms)?;
        let hash = hash_of(&audio);
        let key = audio_key(hash.clone());
        if self.store.get(key.clone())?.is_none() {
            self.store.put(key, audio)?;
        }
        let known = self.log.read(sounds).contains_key(&hash);
        if !known {
            self.log.save(at_ms, |_| {
                Ok((edits_of(&hash, new_sound_edits(&name, duration_ms)), ()))
            })?;
        }
        Ok(self
            .sounds()?
            .into_iter()
            .find(|s| s.hash == hash)
            .expect("just imported"))
    }

    /// Renames a sound.
    pub fn rename(&self, hash: String, name: String, at_ms: f64) -> Result<(), DingError> {
        let name = name.trim().to_string();
        if name.is_empty() {
            return Err(SoundError::NoName.into());
        }
        self.log.save(at_ms, |changes| {
            if !sounds(changes).contains_key(&hash) {
                return Err(SoundError::Gone(hash.clone()).into());
            }
            Ok((
                edits_of(&hash, [change_graph::Edit::Set(SoundEdit::Name(name))]),
                (),
            ))
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::memory::MemoryStore;

    #[test]
    fn an_imported_sound_is_still_there_after_reopening_the_app() {
        let store = Arc::new(MemoryStore::default());
        let book = SoundBook::open(store.clone(), "phone".to_string()).unwrap();
        let song = book
            .import(b"opus".to_vec(), " Song ".to_string(), 180_000, 1.0)
            .unwrap();
        assert_eq!((song.name.as_str(), song.here), ("Song", true));

        let reopened = SoundBook::open(store, "phone".to_string()).unwrap();
        assert_eq!(reopened.sounds().unwrap(), vec![song]);
    }

    #[test]
    fn the_same_audio_imported_twice_is_one_sound() {
        let book = SoundBook::open(Arc::new(MemoryStore::default()), "phone".to_string()).unwrap();
        book.import(b"opus".to_vec(), "Song".to_string(), 1000, 1.0)
            .unwrap();
        book.import(b"opus".to_vec(), "Again".to_string(), 1000, 2.0)
            .unwrap();
        assert_eq!(book.sounds().unwrap().len(), 1);
    }

    #[test]
    fn a_sound_longer_than_ten_minutes_is_refused() {
        let book = SoundBook::open(Arc::new(MemoryStore::default()), "phone".to_string()).unwrap();
        let error = book
            .import(b"opus".to_vec(), "Long".to_string(), 11 * 60 * 1000, 1.0)
            .unwrap_err();
        assert!(error.to_string().contains("too long"));
    }
}
