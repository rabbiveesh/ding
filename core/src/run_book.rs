//! This device's runs: the timers going now and the history of every run, kept in their
//! own change log through the app's storage.

use std::sync::Arc;

use crate::error::DingError;
use crate::log::{edits_of, Log};
use crate::runs::{
    add_time_edit, next_ring_ms, pause_edits, resume_edits, running, runs, start_edits, started_on,
    stop_edit, waiting, Run, RunChange, RunEdit, RunError, RunningTimer, Start,
};
use crate::sent_timers::{send, take_edits, SentTimer};
use crate::store::ChangeStore;
use crate::stored::RUNS;
use crate::timers::Timer;
use crate::widget::{quick_starts, timers_widget, TimersWidget, WidgetRules};

/// This device's run history, and the timers going now.
#[derive(uniffi::Object)]
pub struct RunBook {
    log: Log<RunEdit>,
}

#[uniffi::export]
impl RunBook {
    /// Reads the stored run history. `device` names this device in every change it records.
    #[uniffi::constructor]
    pub fn open(store: Arc<dyn ChangeStore>, device: String) -> Result<Arc<Self>, DingError> {
        Ok(Arc::new(RunBook {
            log: Log::open(store, RUNS, device)?,
        }))
    }

    /// How many stored saves of run history this app couldn't read.
    pub fn unreadable_saves(&self) -> u32 {
        self.log.unreadable()
    }

    /// Takes in saves that arrived in storage from elsewhere (through sync).
    pub fn reload(&self) -> Result<(), DingError> {
        self.log.reload()
    }

    /// Starts a one-off timer right away, optionally named. Times are the device clock in
    /// milliseconds since the epoch; `utc_offset_mins` is the phone's time zone offset then.
    pub fn start_one_off(
        &self,
        name: Option<String>,
        duration_secs: u32,
        at_ms: f64,
        utc_offset_mins: i32,
    ) -> Result<RunningTimer, DingError> {
        self.start(Start {
            timer_id: None,
            after: None,
            name,
            duration_secs,
            at_ms,
            utc_offset_mins,
        })
    }

    /// Starts a run of a saved timer right away.
    pub fn start_timer(
        &self,
        timer: Timer,
        at_ms: f64,
        utc_offset_mins: i32,
    ) -> Result<RunningTimer, DingError> {
        self.start(Start {
            timer_id: Some(timer.id),
            after: None,
            name: Some(timer.name),
            duration_secs: timer.duration_secs,
            at_ms,
            utc_offset_mins,
        })
    }

    /// Runs `timers` as a series: the first right away, each of the rest when the one before
    /// it ends (or is stopped early). Adding time to a step moves the rest along.
    pub fn start_series(
        &self,
        timers: Vec<Timer>,
        at_ms: f64,
        utc_offset_mins: i32,
    ) -> Result<(), DingError> {
        let mut expected_start = at_ms;
        let mut before: Option<String> = None;
        let mut edits = Vec::new();
        for timer in timers {
            let id = uuid::Uuid::new_v4().to_string();
            let duration_secs = timer.duration_secs;
            edits.extend(edits_of(
                &id,
                start_edits(&Start {
                    timer_id: Some(timer.id),
                    after: before.replace(id.clone()),
                    name: Some(timer.name),
                    duration_secs,
                    at_ms: expected_start,
                    utc_offset_mins,
                })?,
            ));
            expected_start += f64::from(duration_secs) * 1000.0;
        }
        self.log.save(at_ms, |_| Ok((edits, ())))
    }

    /// The steps of series waiting their turn at `now_ms`, first to start first.
    pub fn waiting(&self, now_ms: f64) -> Vec<RunningTimer> {
        self.log.read(|changes| {
            let here = started_on(changes, self.log.device());
            waiting(changes, now_ms)
                .into_iter()
                .filter(|timer| here.contains(&timer.run_id))
                .collect()
        })
    }

