//! Errors as the user sees them. Every error that can reach the app implements
//! `UserFacing`; only those convert into `DingError`, the one error type the app receives.
//! So an error without a user-facing message can't reach the app: it doesn't compile.

/// An error that knows what to tell the user.
pub trait UserFacing: std::fmt::Display {
    /// What the user reads: plain words, no internals.
    fn user_message(&self) -> String;
}

/// The one error the app receives. It crosses into Kotlin as its message alone (a flat
/// error), and that message is always the user-facing one.
#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi(flat_error)]
pub enum DingError {
    #[error("{0}")]
    Failed(String),
}

impl<E: UserFacing> From<E> for DingError {
    fn from(error: E) -> Self {
        DingError::Failed(error.user_message())
    }
}
