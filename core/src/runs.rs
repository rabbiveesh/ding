//! Run history: every time a timer runs, as append-only records in the change log, and
//! the rules for a run while it goes (adding time, stopping, ringing).

use std::collections::{BTreeMap, BTreeSet};

use change_graph::{merge, Change, Edit, Record};
use jiff::tz::Offset;
use jiff::Timestamp;
use serde::{Deserialize, Serialize};

use crate::error::UserFacing;

/// A day of the week, on the phone's calendar when a run started.
#[derive(
    uniffi::Enum, Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord,
)]
#[serde(rename_all = "camelCase")]
pub enum Weekday {
    Monday,
    Tuesday,
    Wednesday,
    Thursday,
    Friday,
    Saturday,
    Sunday,
}

impl Weekday {
    /// Every day, Monday first.
    pub fn all() -> Vec<Weekday> {
        vec![
            Weekday::Monday,
            Weekday::Tuesday,
            Weekday::Wednesday,
            Weekday::Thursday,
            Weekday::Friday,
            Weekday::Saturday,
            Weekday::Sunday,
        ]
    }
}

impl From<jiff::civil::Weekday> for Weekday {
    fn from(day: jiff::civil::Weekday) -> Self {
        use jiff::civil::Weekday as Day;
        match day {
            Day::Monday => Weekday::Monday,
            Day::Tuesday => Weekday::Tuesday,
            Day::Wednesday => Weekday::Wednesday,
            Day::Thursday => Weekday::Thursday,
            Day::Friday => Weekday::Friday,
            Day::Saturday => Weekday::Saturday,
            Day::Sunday => Weekday::Sunday,
        }
    }
}

/// How a finished run ended.
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum RunOutcome {
    /// It ran its planned time and rang.
    Finished,
    /// Time was added, and it ran to the new end.
    Extended,
    /// It was stopped before it rang.
    CancelledEarly,
}

/// One run of a timer, as history keeps it.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct Run {
    pub id: String,
    /// The saved timer this was a run of; none for a one-off.
    pub timer_id: Option<String>,
    /// The name it ran under, if it had one.
    pub name: Option<String>,
    pub planned_secs: u32,
    pub started_at_ms: f64,
    /// Minutes since local midnight when it started (0 to 1439).
    pub minute_of_day: u16,
    pub weekday: Weekday,
    pub added_secs: u32,
    /// When it rings (or rang): the planned time plus any time added.
    pub ends_at_ms: f64,
    /// When it was stopped or dismissed; none while it is still going.
    pub ended_at_ms: Option<f64>,
    /// How it ended; none while it is still going.
    pub outcome: Option<RunOutcome>,
    /// In a series, the run it follows: it starts when that one ends.
    pub after: Option<String>,
    /// How long it was paused in all, in milliseconds, not counting a pause still going.
    pub paused_ms: f64,
    /// When the pause it is in now began; none while it counts down.
    pub paused_since_ms: Option<f64>,
}

/// How a run that ends at `ends_at_ms` ended, if it has.
fn outcome(ends_at_ms: f64, ended_at_ms: Option<f64>, added_secs: u32) -> Option<RunOutcome> {
    let ended = ended_at_ms?;
    Some(if ended < ends_at_ms {
        RunOutcome::CancelledEarly
    } else if added_secs > 0 {
        RunOutcome::Extended
    } else {
        RunOutcome::Finished
    })
}

/// A timer that is going now: counting down, or ringing until dismissed.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct RunningTimer {
    pub run_id: String,
    pub timer_id: Option<String>,
    pub name: Option<String>,
    /// Its whole length so far: planned plus added.
    pub duration_secs: u32,
    /// When it started; for one waiting its turn in a series, when it will.
    pub starts_at_ms: f64,
    pub ends_at_ms: f64,
    pub ringing: bool,
    /// Whether it is paused: its time doesn't count down and it never rings while it is.
    pub paused: bool,
    /// How long it has left at the moment asked about; frozen while it is paused.
    pub left_ms: f64,
}

/// One field of a run, set to a value.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum RunEdit {
    TimerId(String),
    Name(String),
    PlannedSecs(u32),
    StartedAt(f64),
    MinuteOfDay(u16),
    Weekday(Weekday),
    AddedSecs(u32),
    EndedAt(f64),
    /// In a series: starts when this run ends.
    After(String),
    /// How long it was paused in all, in milliseconds, before the pause going now (if any).
    PausedMs(f64),
    /// When the pause going now began; none to count down again.
    PausedSince(Option<f64>),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum RunField {
    TimerId,
    Name,
    PlannedSecs,
    StartedAt,
    MinuteOfDay,
    Weekday,
    AddedSecs,
    EndedAt,
    After,
    PausedMs,
    PausedSince,
}