    /// The timers going at `now_ms`, soonest to ring first; those whose time is up are
    /// ringing until dismissed.
    pub fn running(&self, now_ms: f64) -> Vec<RunningTimer> {
        self.log.read(|changes| {
            let here = started_on(changes, self.log.device());
            running(changes, now_ms)
                .into_iter()
                .filter(|timer| here.contains(&timer.run_id))
                .collect()
        })
    }

    /// When the next running timer rings, after `now_ms`; none if none will.
    pub fn next_ring_ms(&self, now_ms: f64) -> Option<f64> {
        next_ring_ms(&self.running(now_ms), now_ms)
    }

    /// Adds time to a running timer (a ringing one rings again that long from now).
    pub fn add_time(
        &self,
        run_id: String,
        secs: u32,
        now_ms: f64,
    ) -> Result<RunningTimer, DingError> {
        self.log.save(now_ms, |changes| {
            self.started_here(changes, &run_id)?;
            Ok((
                edits_of(&run_id, [add_time_edit(changes, &run_id, secs, now_ms)?]),
                (),
            ))
        })?;
        self.running_one(&run_id, now_ms)
    }

    /// Pauses a running timer: its time stops counting, and it doesn't ring, until resumed.
    pub fn pause(&self, run_id: String, now_ms: f64) -> Result<RunningTimer, DingError> {
        self.log.save(now_ms, |changes| {
            self.started_here(changes, &run_id)?;
            Ok((
                edits_of(&run_id, pause_edits(changes, &run_id, now_ms)?),
                (),
            ))
        })?;
        self.running_one(&run_id, now_ms)
    }

    /// Resumes a paused timer: it carries on from what it had left.
    pub fn resume(&self, run_id: String, now_ms: f64) -> Result<RunningTimer, DingError> {
        self.log.save(now_ms, |changes| {
            self.started_here(changes, &run_id)?;
            Ok((
                edits_of(&run_id, resume_edits(changes, &run_id, now_ms)?),
                (),
            ))
        })?;
        self.running_one(&run_id, now_ms)
    }

    /// Stops a running timer, or dismisses a ringing one.
    pub fn stop(&self, run_id: String, now_ms: f64) -> Result<(), DingError> {
        self.log.save(now_ms, |changes| {
            self.started_here(changes, &run_id)?;
            Ok((
                edits_of(&run_id, [stop_edit(changes, &run_id, now_ms)?]),
                (),
            ))
        })
    }

    /// The durations to offer as one tap at `now_ms`: those run most often lately, in seconds,
    /// shortest first, topped up with common ones.
    pub fn quick_starts(&self, now_ms: f64) -> Vec<u32> {
        quick_starts(&self.history(), &WidgetRules::default(), now_ms)
    }

    /// What the timers widget shows at `now_ms`, given the saved timers.
    pub fn timers_widget(&self, saved: Vec<Timer>, now_ms: f64) -> TimersWidget {
        timers_widget(
            &saved,
            &self.history(),
            self.running(now_ms),
            &WidgetRules::default(),
            now_ms,
        )
    }

    /// The offer of the running timer `run_id` to the household, sent by `from` at `now_ms`.
    /// Only a timer counting down or paused, started on this phone, can be sent.
    pub fn send(&self, run_id: String, from: String, now_ms: f64) -> Result<SentTimer, DingError> {
        let timer = self.running_one(&run_id, now_ms)?;
        Ok(send(
            &timer,
            &from,
            uuid::Uuid::new_v4().to_string(),
            now_ms,
        )?)
    }

    /// Takes a timer sent by the household at `now_ms`: it carries on here as a run of this
    /// phone's own, ringing when the sent one does (or paused with what it had left).
    /// `seen` is the saved timer it is a run of, if this phone can see it.
    pub fn take(
        &self,
        sent: SentTimer,
        seen: Option<Timer>,
        now_ms: f64,
        utc_offset_mins: i32,
    ) -> Result<RunningTimer, DingError> {
        let id = uuid::Uuid::new_v4().to_string();
        let edits = take_edits(&sent, seen.as_ref(), now_ms, utc_offset_mins)?;
        self.log.save(now_ms, |_| Ok((edits_of(&id, edits), ())))?;
        self.running_one(&id, now_ms)
    }

