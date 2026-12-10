//! The cloud boundary: where saves are sent so other devices (and the other person in a
//! household) get them. Implemented in Kotlin over Firestore. It only moves bundles of
//! opaque bytes; what goes where is decided here, in `sync`.
//!
//! It is not a `ChangeStore`: reading the cloud costs quota per document, so it is read
//! only from where the last pull got to (a cursor), never listed whole.

use crate::error::UserFacing;

/// A place in the cloud that holds saves: one user's own, or a household's.
#[derive(uniffi::Enum, Clone, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Space {
    /// What only this user (on any of their devices) sees.
    User { uid: String },
    /// What everyone in the household sees.
    Household { id: String },
}

impl Space {
    /// A stable name for the space, for sync's bookkeeping.
    pub fn name(&self) -> String {
        match self {
            Space::User { uid } => format!("user:{uid}"),
            Space::Household { id } => format!("household:{id}"),
        }
    }
}

/// A bundle as the cloud hands it out.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct CloudBundle {
    pub bytes: Vec<u8>,
    /// Where reading on after this bundle starts.
    pub cursor: String,
}

/// Bundles from a space, oldest first.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct BundlePage {
    pub bundles: Vec<CloudBundle>,
    /// Whether there are more bundles after this page.
    pub more: bool,
}

/// Talking to the cloud failed.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum CloudError {
    /// No connection, or the cloud didn't answer in time.
    #[error("offline: {reason}")]
    Offline { reason: String },
    /// Not signed in, or the cloud refused (no access, or over the upload limits).
    #[error("refused: {reason}")]
    Refused { reason: String },
    #[error("cloud failed: {reason}")]
    Failed { reason: String },
}

impl From<uniffi::UnexpectedUniFFICallbackError> for CloudError {
    fn from(error: uniffi::UnexpectedUniFFICallbackError) -> Self {
        CloudError::Failed {
            reason: error.reason,
        }
    }
}

impl UserFacing for CloudError {
    fn user_message(&self) -> String {
        match self {
            CloudError::Offline { .. } => {
                "Couldn't reach the cloud. Your changes are safe on this phone and will sync later."
            }
            CloudError::Refused { .. } => {
                "The cloud refused the sync. Try signing in again; if it keeps happening, you may have reached the upload limit."
            }
            CloudError::Failed { .. } => {
                "Sync failed. Your changes are safe on this phone and will sync later."
            }
        }
        .to_string()
    }
}

/// The cloud, as the app reaches it.
#[uniffi::export(with_foreign)]
pub trait Cloud: Send + Sync {
    /// Adds a bundle to `space` under `id`, whole or not at all.
    fn add_bundle(&self, space: Space, id: String, bundle: Vec<u8>) -> Result<(), CloudError>;
    /// The bundles added to `space` after `cursor` (from the start if none), a page at a
    /// time.
    fn bundles_after(&self, space: Space, cursor: Option<String>)
        -> Result<BundlePage, CloudError>;
    /// Adds piece `index` (of `count`) of the audio of the sound `hash` to `space`, whole
    /// or not at all.
    fn add_piece(
        &self,
        space: Space,
        hash: String,
        index: u32,
        count: u32,
        piece: Vec<u8>,
    ) -> Result<(), CloudError>;
    /// Every piece of the audio of the sound `hash` in `space`, in order; none if it isn't
    /// all there.
    fn pieces(&self, space: Space, hash: String) -> Result<Option<Vec<Vec<u8>>>, CloudError>;
}