pub type RunChange = Change<RunEdit>;

/// A run part-way through the log; it exists once it has started.
#[derive(Default)]
pub struct RunDraft {
    timer_id: Option<String>,
    name: Option<String>,
    planned_secs: Option<u32>,
    started_at_ms: Option<f64>,
    minute_of_day: Option<u16>,
    weekday: Option<Weekday>,
    added_secs: u32,
    ended_at_ms: Option<f64>,
    after: Option<String>,
    paused_ms: f64,
    paused_since_ms: Option<f64>,
}

impl Record for RunDraft {
    type Edit = RunEdit;
    type Field = RunField;

    fn field(edit: &RunEdit) -> RunField {
        match edit {
            RunEdit::TimerId(_) => RunField::TimerId,
            RunEdit::Name(_) => RunField::Name,
            RunEdit::PlannedSecs(_) => RunField::PlannedSecs,
            RunEdit::StartedAt(_) => RunField::StartedAt,
            RunEdit::MinuteOfDay(_) => RunField::MinuteOfDay,
            RunEdit::Weekday(_) => RunField::Weekday,
            RunEdit::AddedSecs(_) => RunField::AddedSecs,
            RunEdit::EndedAt(_) => RunField::EndedAt,
            RunEdit::After(_) => RunField::After,
            RunEdit::PausedMs(_) => RunField::PausedMs,
            RunEdit::PausedSince(_) => RunField::PausedSince,
        }
    }

    fn apply(&mut self, edit: &RunEdit) {
        match edit {
            RunEdit::TimerId(id) => self.timer_id = Some(id.clone()),
            RunEdit::Name(name) => self.name = Some(name.clone()),
            RunEdit::PlannedSecs(secs) => self.planned_secs = Some(*secs),
            RunEdit::StartedAt(at) => self.started_at_ms = Some(*at),
            RunEdit::MinuteOfDay(minute) => self.minute_of_day = Some(*minute),
            RunEdit::Weekday(day) => self.weekday = Some(*day),
            RunEdit::AddedSecs(secs) => self.added_secs = *secs,
            RunEdit::EndedAt(at) => self.ended_at_ms = Some(*at),
            RunEdit::After(run_id) => self.after = Some(run_id.clone()),
            RunEdit::PausedMs(ms) => self.paused_ms = *ms,
            RunEdit::PausedSince(at) => self.paused_since_ms = *at,
        }
    }
}

impl RunDraft {
    /// The saved timer it is a run of, if any.
    pub fn timer_id(&self) -> Option<&String> {
        self.timer_id.as_ref()
    }

    fn finish(self, id: String) -> Option<Run> {
        let planned_secs = self.planned_secs?;
        let started_at_ms = self.started_at_ms?;
        let ends_at_ms =
            started_at_ms + f64::from(planned_secs + self.added_secs) * 1000.0 + self.paused_ms;
        Some(Run {
            id,
            timer_id: self.timer_id,
            name: self.name,
            planned_secs,
            started_at_ms,
            minute_of_day: self.minute_of_day?,
            weekday: self.weekday?,
            added_secs: self.added_secs,
            ends_at_ms,
            ended_at_ms: self.ended_at_ms,
            outcome: outcome(ends_at_ms, self.ended_at_ms, self.added_secs),
            after: self.after,
            paused_ms: self.paused_ms,
            paused_since_ms: self.paused_since_ms,
        })
    }
}

impl Run {
    /// Whether it ever ran: a step of a series called off before its turn never did.
    pub fn ran(&self) -> bool {
        self.ended_at_ms
            .is_none_or(|ended| ended >= self.started_at_ms)
    }

    /// The run as it stands at `now_ms`: a pause still going counts as lasting until now, so
    /// its end (and that of every step after it) moves on while it is paused.
    fn as_of(mut self, now_ms: f64) -> Run {
        if let (Some(since), None) = (self.paused_since_ms, self.ended_at_ms) {
            self.ends_at_ms += (now_ms - since).max(0.0);
        }
        self
    }
}