    /// Every run, newest first.
    pub fn history(&self) -> Vec<Run> {
        self.log.read(runs)
    }
}

impl RunBook {
    fn start(&self, start: Start) -> Result<RunningTimer, DingError> {
        let id = uuid::Uuid::new_v4().to_string();
        self.log.save(start.at_ms, |_| {
            Ok((edits_of(&id, start_edits(&start)?), ()))
        })?;
        self.running_one(&id, start.at_ms)
    }

    fn running_one(&self, run_id: &str, now_ms: f64) -> Result<RunningTimer, DingError> {
        self.running(now_ms)
            .into_iter()
            .find(|timer| timer.run_id == run_id)
            .ok_or_else(|| RunError::NotRunning(run_id.to_string()).into())
    }
}

impl RunBook {
    /// Only the phone that started a run changes it, so a run's changes never compete
    /// (the same field changed on two phones at once can't happen to runs).
    fn started_here(&self, changes: &[RunChange], run_id: &str) -> Result<(), RunError> {
        if started_on(changes, self.log.device()).contains(run_id) {
            Ok(())
        } else {
            Err(RunError::NotRunning(run_id.to_string()))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::runs::RunOutcome;
    use crate::store::memory::{BrokenStore, MemoryStore};

    const MINUTE: f64 = 60_000.0;

    fn eggs() -> Timer {
        Timer {
            id: "t1".to_string(),
            name: "Eggs".to_string(),
            duration_secs: 420,
            set_id: None,
            sound: None,
            pinned: false,
            position: None,
        }
    }

    fn step(id: &str, mins: u32) -> Timer {
        Timer {
            id: id.to_string(),
            name: id.to_string(),
            duration_secs: mins * 60,
            set_id: Some("bread".to_string()),
            sound: None,
            pinned: false,
            position: None,
        }
    }

    fn names(timers: Vec<RunningTimer>) -> Vec<String> {
        timers.into_iter().filter_map(|t| t.name).collect()
    }

    fn series() -> RunBook {
        let book = RunBook::open(Arc::new(MemoryStore::default()), "phone".to_string()).unwrap();
        book.start_series(
            vec![step("Mix", 10), step("Rise", 45), step("Bake", 30)],
            0.0,
            0,
        )
        .unwrap();
        Arc::into_inner(book).unwrap()
    }

    #[test]
    fn a_timer_sent_to_the_household_carries_on_on_the_other_phone() {
        let here = RunBook::open(Arc::new(MemoryStore::default()), "phone".to_string()).unwrap();
        let there = RunBook::open(Arc::new(MemoryStore::default()), "other".to_string()).unwrap();
        let eggs_run = here.start_timer(eggs(), 0.0, 0).unwrap();
        let sent = here
            .send(eggs_run.run_id.clone(), "Sender".to_string(), 2.0 * MINUTE)
            .unwrap();
        let message = crate::sent_timer_message(sent);
        let arrived = crate::read_sent_timer(message).unwrap();
        let taken = there.take(arrived, Some(eggs()), 3.0 * MINUTE, 0).unwrap();
        assert_eq!(taken.ends_at_ms, 7.0 * MINUTE);
        assert_eq!(taken.timer_id.as_deref(), Some("t1"));
        // Each phone's run is its own from then on.
        there.stop(taken.run_id.clone(), 4.0 * MINUTE).unwrap();
        assert!(there.running(4.0 * MINUTE).is_empty());
        assert_eq!(here.running(4.0 * MINUTE).len(), 1);
    }

    #[test]
    fn only_a_timer_going_on_this_phone_can_be_sent() {
        let here = RunBook::open(Arc::new(MemoryStore::default()), "phone".to_string()).unwrap();
        let run = here.start_timer(eggs(), 0.0, 0).unwrap();
        here.stop(run.run_id.clone(), MINUTE).unwrap();
        assert!(here
            .send(run.run_id, "Sender".to_string(), 2.0 * MINUTE)
            .is_err());
    }

    #[test]
    fn running_a_set_in_order_starts_the_first_step_and_queues_the_rest() {
        let book = series();
        assert_eq!(names(book.running(MINUTE)), ["Mix"]);
        assert_eq!(names(book.waiting(MINUTE)), ["Rise", "Bake"]);
        assert_eq!(book.waiting(MINUTE)[0].starts_at_ms, 10.0 * MINUTE);
        assert_eq!(book.next_ring_ms(0.0), Some(10.0 * MINUTE));
    }

    #[test]
    fn when_a_step_rings_the_next_one_is_already_counting_down() {
        let book = series();
        let at = 11.0 * MINUTE;
        let going = book.running(at);
        assert_eq!(names(going.clone()), ["Mix", "Rise"]);
        assert!(going[0].ringing);
        assert_eq!(going[1].ends_at_ms, 55.0 * MINUTE);
        assert_eq!(book.next_ring_ms(at), Some(55.0 * MINUTE));
    }

    #[test]
    fn stopping_a_step_early_starts_the_next_one_right_away() {
        let book = series();
        let mix = book.running(MINUTE).remove(0);
        book.stop(mix.run_id, 4.0 * MINUTE).unwrap();
        let going = book.running(4.0 * MINUTE);
        assert_eq!(names(going.clone()), ["Rise"]);
        assert_eq!(going[0].ends_at_ms, 49.0 * MINUTE);
    }

    #[test]
    fn adding_time_to_a_step_moves_the_rest_along() {
        let book = series();
        let mix = book.running(MINUTE).remove(0);
        book.add_time(mix.run_id, 60, 2.0 * MINUTE).unwrap();
        assert_eq!(book.waiting(2.0 * MINUTE)[0].starts_at_ms, 11.0 * MINUTE);
        assert_eq!(book.waiting(2.0 * MINUTE)[1].ends_at_ms, 86.0 * MINUTE);
    }

    #[test]
    fn calling_off_the_rest_of_a_series_leaves_only_the_step_going_now() {
        let book = series();
        for step in book.waiting(MINUTE) {
            book.stop(step.run_id, 2.0 * MINUTE).unwrap();
        }
        assert_eq!(names(book.running(30.0 * MINUTE)), ["Mix"]);
        assert!(book.waiting(30.0 * MINUTE).is_empty());
    }

    #[test]
    fn a_series_is_still_queued_after_the_app_restarts() {
        let store = Arc::new(MemoryStore::default());
        let book = RunBook::open(store.clone(), "phone".to_string()).unwrap();
        book.start_series(vec![step("Mix", 10), step("Rise", 45)], 0.0, 0)
            .unwrap();
        let reopened = RunBook::open(store, "phone".to_string()).unwrap();
        assert_eq!(names(reopened.waiting(MINUTE)), ["Rise"]);
    }

    #[test]
    fn a_running_timer_is_still_running_after_the_app_restarts() {
        let store = Arc::new(MemoryStore::default());
        let book = RunBook::open(store.clone(), "phone".to_string()).unwrap();
        let started = book.start_timer(eggs(), 0.0, 0).unwrap();

        let reopened = RunBook::open(store, "phone".to_string()).unwrap();
        assert_eq!(reopened.running(0.0), vec![started]);
    }

    #[test]
    fn a_timer_running_on_another_phone_is_history_here_and_never_rings_here() {
        let store = Arc::new(MemoryStore::default());
        let other = RunBook::open(store.clone(), "other".to_string()).unwrap();
        other.start_timer(eggs(), 0.0, 0).unwrap();

        let here = RunBook::open(store, "phone".to_string()).unwrap();
        assert!(here.running(MINUTE).is_empty());
        assert_eq!(here.next_ring_ms(0.0), None);
        assert_eq!(here.history().len(), 1);
    }

    #[test]
    fn a_timer_running_on_another_phone_cant_be_stopped_or_extended_here() {
        let store = Arc::new(MemoryStore::default());
        let other = RunBook::open(store.clone(), "other".to_string()).unwrap();
        let run = other.start_timer(eggs(), 0.0, 0).unwrap();

        let here = RunBook::open(store, "phone".to_string()).unwrap();
        assert!(here.stop(run.run_id.clone(), MINUTE).is_err());
        assert!(here.add_time(run.run_id, 60, MINUTE).is_err());
        assert_eq!(here.history()[0].ended_at_ms, None);
    }

    #[test]
    fn starting_a_saved_timer_runs_it_under_its_name_for_its_length() {
        let book = RunBook::open(Arc::new(MemoryStore::default()), "phone".to_string()).unwrap();
        let started = book.start_timer(eggs(), 0.0, 0).unwrap();
        assert_eq!(started.name.as_deref(), Some("Eggs"));
        assert_eq!(started.timer_id.as_deref(), Some("t1"));
        assert_eq!(started.ends_at_ms, 7.0 * MINUTE);
    }

    #[test]
    fn a_one_off_with_a_blank_name_has_no_name() {
        let book = RunBook::open(Arc::new(MemoryStore::default()), "phone".to_string()).unwrap();
        let started = book
            .start_one_off(Some("  ".to_string()), 300, 0.0, 0)
            .unwrap();
        assert_eq!(started.name, None);
        assert_eq!(started.timer_id, None);
    }

    #[test]
    fn every_run_is_kept_in_history_with_how_it_ended() {
        let store = Arc::new(MemoryStore::default());
        let book = RunBook::open(store.clone(), "phone".to_string()).unwrap();
        let cancelled = book.start_one_off(None, 300, 0.0, 0).unwrap();
        book.stop(cancelled.run_id, MINUTE).unwrap();
        let extended = book.start_timer(eggs(), 2.0 * MINUTE, 0).unwrap();
        book.add_time(extended.run_id.clone(), 60, 3.0 * MINUTE)
            .unwrap();
        book.stop(extended.run_id, 20.0 * MINUTE).unwrap();

        let history = RunBook::open(store, "phone".to_string()).unwrap().history();
        let outcomes: Vec<Option<RunOutcome>> =
            history.into_iter().map(|run| run.outcome).collect();
        assert_eq!(
            outcomes,
            vec![Some(RunOutcome::Extended), Some(RunOutcome::CancelledEarly)]
        );
    }

    #[test]
    fn a_timer_that_fails_to_save_does_not_start() {
        let book = RunBook::open(Arc::new(BrokenStore), "phone".to_string()).unwrap();
        let error = book.start_one_off(None, 300, 0.0, 0).unwrap_err();
        assert_eq!(
            error.to_string(),
            "Couldn't save on this phone. Please try again."
        );
        assert!(book.running(0.0).is_empty());
    }

    #[test]
    fn stopping_a_timer_twice_says_it_has_already_stopped() {
        let book = RunBook::open(Arc::new(MemoryStore::default()), "phone".to_string()).unwrap();
        let started = book.start_one_off(None, 300, 0.0, 0).unwrap();
        book.stop(started.run_id.clone(), MINUTE).unwrap();
        let error = book.stop(started.run_id, MINUTE).unwrap_err();
        assert_eq!(error.to_string(), "That timer has already stopped.");
    }

    #[test]
    fn two_timers_started_in_the_same_millisecond_both_run() {
        let store = Arc::new(MemoryStore::default());
        let book = RunBook::open(store.clone(), "phone".to_string()).unwrap();
        book.start_one_off(None, 60, 0.0, 0).unwrap();
        book.start_one_off(None, 120, 0.0, 0).unwrap();
        let reopened = RunBook::open(store, "phone".to_string()).unwrap();
        assert_eq!(reopened.running(0.0).len(), 2);
    }

    #[test]
    fn runs_and_saved_timers_are_kept_apart_in_storage() {
        let store = Arc::new(MemoryStore::default());
        let book = RunBook::open(store.clone(), "phone".to_string()).unwrap();
        book.start_timer(eggs(), 0.0, 0).unwrap();
        let timers = crate::TimerBook::alone(store, "phone");
        assert!(timers.timers().is_empty());
        assert_eq!(timers.unreadable_saves(), 0);
    }

    fn book() -> Arc<RunBook> {
        RunBook::open(Arc::new(MemoryStore::default()), "phone".to_string()).unwrap()
    }

    #[test]
    fn a_paused_timer_keeps_what_it_had_left_and_never_rings_while_paused() {
        let runs = book();
        let eggs = runs
            .start_one_off(Some("Eggs".to_string()), 600, 0.0, 0)
            .unwrap();
        // Paused after 4 minutes, with 6 left.
        let paused = runs.pause(eggs.run_id.clone(), 4.0 * MINUTE).unwrap();
        assert!(paused.paused);
        assert_eq!(paused.left_ms, 6.0 * MINUTE);
        // An hour later it still has 6 minutes, isn't ringing, and nothing is due to ring.
        let later = runs.running(64.0 * MINUTE).remove(0);
        assert!(later.paused && !later.ringing);
        assert_eq!(later.left_ms, 6.0 * MINUTE);
        assert_eq!(runs.next_ring_ms(64.0 * MINUTE), None);

        let resumed = runs.resume(eggs.run_id, 64.0 * MINUTE).unwrap();
        assert!(!resumed.paused);
        assert_eq!(resumed.ends_at_ms, 70.0 * MINUTE);
        assert_eq!(runs.next_ring_ms(64.0 * MINUTE), Some(70.0 * MINUTE));
        assert!(runs.running(70.0 * MINUTE)[0].ringing);
    }

    #[test]
    fn run_history_keeps_how_long_a_timer_was_paused() {
        let runs = book();
        let tea = runs.start_one_off(None, 180, 0.0, 0).unwrap();
        runs.pause(tea.run_id.clone(), MINUTE).unwrap();
        runs.resume(tea.run_id.clone(), 3.0 * MINUTE).unwrap();
        runs.stop(tea.run_id, 5.0 * MINUTE).unwrap();
        let run = runs.history().remove(0);
        assert_eq!(run.paused_ms, 2.0 * MINUTE);
        assert_eq!(run.ends_at_ms, 5.0 * MINUTE);
        assert_eq!(run.outcome, Some(RunOutcome::Finished));
    }

    #[test]
    fn the_steps_after_a_paused_step_wait_for_it() {
        let runs = book();
        let mix = Timer {
            id: "mix".to_string(),
            name: "Mix".to_string(),
            duration_secs: 600,
            set_id: None,
            sound: None,
            pinned: false,
            position: None,
        };
        let rise = Timer {
            id: "rise".to_string(),
            name: "Rise".to_string(),
            ..mix.clone()
        };
        runs.start_series(vec![mix, rise], 0.0, 0).unwrap();
        let first = runs.running(0.0).remove(0);
        runs.pause(first.run_id.clone(), 5.0 * MINUTE).unwrap();
        // Long after Mix would have ended, Rise still waits; it starts 5 minutes after resuming.
        assert_eq!(runs.waiting(30.0 * MINUTE).len(), 1);
        assert_eq!(runs.waiting(30.0 * MINUTE)[0].starts_at_ms, 35.0 * MINUTE);
        runs.resume(first.run_id, 30.0 * MINUTE).unwrap();
        assert_eq!(runs.waiting(31.0 * MINUTE)[0].starts_at_ms, 35.0 * MINUTE);
        // Mix rang at 35 and rings until dismissed; Rise is counting down.
        let going = runs.running(36.0 * MINUTE);
        let rise = going
            .iter()
            .find(|t| t.name.as_deref() == Some("Rise"))
            .unwrap();
        assert!(!rise.ringing);
        assert_eq!(rise.starts_at_ms, 35.0 * MINUTE);
    }

    #[test]
    fn a_ringing_timer_cant_be_paused_and_time_added_while_paused_counts_from_what_was_left() {
        let runs = book();
        let eggs = runs.start_one_off(None, 60, 0.0, 0).unwrap();
        assert!(runs.pause(eggs.run_id.clone(), 2.0 * MINUTE).is_err());
        let tea = runs.start_one_off(None, 600, 0.0, 0).unwrap();
        runs.pause(tea.run_id.clone(), 5.0 * MINUTE).unwrap();
        let more = runs.add_time(tea.run_id, 60, 30.0 * MINUTE).unwrap();
        assert_eq!(more.left_ms, 6.0 * MINUTE);
    }
}
