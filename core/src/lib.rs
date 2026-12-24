//! Ding's rules: timers, runs, sets and alarms as append-only change logs folded into the
//! current state. Pure functions over data, plus one narrow boundary (`ChangeStore`)
//! through which the app hands in the stored logs. No I/O of its own.

mod alarm_book;
mod alarm_here;
mod alarm_times;
mod alarms;
mod bundle;
mod cloud;
mod devices;
mod error;
mod log;
mod one_taps;
mod partings;
mod recent_book;
mod recents;
mod ring;
mod routes;
mod run_book;
mod runs;
mod say_it;
mod set_book;
mod set_groups;
mod sets;
mod sharing;
mod sound_book;
mod sounds;
mod store;
mod stored;
mod sync;
mod timer_book;
mod timers;
mod unlock;
mod versions;
mod widget;

pub use alarm_book::{AlarmBook, AlarmOnPhone, RingingAlarm, UpcomingAlarm};
pub use alarm_times::{
    alarm_time_digits, alarm_times, repeat_days, ring_day_in, ring_day_on, AlarmTime, Repeat,
    RingDay,
};
pub use alarms::{Alarm, AlarmClash, AlarmVersion, Day};
pub use cloud::{BundlePage, Cloud, CloudBundle, CloudError, Space};
pub use error::{DingError, UserFacing, UserMessage};
pub use one_taps::{one_taps, OneTap};
pub use partings::{partings, HouseholdMember, HouseholdSeen, Parting};
pub use recent_book::RecentBook;
pub use recents::{Recent, SaveAnswer, SaveSuggestion};
pub use ring::{default_ring, vibration_pattern, vibrations, Ring, Sound, Vibration};
pub use run_book::RunBook;
pub use runs::{Run, RunOutcome, RunningTimer, Weekday};
pub use say_it::{understand, Said, SaidAlarm, SaidTimer};
pub use set_book::SetBook;
pub use set_groups::{group_by_set, SetGroup};
pub use sets::{Set, SetClash, SetVersion};
pub use sharing::{Kind, Sharing};
pub use sound_book::SoundBook;
pub use sounds::{audio_key, max_sound_ms, sound_bit_rate, sound_sample_rate, ImportedSound};
pub use store::{ChangeStore, StoreError};
pub use sync::{sync_rules, syncs_to_cloud, SyncReport, SyncRules, Syncer};
pub use timer_book::TimerBook;
pub use timers::{Timer, TimerChange, TimerClash, TimerVersion};
pub use unlock::{
    sync_access, sync_unlock_offer, unlock_records, HouseholdUnlocks, SyncAccess, SyncPlan,
    SyncUnlockOffer, UnlockFacts, UnlockRecord,
};
pub use widget::{
    AlarmsWidget, DayRun, LaterRing, NextAlarm, TimerKey, TimerStrip, TimersWidget, Until,
};

uniffi::setup_scaffolding!();

/// The core's version, so the app can show which rules it is running.
#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}
