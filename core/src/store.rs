//! The storage boundary: where the app keeps the change log, as plain keys and opaque
//! values. It knows nothing about timers or runs; implemented in Kotlin.

use crate::error::UserFacing;

/// Storage failed in the app.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum StoreError {
    #[error("storage failed: {reason}")]
    Failed { reason: String },
}

impl From<uniffi::UnexpectedUniFFICallbackError> for StoreError {
    fn from(error: uniffi::UnexpectedUniFFICallbackError) -> Self {
        StoreError::Failed {
            reason: error.reason,
        }
    }
}

impl UserFacing for StoreError {
    fn user_message(&self) -> String {
        match self {
            StoreError::Failed { .. } => {
                "Couldn't save on this phone. Please try again.".to_string()
            }
        }
    }
}

/// Where the app keeps the change log: plain keys and opaque values, the same shape as an
/// unstorage driver.
#[uniffi::export(with_foreign)]
pub trait ChangeStore: Send + Sync {
    /// Keeps `value` under `key`, whole or not at all, in place of anything there before.
    /// Saves never reuse a key, so a save is never overwritten; only bookkeeping that is
    /// not part of the change log (sync's state) is replaced.
    fn put(&self, key: String, value: Vec<u8>) -> Result<(), StoreError>;
    /// Forgets `key`. Only bookkeeping is ever removed, never a save.
    fn remove(&self, key: String) -> Result<(), StoreError>;
    /// Every value whose key starts with `prefix`.
    fn values_under(&self, prefix: String) -> Result<Vec<Vec<u8>>, StoreError>;
    /// Every key that starts with `prefix`.
    fn keys_under(&self, prefix: String) -> Result<Vec<String>, StoreError>;
    /// The value under `key`, if there is one.
    fn get(&self, key: String) -> Result<Option<Vec<u8>>, StoreError>;
}

#[cfg(test)]
pub mod memory {
    use super::*;
    use std::collections::BTreeMap;
    use std::sync::Mutex;

    /// A store that keeps everything in memory, for tests.
    #[derive(Default)]
    pub struct MemoryStore(pub Mutex<BTreeMap<String, Vec<u8>>>);

    impl ChangeStore for MemoryStore {
        fn put(&self, key: String, value: Vec<u8>) -> Result<(), StoreError> {
            self.0.lock().unwrap().insert(key, value);
            Ok(())
        }
        fn values_under(&self, prefix: String) -> Result<Vec<Vec<u8>>, StoreError> {
            Ok(self
                .0
                .lock()
                .unwrap()
                .iter()
                .filter(|(key, _)| key.starts_with(&prefix))
                .map(|(_, value)| value.clone())
                .collect())
        }
        fn keys_under(&self, prefix: String) -> Result<Vec<String>, StoreError> {
            Ok(self
                .0
                .lock()
                .unwrap()
                .keys()
                .filter(|key| key.starts_with(&prefix))
                .cloned()
                .collect())
        }
        fn get(&self, key: String) -> Result<Option<Vec<u8>>, StoreError> {
            Ok(self.0.lock().unwrap().get(&key).cloned())
        }
        fn remove(&self, key: String) -> Result<(), StoreError> {
            self.0.lock().unwrap().remove(&key);
            Ok(())
        }
    }

    /// A store whose every save fails, as on a full disk.
    pub struct BrokenStore;

    impl ChangeStore for BrokenStore {
        fn put(&self, _: String, _: Vec<u8>) -> Result<(), StoreError> {
            Err(StoreError::Failed {
                reason: "disk full".to_string(),
            })
        }
        fn values_under(&self, _: String) -> Result<Vec<Vec<u8>>, StoreError> {
            Ok(vec![])
        }
        fn keys_under(&self, _: String) -> Result<Vec<String>, StoreError> {
            Ok(vec![])
        }
        fn get(&self, _: String) -> Result<Option<Vec<u8>>, StoreError> {
            Ok(None)
        }
        fn remove(&self, _: String) -> Result<(), StoreError> {
            Ok(())
        }
    }
}
