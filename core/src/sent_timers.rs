//! A running timer sent to the household: the other person is offered it and, if they take
//! it, it carries on on their phone from where the countdown is, as a run of their own.
//!
//! An offer is not stored or synced: it travels once, as a message, and only taking it
//! leaves a trace (the run it starts, in the taker's run history). After that the two runs
//! are separate: time added or a stop on one phone doesn't change the other.
//!
//! The message is versioned like everything stored:
//!
//! - Format 1: `{"format":1,"timer":{..}}`, the `SentTimer` as JSON.

use serde::{Deserialize, Serialize};

use crate::error::{DingError, UserFacing};
use crate::runs::{start_edits, RunEdit, RunError, RunningTimer, Start};
use crate::timers::Timer;
use change_graph::Edit;

/// The message format written today.
pub const SENT_TIMER_FORMAT: u32 = 1;

/// Where a sent timer's countdown is.
#[derive(uniffi::Enum, Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "state", rename_all = "camelCase")]
pub enum Countdown {
    /// Counting down: it rings at `ends_at_ms` (epoch milliseconds, the same moment on
    /// every phone whose clock is right, however late the message arrives).
    #[serde(rename_all = "camelCase")]
    Counting { ends_at_ms: f64 },
    /// Paused with `left_ms` to go; it stays paused when taken.
    #[serde(rename_all = "camelCase")]
    Paused { left_ms: f64 },
}

/// A running timer as it is sent to the household.
#[derive(uniffi::Record, Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct SentTimer {
    /// This sending, so the same offer arriving twice is one offer.
    pub id: String,
    /// Who sent it, as their name shows in the app (user data, typed or from their
    /// account).
    pub from: String,
    pub name: Option<String>,
    /// The saved timer it is a run of, if any. The taker's run keeps it only if they can
    /// see that timer (it is in a shared set).
    pub timer_id: Option<String>,
    /// Its whole length so far: planned plus added.
    pub duration_secs: u32,
    pub countdown: Countdown,
    pub sent_at_ms: f64,
}

/// Why a timer can't be sent or taken.
#[derive(Debug, thiserror::Error, PartialEq)]
pub enum SentTimerError {
    #[error("the sent timer rang before it was taken")]
    AlreadyRang,
    #[error("unreadable sent timer: {0}")]
    Unreadable(String),
    #[error("sent timer has format {0}, newer than this app understands")]
    TooNew(u32),
}

impl UserFacing for SentTimerError {
    fn user_message(&self) -> String {
        match self {
            SentTimerError::AlreadyRang => "That timer has already finished.",
            SentTimerError::Unreadable(_) => "That timer couldn't be read.",
            SentTimerError::TooNew(_) => {
                "That timer came from a newer Ding. Update Ding to take it."
            }
        }
        .to_string()
    }
}

/// The offer of `timer`, sent by `from` at `now_ms`. Only a timer counting down or paused
/// can be sent: one ringing has nothing left to hand over, and a step of a series still
/// waiting its turn hasn't started.
pub fn send(
    timer: &RunningTimer,
    from: &str,
    id: String,
    now_ms: f64,
) -> Result<SentTimer, RunError> {
    if timer.ringing {
        return Err(RunError::Ringing(timer.run_id.clone()));
    }
    if timer.starts_at_ms > now_ms {
        return Err(RunError::NotStarted(timer.run_id.clone()));
    }
    let countdown = if timer.paused {
        Countdown::Paused {
            left_ms: timer.left_ms,
        }
    } else {
        Countdown::Counting {
            ends_at_ms: timer.ends_at_ms,
        }
    };
    Ok(SentTimer {
        id,
        from: from.to_string(),
        name: timer.name.clone(),
        timer_id: timer.timer_id.clone(),
        duration_secs: timer.duration_secs,
        countdown,
        sent_at_ms: now_ms,
    })
}

/// How long a paused timer's offer lasts, in seconds: it can wait, but not forever.
const PAUSED_OFFER_SECS: u32 = 12 * 60 * 60;

/// How long the offer of `sent` lasts from `now_ms`, in whole seconds (at least one): until
/// it would ring, since after that there is nothing left to take.
#[uniffi::export]
pub fn offer_lasts_secs(sent: SentTimer, now_ms: f64) -> u32 {
    match sent.countdown {
        Countdown::Counting { ends_at_ms } => {
            ((ends_at_ms - now_ms) / 1000.0).ceil().max(1.0) as u32
        }
        Countdown::Paused { .. } => PAUSED_OFFER_SECS,
    }
}

