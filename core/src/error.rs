//! Errors as the user sees them. Every error that can reach the app implements
//! `UserFacing`; only those convert into `DingError`, the one error type the app receives.
//! So an error without a user-facing message can't reach the app: it doesn't compile.

/// An error that knows what to tell the user.
pub trait UserFacing: std::fmt::Display {
    /// What the user reads: plain words, no internals.
    fn user_message(&self) -> String;
}

/// Words for the user. Its field is private, so the only way to make one is
/// `From<E: UserFacing>` on `DingError`: no code can hand the app raw error text.
///
/// ```compile_fail,E0423
/// let _ = ding_core::DingError::Failed(ding_core::UserMessage("raw internals".to_string()));
/// ```
#[derive(Debug)]
pub struct UserMessage(String);

impl std::fmt::Display for UserMessage {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}

/// The one error the app receives. It crosses into Kotlin as its message alone (a flat
/// error), and that message is always the user-facing one.
#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi(flat_error)]
pub enum DingError {
    #[error("{0}")]
    Failed(UserMessage),
}

impl<E: UserFacing> From<E> for DingError {
    fn from(error: E) -> Self {
        DingError::Failed(UserMessage(error.user_message()))
    }
}