/// When a run stops counting: at its end, or earlier if it was stopped early. One stopped
/// before it even started (a step of a series called off) gives way at its start.
fn gives_way_at(run: &Run) -> f64 {
    match run.ended_at_ms {
        Some(ended) if ended < run.ends_at_ms => ended.max(run.started_at_ms),
        _ => run.ends_at_ms,
    }
}

/// Starts each run of a series when the one before it gives way, so time added to a step,
/// or a step stopped early, moves the rest along. The start recorded for a later step is only
/// when it was expected to start.
fn follow_series(runs: &mut [Run]) {
    let index: BTreeMap<String, usize> = runs
        .iter()
        .enumerate()
        .map(|(n, run)| (run.id.clone(), n))
        .collect();
    let mut settled = vec![false; runs.len()];
    for n in 0..runs.len() {
        settle(runs, &index, &mut settled, n, 0);
    }
}

fn settle(
    runs: &mut [Run],
    index: &BTreeMap<String, usize>,
    settled: &mut [bool],
    n: usize,
    depth: usize,
) {
    // A series is a short chain; the depth guard only stops a broken log from looping.
    if settled[n] || depth > runs.len() {
        return;
    }
    settled[n] = true;
    let Some(before) = runs[n].after.as_ref().and_then(|id| index.get(id)).copied() else {
        return;
    };
    settle(runs, index, settled, before, depth + 1);
    let starts = gives_way_at(&runs[before]);
    let run = &mut runs[n];
    let paused_now =
        run.ends_at_ms - run.started_at_ms - f64::from(run.planned_secs + run.added_secs) * 1000.0;
    run.ends_at_ms = starts + f64::from(run.planned_secs + run.added_secs) * 1000.0 + paused_now;
    run.started_at_ms = starts;
    run.outcome = outcome(run.ends_at_ms, run.ended_at_ms, run.added_secs);
}

/// Why a run can't start or change.
#[derive(Debug, thiserror::Error, PartialEq)]
pub enum RunError {
    #[error("a timer needs a length")]
    NoTime,
    #[error("run {0} is not going")]
    NotRunning(String),
    #[error("the clock or time zone is out of range")]
    BadClock,
    #[error("run {0} is ringing")]
    Ringing(String),
    #[error("run {0} hasn't started")]
    NotStarted(String),
}

impl UserFacing for RunError {
    fn user_message(&self) -> String {
        match self {
            RunError::NoTime => "Type how long the timer should run.",
            RunError::NotRunning(_) => "That timer has already stopped.",
            RunError::BadClock => "The phone's clock or time zone looks wrong.",
            RunError::Ringing(_) => "That timer is already ringing.",
            RunError::NotStarted(_) => "That step hasn't started yet.",
        }
        .to_string()
    }
}

/// Every run the log adds up to, newest first. A pause still going is left out of its run's
/// end: that is what was planned so far.
pub fn runs(changes: &[RunChange]) -> Vec<Run> {
    runs_with(changes, |run| run)
}

/// Every run as it stands at `now_ms`, newest first: a pause going now lasts until now.
pub fn runs_as_of(changes: &[RunChange], now_ms: f64) -> Vec<Run> {
    runs_with(changes, |run| run.as_of(now_ms))
}

fn runs_with(changes: &[RunChange], adjust: impl Fn(Run) -> Run) -> Vec<Run> {
    let mut runs: Vec<Run> = merge::<RunDraft>(changes)
        .into_iter()
        .filter(|merged| !merged.deleted)
        .filter_map(|merged| merged.record.finish(merged.id))
        .map(adjust)
        .collect();
    follow_series(&mut runs);
    runs.sort_by(|a, b| {
        b.started_at_ms
            .total_cmp(&a.started_at_ms)
            .then_with(|| a.id.cmp(&b.id))
    });
    runs
}

/// The runs still going at `now_ms`, soonest to ring first.
pub fn running(changes: &[RunChange], now_ms: f64) -> Vec<RunningTimer> {
    going_at(changes, now_ms, |run| run.started_at_ms <= now_ms)
}

/// The steps of a series waiting their turn at `now_ms`, first to start first.
pub fn waiting(changes: &[RunChange], now_ms: f64) -> Vec<RunningTimer> {
    going_at(changes, now_ms, |run| run.started_at_ms > now_ms)
}

