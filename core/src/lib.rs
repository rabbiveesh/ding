//! Ding's rules: timers, runs, sets and alarms as append-only change logs folded into the
//! current state. Pure functions over data, plus one narrow boundary (`ChangeStore`)
//! through which the app hands in the stored logs. No I/O of its own.

mod error;
mod log;
mod recent_book;
mod recents;
mod run_book;
mod runs;
mod store;
mod stored;
mod timer_book;
mod timers;

pub use error::{DingError, UserFacing, UserMessage};
pub use recent_book::RecentBook;
pub use recents::{Recent, SaveAnswer, SaveSuggestion};
pub use run_book::RunBook;
pub use runs::{Run, RunOutcome, RunningTimer, Weekday};
pub use store::{ChangeStore, StoreError};
pub use timer_book::TimerBook;
pub use timers::{Timer, TimerChange};

uniffi::setup_scaffolding!();

/// The core's version, so the app can show which rules it is running.
#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}