/// The edits that start the taker's run of `sent` at `now_ms`, so it rings when the sent
/// one does (or, paused, has what it had left). `seen` is the saved timer it is a run of,
/// if the taker can see it.
pub fn take_edits(
    sent: &SentTimer,
    seen: Option<&Timer>,
    now_ms: f64,
    utc_offset_mins: i32,
) -> Result<Vec<Edit<RunEdit>>, DingError> {
    let whole_ms = f64::from(sent.duration_secs) * 1000.0;
    let (left_ms, paused) = match sent.countdown {
        Countdown::Counting { ends_at_ms } => (ends_at_ms - now_ms, false),
        Countdown::Paused { left_ms } => (left_ms, true),
    };
    if left_ms <= 0.0 {
        return Err(SentTimerError::AlreadyRang.into());
    }
    // Started as long ago as it has been going, so its whole length and what is left both
    // show as they did on the sender's phone. Only a sender's clock far ahead of this one
    // leaves more than the whole length: then it starts now with the time it has left.
    let (started_at, duration_secs) = if left_ms <= whole_ms {
        (now_ms - (whole_ms - left_ms), sent.duration_secs)
    } else {
        (now_ms, (left_ms / 1000.0).ceil() as u32)
    };
    let mut edits = start_edits(&Start {
        timer_id: seen
            .filter(|timer| Some(&timer.id) == sent.timer_id.as_ref())
            .map(|timer| timer.id.clone()),
        after: None,
        name: sent.name.clone(),
        duration_secs,
        at_ms: started_at,
        utc_offset_mins,
    })?;
    if paused {
        edits.push(Edit::Set(RunEdit::PausedSince(Some(now_ms))));
    }
    Ok(edits)
}

#[derive(Serialize)]
struct WireOut<'a> {
    format: u32,
    timer: &'a SentTimer,
}

#[derive(Deserialize)]
struct WireFormat {
    format: u32,
}

#[derive(Deserialize)]
struct WireIn {
    timer: SentTimer,
}

/// `sent` as the message that carries it to the other phone.
#[uniffi::export]
pub fn sent_timer_message(sent: SentTimer) -> Vec<u8> {
    serde_json::to_vec(&WireOut {
        format: SENT_TIMER_FORMAT,
        timer: &sent,
    })
    .expect("a sent timer is always JSON")
}

/// The sent timer a message carries.
#[uniffi::export]
pub fn read_sent_timer(message: Vec<u8>) -> Result<SentTimer, DingError> {
    Ok(read(&message)?)
}