fn going_at(changes: &[RunChange], now_ms: f64, which: impl Fn(&Run) -> bool) -> Vec<RunningTimer> {
    let mut going: Vec<RunningTimer> = runs_as_of(changes, now_ms)
        .into_iter()
        .filter(|run| run.ended_at_ms.is_none() && which(run))
        .map(|run| RunningTimer {
            paused: run.paused_since_ms.is_some(),
            left_ms: (run.ends_at_ms - now_ms.max(run.started_at_ms)).max(0.0),
            ringing: run.ends_at_ms <= now_ms && run.paused_since_ms.is_none(),
            starts_at_ms: run.started_at_ms,
            ends_at_ms: run.ends_at_ms,
            duration_secs: run.planned_secs + run.added_secs,
            run_id: run.id,
            timer_id: run.timer_id,
            name: run.name,
        })
        .collect();
    going.sort_by(|a, b| {
        a.ends_at_ms
            .total_cmp(&b.ends_at_ms)
            .then_with(|| a.run_id.cmp(&b.run_id))
    });
    going
}

/// The next moment after `now_ms` at which one of the `running` timers rings, if any.
pub fn next_ring_ms(running: &[RunningTimer], now_ms: f64) -> Option<f64> {
    running
        .iter()
        .filter(|timer| !timer.paused)
        .map(|timer| timer.ends_at_ms)
        .find(|&ends| ends > now_ms)
}

/// The runs started on `device`. Only they run and ring there: runs synced from other
/// devices are history, never timers going on this phone.
pub fn started_on(changes: &[RunChange], device: &str) -> BTreeSet<String> {
    changes
        .iter()
        .filter(|c| c.device == device && matches!(c.edit, Edit::Set(RunEdit::StartedAt(_))))
        .map(|c| c.record_id.clone())
        .collect()
}

/// What a run is to be started with.
pub struct Start {
    pub timer_id: Option<String>,
    /// In a series, the run this one follows.
    pub after: Option<String>,
    pub name: Option<String>,
    pub duration_secs: u32,
    pub at_ms: f64,
    /// The phone's offset from UTC at `at_ms`, in minutes.
    pub utc_offset_mins: i32,
}

/// The edits that start a run.
pub fn start_edits(start: &Start) -> Result<Vec<Edit<RunEdit>>, RunError> {
    if start.duration_secs == 0 {
        return Err(RunError::NoTime);
    }
    let offset = Offset::from_seconds(start.utc_offset_mins.saturating_mul(60))
        .map_err(|_| RunError::BadClock)?;
    let local = offset.to_datetime(
        Timestamp::from_millisecond(start.at_ms as i64).map_err(|_| RunError::BadClock)?,
    );
    let minute_of_day = (i16::from(local.hour()) * 60 + i16::from(local.minute())) as u16;
    let mut edits = vec![
        RunEdit::PlannedSecs(start.duration_secs),
        RunEdit::StartedAt(start.at_ms),
        RunEdit::MinuteOfDay(minute_of_day),
        RunEdit::Weekday(local.weekday().into()),
    ];
    edits.extend(start.timer_id.clone().map(RunEdit::TimerId));
    edits.extend(start.after.clone().map(RunEdit::After));
    edits.extend(
        start
            .name
            .as_deref()
            .map(str::trim)
            .filter(|name| !name.is_empty())
            .map(|name| RunEdit::Name(name.to_string())),
    );
    Ok(edits.into_iter().map(Edit::Set).collect())
}

/// The run `run_id`, if it is still going.
fn going(changes: &[RunChange], run_id: &str) -> Result<Run, RunError> {
    runs(changes)
        .into_iter()
        .find(|run| run.id == run_id && run.ended_at_ms.is_none())
        .ok_or_else(|| RunError::NotRunning(run_id.to_string()))
}

/// The edit that adds `secs` to a running timer. One that is already ringing rings again
/// `secs` from now, rather than from when it first rang.
pub fn add_time_edit(
    changes: &[RunChange],
    run_id: &str,
    secs: u32,
    now_ms: f64,
) -> Result<Edit<RunEdit>, RunError> {
    going(changes, run_id)?;
    let run = runs_as_of(changes, now_ms)
        .into_iter()
        .find(|run| run.id == run_id)
        .ok_or_else(|| RunError::NotRunning(run_id.to_string()))?;
    let overdue_secs = ((now_ms - run.ends_at_ms) / 1000.0).ceil().max(0.0) as u32;
    Ok(Edit::Set(RunEdit::AddedSecs(
        run.added_secs + overdue_secs + secs,
    )))
}

