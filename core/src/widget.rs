//! What the home screen widget shows: saved timers to start with one tap (pinned ones, or
//! else the most recently used), quick-start durations learned from history, and the timers
//! running now.

use std::collections::BTreeMap;

use crate::runs::{Run, RunningTimer};
use crate::timers::Timer;

/// The widget's rules, as data so they can be tuned in one place.
#[derive(Clone, Debug, PartialEq)]
pub struct WidgetRules {
    /// At most this many saved timers.
    pub timers_shown: usize,
    /// This many quick-start durations.
    pub quick_starts: usize,
    /// Runs from this many days back teach the quick-start durations.
    pub learn_from_days: f64,
    /// Durations to offer while history has too few of its own, in seconds.
    pub starter_durations_secs: Vec<u32>,
}

impl Default for WidgetRules {
    fn default() -> Self {
        WidgetRules {
            timers_shown: 6,
            quick_starts: 4,
            learn_from_days: 30.0,
            starter_durations_secs: vec![60, 180, 300, 600],
        }
    }
}

/// Everything the widget shows.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct Widget {
    /// Saved timers to start with one tap.
    pub timers: Vec<Timer>,
    /// Whether those are the pinned timers (or, with none pinned, the most recently used).
    pub pinned: bool,
    /// Quick-start durations in seconds, shortest first.
    pub quick_starts_secs: Vec<u32>,
    pub running: Vec<RunningTimer>,
}

/// The saved timers to show: the pinned ones by name, or with none pinned, the ones run most
/// recently (then the rest by name).
pub fn widget_timers(saved: &[Timer], history: &[Run], rules: &WidgetRules) -> (Vec<Timer>, bool) {
    let pinned: Vec<Timer> = saved.iter().filter(|t| t.pinned).cloned().collect();
    if !pinned.is_empty() {
        return (pinned.into_iter().take(rules.timers_shown).collect(), true);
    }
    let last_run = |timer: &Timer| {
        history
            .iter()
            .filter(|run| run.timer_id.as_deref() == Some(timer.id.as_str()))
            .map(|run| run.started_at_ms)
            .fold(f64::NEG_INFINITY, f64::max)
    };
    let mut recent: Vec<Timer> = saved.to_vec();
    // `saved` is by name, and the sort is stable: never-run timers stay by name.
    recent.sort_by(|a, b| last_run(b).total_cmp(&last_run(a)));
    (recent.into_iter().take(rules.timers_shown).collect(), false)
}

/// The durations run most often lately (more recent first among equals), topped up with the
/// starter durations, shortest first.
pub fn quick_starts(history: &[Run], rules: &WidgetRules, now_ms: f64) -> Vec<u32> {
    let since = now_ms - rules.learn_from_days * 24.0 * 3_600_000.0;
    let mut counts: BTreeMap<u32, (usize, f64)> = BTreeMap::new();
    for run in history
        .iter()
        .filter(|run| run.ran() && run.started_at_ms >= since)
    {
        let entry = counts
            .entry(run.planned_secs)
            .or_insert((0, f64::NEG_INFINITY));
        entry.0 += 1;
        entry.1 = entry.1.max(run.started_at_ms);
    }
    let mut learned: Vec<(u32, (usize, f64))> = counts.into_iter().collect();
    learned.sort_by(|(_, (count_a, last_a)), (_, (count_b, last_b))| {
        count_b.cmp(count_a).then(last_b.total_cmp(last_a))
    });
    let mut chosen: Vec<u32> = learned
        .into_iter()
        .map(|(secs, _)| secs)
        .take(rules.quick_starts)
        .collect();
    for starter in &rules.starter_durations_secs {
        if chosen.len() >= rules.quick_starts {
            break;
        }
        if !chosen.contains(starter) {
            chosen.push(*starter);
        }
    }
    chosen.sort_unstable();
    chosen
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::runs::Weekday;

    const MINUTE: f64 = 60_000.0;
    const DAY: f64 = 24.0 * 60.0 * MINUTE;

    fn timer(id: &str, name: &str, pinned: bool) -> Timer {
        Timer {
            id: id.to_string(),
            name: name.to_string(),
            duration_secs: 300,
            set_id: None,
            sound: None,
            pinned,
            position: None,
        }
    }

    fn run(timer_id: Option<&str>, secs: u32, at: f64) -> Run {
        Run {
            id: format!("{at}"),
            timer_id: timer_id.map(str::to_string),
            name: None,
            planned_secs: secs,
            started_at_ms: at,
            minute_of_day: 0,
            weekday: Weekday::Monday,
            added_secs: 0,
            ends_at_ms: at + f64::from(secs) * 1000.0,
            ended_at_ms: None,
            outcome: None,
            after: None,
        }
    }

    #[test]
    fn the_widget_shows_the_pinned_timers() {
        let saved = [
            timer("a", "Eggs", true),
            timer("b", "Pasta", false),
            timer("c", "Tea", true),
        ];
        let (shown, pinned) = widget_timers(&saved, &[], &WidgetRules::default());
        assert!(pinned);
        let names: Vec<&str> = shown.iter().map(|t| t.name.as_str()).collect();
        assert_eq!(names, vec!["Eggs", "Tea"]);
    }

    #[test]
    fn with_nothing_pinned_the_widget_shows_the_most_recently_used_timers() {
        let saved = [
            timer("a", "Eggs", false),
            timer("b", "Pasta", false),
            timer("c", "Tea", false),
        ];
        let history = [run(Some("c"), 300, 2.0 * DAY), run(Some("b"), 300, DAY)];
        let (shown, pinned) = widget_timers(&saved, &history, &WidgetRules::default());
        assert!(!pinned);
        let names: Vec<&str> = shown.iter().map(|t| t.name.as_str()).collect();
        assert_eq!(names, vec!["Tea", "Pasta", "Eggs"]);
    }

    #[test]
    fn quick_starts_learn_the_durations_run_most_often() {
        let history = [
            run(None, 420, DAY),
            run(None, 420, 2.0 * DAY),
            run(None, 420, 3.0 * DAY),
            run(None, 90, 3.0 * DAY),
            run(None, 90, 4.0 * DAY),
            run(Some("t"), 1500, 5.5 * DAY),
            run(None, 45, 5.0 * DAY),
            run(None, 30, 6.0 * DAY),
        ];
        // Equal counts: the ones run more recently win (30 s and 25 min over 45 s).
        assert_eq!(
            quick_starts(&history, &WidgetRules::default(), 7.0 * DAY),
            vec![30, 90, 420, 1500]
        );
    }

    #[test]
    fn steps_called_off_before_their_turn_teach_nothing() {
        let called_off = Run {
            ended_at_ms: Some(DAY - 1.0),
            ..run(None, 999, DAY)
        };
        let history = [called_off.clone(), called_off];
        assert_eq!(
            quick_starts(&history, &WidgetRules::default(), 2.0 * DAY),
            vec![60, 180, 300, 600]
        );
    }

    #[test]
    fn with_little_history_quick_starts_are_topped_up_with_common_durations() {
        let history = [run(None, 420, DAY), run(None, 300, DAY)];
        assert_eq!(
            quick_starts(&history, &WidgetRules::default(), 2.0 * DAY),
            vec![60, 180, 300, 420]
        );
    }

    #[test]
    fn old_runs_dont_teach_quick_starts() {
        let history = [run(None, 420, 0.0)];
        assert_eq!(
            quick_starts(&history, &WidgetRules::default(), 40.0 * DAY),
            vec![60, 180, 300, 600]
        );
    }
}