fn read(message: &[u8]) -> Result<SentTimer, SentTimerError> {
    let unreadable = |e: serde_json::Error| SentTimerError::Unreadable(e.to_string());
    let WireFormat { format } = serde_json::from_slice(message).map_err(unreadable)?;
    if format > SENT_TIMER_FORMAT {
        return Err(SentTimerError::TooNew(format));
    }
    let WireIn { timer } = serde_json::from_slice(message).map_err(unreadable)?;
    Ok(timer)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::runs::{running, RunChange};
    use change_graph::{record, Stamp};

    const MINUTE: f64 = 60_000.0;
    /// Wednesday 2026-12-09, 07:30 UTC.
    const NOW: f64 = 1_796_801_400_000.0;

    fn going(left_ms: f64, paused: bool) -> RunningTimer {
        RunningTimer {
            run_id: "r1".to_string(),
            timer_id: Some("t1".to_string()),
            name: Some("Pasta".to_string()),
            duration_secs: 600,
            starts_at_ms: NOW - (600_000.0 - left_ms),
            ends_at_ms: NOW + left_ms,
            ringing: false,
            paused,
            left_ms,
        }
    }

    fn pasta() -> Timer {
        Timer {
            id: "t1".to_string(),
            name: "Pasta".to_string(),
            duration_secs: 600,
            set_id: Some("s1".to_string()),
            sound: None,
            pinned: false,
            position: None,
        }
    }

    /// The taker's phone after taking `sent` at `at`.
    fn taken(sent: &SentTimer, seen: Option<&Timer>, at: f64) -> Vec<RunChange> {
        let edits = take_edits(sent, seen, at, 120).unwrap();
        record(
            &[],
            "r2",
            edits,
            &Stamp {
                at,
                device: "other".to_string(),
            },
        )
    }

    #[test]
    fn a_taken_timer_rings_when_the_sent_one_does_however_late_it_arrives() {
        let sent = send(&going(4.0 * MINUTE, false), "Sender", "o1".into(), NOW).unwrap();
        let log = taken(&sent, None, NOW + 30_000.0);
        let timer = &running(&log, NOW + 30_000.0)[0];
        assert_eq!(timer.ends_at_ms, NOW + 4.0 * MINUTE);
        assert_eq!(timer.duration_secs, 600);
        assert_eq!(timer.left_ms, 3.5 * MINUTE);
        assert_eq!(timer.name.as_deref(), Some("Pasta"));
    }

    #[test]
    fn a_paused_timer_stays_paused_with_what_it_had_left() {
        let sent = send(&going(4.0 * MINUTE, true), "Sender", "o1".into(), NOW).unwrap();
        let log = taken(&sent, None, NOW + 5.0 * MINUTE);
        let timer = &running(&log, NOW + 20.0 * MINUTE)[0];
        assert!(timer.paused);
        assert_eq!(timer.left_ms, 4.0 * MINUTE);
        assert!(!timer.ringing);
    }

    #[test]
    fn a_timer_that_already_rang_cant_be_taken() {
        let sent = send(&going(MINUTE, false), "Sender", "o1".into(), NOW).unwrap();
        assert_eq!(
            take_edits(&sent, None, NOW + 2.0 * MINUTE, 0)
                .unwrap_err()
                .to_string(),
            "That timer has already finished."
        );
    }

    #[test]
    fn a_ringing_timer_or_a_step_not_started_cant_be_sent() {
        let mut ringing = going(0.0, false);
        ringing.ringing = true;
        assert!(matches!(
            send(&ringing, "Sender", "o1".into(), NOW),
            Err(RunError::Ringing(_))
        ));
        let mut waiting = going(MINUTE, false);
        waiting.starts_at_ms = NOW + MINUTE;
        assert!(matches!(
            send(&waiting, "Sender", "o1".into(), NOW),
            Err(RunError::NotStarted(_))
        ));
    }

    #[test]
    fn a_taken_timer_is_a_run_of_the_saved_timer_only_if_the_taker_can_see_it() {
        let sent = send(&going(4.0 * MINUTE, false), "Sender", "o1".into(), NOW).unwrap();
        let seen = taken(&sent, Some(&pasta()), NOW);
        assert_eq!(running(&seen, NOW)[0].timer_id.as_deref(), Some("t1"));
        let unseen = taken(&sent, None, NOW);
        assert_eq!(running(&unseen, NOW)[0].timer_id, None);
        let mut other = pasta();
        other.id = "t9".to_string();
        let mismatched = taken(&sent, Some(&other), NOW);
        assert_eq!(running(&mismatched, NOW)[0].timer_id, None);
    }

    #[test]
    fn a_sender_clock_far_ahead_still_gives_the_taker_the_time_left() {
        let sent = send(&going(MINUTE, false), "Sender", "o1".into(), NOW).unwrap();
        let log = taken(&sent, None, NOW - 20.0 * MINUTE);
        let timer = &running(&log, NOW - 20.0 * MINUTE)[0];
        assert_eq!(timer.ends_at_ms, NOW + MINUTE);
    }

    #[test]
    fn an_offer_lasts_until_the_timer_would_ring_and_a_paused_one_half_a_day() {
        let counting = send(&going(4.0 * MINUTE, false), "Sender", "o1".into(), NOW).unwrap();
        assert_eq!(offer_lasts_secs(counting.clone(), NOW), 240);
        assert_eq!(offer_lasts_secs(counting, NOW + 10.0 * MINUTE), 1);
        let paused = send(&going(4.0 * MINUTE, true), "Sender", "o1".into(), NOW).unwrap();
        assert_eq!(offer_lasts_secs(paused, NOW), 12 * 60 * 60);
    }

    #[test]
    fn a_sent_timer_arrives_as_it_was_sent() {
        let sent = send(&going(4.0 * MINUTE, true), "Sender", "o1".into(), NOW).unwrap();
        assert_eq!(read(&sent_timer_message(sent.clone())).unwrap(), sent);
    }

    #[test]
    fn a_timer_sent_from_a_newer_ding_asks_for_an_update() {
        let message = br#"{"format":2,"timer":{"whatever":true}}"#;
        assert_eq!(read(message), Err(SentTimerError::TooNew(2)));
        assert!(matches!(
            read(b"not json"),
            Err(SentTimerError::Unreadable(_))
        ));
    }
}