/// The edits that pause a running timer at `now_ms`: its time stops counting until it is
/// resumed. Pausing one already paused changes nothing; one ringing, or a step of a series
/// still waiting its turn, can't be paused.
pub fn pause_edits(
    changes: &[RunChange],
    run_id: &str,
    now_ms: f64,
) -> Result<Vec<Edit<RunEdit>>, RunError> {
    going(changes, run_id)?;
    let run = runs_as_of(changes, now_ms)
        .into_iter()
        .find(|run| run.id == run_id)
        .ok_or_else(|| RunError::NotRunning(run_id.to_string()))?;
    if run.paused_since_ms.is_some() {
        return Ok(Vec::new());
    }
    if run.started_at_ms > now_ms {
        return Err(RunError::NotStarted(run_id.to_string()));
    }
    if run.ends_at_ms <= now_ms {
        return Err(RunError::Ringing(run_id.to_string()));
    }
    Ok(vec![Edit::Set(RunEdit::PausedSince(Some(now_ms)))])
}

/// The edits that resume a paused timer at `now_ms`: it carries on from what it had left.
/// Resuming one that isn't paused changes nothing.
pub fn resume_edits(
    changes: &[RunChange],
    run_id: &str,
    now_ms: f64,
) -> Result<Vec<Edit<RunEdit>>, RunError> {
    let run = going(changes, run_id)?;
    let Some(since) = run.paused_since_ms else {
        return Ok(Vec::new());
    };
    Ok(vec![
        Edit::Set(RunEdit::PausedMs(run.paused_ms + (now_ms - since).max(0.0))),
        Edit::Set(RunEdit::PausedSince(None)),
    ])
}

