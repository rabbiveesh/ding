//! Ding's rules: timers, sets and alarms as an append-only change log folded into the
//! current state. Pure functions over data, plus one narrow boundary (`ChangeStore`)
//! through which the app hands in the stored log. No I/O of its own.

mod error;
mod stored;
mod timer_book;
mod timers;

pub use error::{DingError, UserFacing, UserMessage};
pub use timer_book::{ChangeStore, StoreError, TimerBook};
pub use timers::{Timer, TimerChange};

uniffi::setup_scaffolding!();

/// The core's version, so the app can show which rules it is running.
#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}