/// The edit that stops a running timer, or dismisses a ringing one.
pub fn stop_edit(
    changes: &[RunChange],
    run_id: &str,
    now_ms: f64,
) -> Result<Edit<RunEdit>, RunError> {
    going(changes, run_id)?;
    Ok(Edit::Set(RunEdit::EndedAt(now_ms)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use change_graph::{record, Stamp};

    const MINUTE: f64 = 60_000.0;
    /// Wednesday 2026-12-09, 07:30 UTC.
    const WEDNESDAY_0730_UTC: f64 = 1_796_801_400_000.0;

    /// Each save gets its own stamp, as `Log::save` makes sure of.
    fn stamp(log: &[RunChange]) -> Stamp {
        Stamp {
            at: log.len() as f64,
            device: "phone".to_string(),
        }
    }

    fn start(log: &mut Vec<RunChange>, id: &str, secs: u32, at: f64) {
        let edits = start_edits(&Start {
            timer_id: None,
            after: None,
            name: None,
            duration_secs: secs,
            at_ms: at,
            utc_offset_mins: 0,
        })
        .unwrap();
        let new = record(log, id, edits, &stamp(log));
        log.extend(new);
    }

    fn apply(log: &mut Vec<RunChange>, id: &str, edit: Edit<RunEdit>) {
        let new = record(log, id, vec![edit], &stamp(log));
        log.extend(new);
    }

    #[test]
    fn a_started_timer_counts_down_to_its_end() {
        let mut log = vec![];
        start(&mut log, "r1", 300, 0.0);
        let going = running(&log, MINUTE);
        assert_eq!(going.len(), 1);
        assert_eq!(going[0].ends_at_ms, 5.0 * MINUTE);
        assert!(!going[0].ringing);
    }

    #[test]
    fn a_timer_rings_once_its_time_is_up_and_keeps_ringing_until_dismissed() {
        let mut log = vec![];
        start(&mut log, "r1", 60, 0.0);
        assert!(running(&log, MINUTE)[0].ringing);
        assert!(running(&log, 60.0 * MINUTE)[0].ringing);
        let dismiss = stop_edit(&log, "r1", 61.0 * MINUTE).unwrap();
        apply(&mut log, "r1", dismiss);
        assert!(running(&log, 62.0 * MINUTE).is_empty());
        assert_eq!(runs(&log)[0].outcome, Some(RunOutcome::Finished));
    }

    #[test]
    fn several_timers_run_at_once_soonest_first() {
        let mut log = vec![];
        start(&mut log, "long", 600, 0.0);
        start(&mut log, "short", 60, 0.0);
        let ids: Vec<String> = running(&log, 0.0).into_iter().map(|t| t.run_id).collect();
        assert_eq!(ids, vec!["short", "long"]);
    }

    #[test]
    fn adding_a_minute_moves_the_end_a_minute_later() {
        let mut log = vec![];
        start(&mut log, "r1", 300, 0.0);
        let add = add_time_edit(&log, "r1", 60, MINUTE).unwrap();
        apply(&mut log, "r1", add);
        assert_eq!(running(&log, MINUTE)[0].ends_at_ms, 6.0 * MINUTE);
        assert_eq!(running(&log, MINUTE)[0].duration_secs, 360);
    }

    #[test]
    fn adding_a_minute_to_a_ringing_timer_rings_again_a_minute_from_now() {
        let mut log = vec![];
        start(&mut log, "r1", 60, 0.0);
        let add = add_time_edit(&log, "r1", 60, 3.0 * MINUTE).unwrap();
        apply(&mut log, "r1", add);
        let timer = &running(&log, 3.0 * MINUTE)[0];
        assert!(!timer.ringing);
        assert_eq!(timer.ends_at_ms, 4.0 * MINUTE);
    }

    #[test]
    fn a_timer_given_more_time_and_run_to_the_end_counts_as_extended() {
        let mut log = vec![];
        start(&mut log, "r1", 60, 0.0);
        let add = add_time_edit(&log, "r1", 60, 0.0).unwrap();
        apply(&mut log, "r1", add);
        let dismiss = stop_edit(&log, "r1", 2.0 * MINUTE).unwrap();
        apply(&mut log, "r1", dismiss);
        let run = &runs(&log)[0];
        assert_eq!(run.outcome, Some(RunOutcome::Extended));
        assert_eq!(run.added_secs, 60);
    }

    #[test]
    fn stopping_a_timer_before_it_rings_counts_as_cancelled_early() {
        let mut log = vec![];
        start(&mut log, "r1", 300, 0.0);
        let stop = stop_edit(&log, "r1", MINUTE).unwrap();
        apply(&mut log, "r1", stop);
        assert!(running(&log, MINUTE).is_empty());
        assert_eq!(runs(&log)[0].outcome, Some(RunOutcome::CancelledEarly));
    }

    #[test]
    fn a_stopped_timer_cant_be_stopped_or_extended_again() {
        let mut log = vec![];
        start(&mut log, "r1", 300, 0.0);
        let stop = stop_edit(&log, "r1", MINUTE).unwrap();
        apply(&mut log, "r1", stop);
        let expected = Err(RunError::NotRunning("r1".to_string()));
        assert_eq!(stop_edit(&log, "r1", MINUTE), expected);
        assert_eq!(add_time_edit(&log, "r1", 60, MINUTE), expected);
    }

    #[test]
    fn a_timer_with_no_length_doesnt_start() {
        let start = Start {
            after: None,
            timer_id: None,
            name: None,
            duration_secs: 0,
            at_ms: 0.0,
            utc_offset_mins: 0,
        };
        assert_eq!(start_edits(&start), Err(RunError::NoTime));
    }

    #[test]
    fn history_keeps_the_local_time_of_day_and_weekday_a_run_started() {
        let mut log = vec![];
        // 07:30 UTC is 23:30 the evening before in UTC-8.
        let edits = start_edits(&Start {
            after: None,
            timer_id: Some("t1".to_string()),
            name: Some(" Eggs ".to_string()),
            duration_secs: 420,
            at_ms: WEDNESDAY_0730_UTC,
            utc_offset_mins: -8 * 60,
        })
        .unwrap();
        let new = record(&log, "r1", edits, &stamp(&log));
        log.extend(new);
        let run = &runs(&log)[0];
        assert_eq!(run.weekday, Weekday::Tuesday);
        assert_eq!(run.minute_of_day, 23 * 60 + 30);
        assert_eq!(run.name.as_deref(), Some("Eggs"));
        assert_eq!(run.timer_id.as_deref(), Some("t1"));
        assert_eq!(run.outcome, None);
    }

    #[test]
    fn the_next_ring_is_the_soonest_timer_not_already_ringing() {
        let mut log = vec![];
        start(&mut log, "short", 60, 0.0);
        start(&mut log, "long", 600, 0.0);
        let at = |now| next_ring_ms(&running(&log, now), now);
        assert_eq!(at(0.0), Some(MINUTE));
        assert_eq!(at(2.0 * MINUTE), Some(10.0 * MINUTE));
        assert_eq!(at(11.0 * MINUTE), None);
    }
}
