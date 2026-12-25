//! What the home screen widgets show. The timers widget: one-tap keys for saved timers
//! (pinned ones, or else the most recently used) and quick-start durations learned from
//! history, or the timers running now. The alarms widget: the next alarm to ring here, and
//! the one after.

use std::collections::BTreeMap;

use jiff::tz::TimeZone;

use crate::alarm_book::AlarmOnPhone;
use crate::alarm_times::{ring_day, RingDay};
use crate::runs::{Run, RunningTimer, Weekday};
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

/// One key on the timers widget: a tap starts it.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct TimerKey {
    /// The saved timer it starts; none for a quick-start duration (a one-off).
    pub timer_id: Option<String>,
    pub name: Option<String>,
    pub secs: u32,
    /// The set it is in, for its colour.
    pub set_id: Option<String>,
}

/// A running timer on the timers widget, with its set for the colour.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct TimerStrip {
    pub timer: RunningTimer,
    pub set_id: Option<String>,
}

/// What the timers widget shows.
#[derive(uniffi::Enum, Clone, Debug, PartialEq)]
pub enum TimersWidget {
    /// Nothing running: keys to start a timer, saved timers first, then quick starts.
    Keys { keys: Vec<TimerKey> },
    /// Timers counting down, soonest first: one shows with +1 and Stop, several side by side.
    Counting { timers: Vec<TimerStrip> },
    /// A timer whose time is up: "Time's up", +1 and Dismiss.
    Ringing { timer: TimerStrip },
}

/// The timers widget at `now_ms`.
pub fn timers_widget(
    saved: &[Timer],
    history: &[Run],
    running: Vec<RunningTimer>,
    rules: &WidgetRules,
    now_ms: f64,
) -> TimersWidget {
    let set_of = |timer: &RunningTimer| {
        let id = timer.timer_id.as_deref()?;
        saved.iter().find(|t| t.id == id)?.set_id.clone()
    };
    let mut strips: Vec<TimerStrip> = running
        .into_iter()
        .filter(|timer| timer.starts_at_ms <= now_ms)
        .map(|timer| TimerStrip {
            set_id: set_of(&timer),
            timer,
        })
        .collect();
    if let Some(ringing) = strips.iter().position(|s| s.timer.ringing) {
        return TimersWidget::Ringing {
            timer: strips.swap_remove(ringing),
        };
    }
    if !strips.is_empty() {
        strips.sort_by(|a, b| a.timer.ends_at_ms.total_cmp(&b.timer.ends_at_ms));
        return TimersWidget::Counting { timers: strips };
    }
    let (timers, _) = widget_timers(saved, history, rules);
    let keys = timers
        .into_iter()
        .map(|t| TimerKey {
            timer_id: Some(t.id),
            name: Some(t.name),
            secs: t.duration_secs,
            set_id: t.set_id,
        })
        .chain(
            quick_starts(history, rules, now_ms)
                .into_iter()
                .map(|secs| TimerKey {
                    timer_id: None,
                    name: None,
                    secs,
                    set_id: None,
                }),
        )
        .collect();
    TimersWidget::Keys { keys }
}

/// A run of weekdays in a row, as in "Sun–Thu".
#[derive(uniffi::Record, Clone, Copy, Debug, PartialEq)]
pub struct DayRun {
    pub first: Weekday,
    pub last: Weekday,
}

/// The next alarm on the alarms widget.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct NextAlarm {
    pub alarm: AlarmOnPhone,
    /// The ring shown: the next one, or the skipped one while the next ring is skipped.
    pub ring_ms: f64,
    pub day: RingDay,
    /// Its weekdays as runs in a row, wrapping round the week; none for a one-time alarm.
    pub day_runs: Vec<DayRun>,
    /// Whether that ring is skipped ("Skipped Sun · rings next Mon", with "Undo skip").
    pub skipped: bool,
    /// How long until it rings, roughly ("in 45 min", "in 9 h").
    pub until: Until,
}

/// How long until a ring, as the widget says it: minutes under an hour, else hours, rounded.
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq)]
pub enum Until {
    Minutes { count: u32 },
    Hours { count: u32 },
}

/// How long from `now_ms` until `ring_ms`, and when that next reads differently. Minutes
/// count up to the ring (never "in 0 min"); from an hour on it is hours, to the nearest.
pub fn until_ring(ring_ms: f64, now_ms: f64) -> (Until, f64) {
    const MINUTE: f64 = 60_000.0;
    let minutes = ((ring_ms - now_ms) / MINUTE).ceil().max(1.0) as u32;
    if minutes < 60 {
        let changes = ring_ms - f64::from(minutes - 1) * MINUTE;
        return (Until::Minutes { count: minutes }, changes);
    }
    let hours = (minutes + 30) / 60;
    // The last minute count that still reads as this many hours, less one.
    let next_minutes = if hours == 1 { 59 } else { 60 * hours - 31 };
    (
        Until::Hours { count: hours },
        ring_ms - f64::from(next_minutes) * MINUTE,
    )
}

/// A later ring, for "then 8:00 Sat".
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct LaterRing {
    pub minute_of_day: u16,
    pub ring_ms: f64,
    pub day: RingDay,
}

/// What the alarms widget shows.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct AlarmsWidget {
    /// The next alarm to ring on this phone (or whose next ring the user skipped).
    pub next: Option<NextAlarm>,
    /// The ring after that one.
    pub then: Option<LaterRing>,
    /// When the widget next reads differently with nothing changed ("in 45 min" becoming
    /// "in 44 min", "Tomorrow" becoming "Today" at midnight): redraw it then.
    pub redraw_at_ms: Option<f64>,
}

/// The alarms widget at `now_ms` in `tz`, from the alarms as this phone sees them. Only
/// alarms that ring here count.
pub fn alarms_widget(alarms: &[AlarmOnPhone], now_ms: f64, tz: &TimeZone) -> AlarmsWidget {
    // Every ring to come, skipped or not, soonest first.
    let mut rings: Vec<(f64, bool, &AlarmOnPhone)> = alarms
        .iter()
        .filter(|a| a.ring_here)
        .flat_map(|a| {
            let next = a.next_ring_ms.map(|at| (at, false, a));
            let skipped = a.skipped_ring_ms.map(|at| (at, true, a));
            next.into_iter().chain(skipped)
        })
        .collect();
    rings.sort_by(|a, b| a.0.total_cmp(&b.0));
    let next = rings.first().map(|&(ring_ms, skipped, alarm)| NextAlarm {
        alarm: alarm.clone(),
        ring_ms,
        day: ring_day(ring_ms, now_ms, tz),
        day_runs: day_runs(&alarm.alarm.weekdays),
        skipped,
        until: until_ring(ring_ms, now_ms).0,
    });
    let redraw_at_ms = next.as_ref().map(|next| {
        let (_, changes) = until_ring(next.ring_ms, now_ms);
        next_midnight(now_ms, tz).map_or(changes, |midnight| changes.min(midnight))
    });
    let then = rings
        .iter()
        .skip(1)
        .find(|(_, skipped, _)| !skipped)
        .map(|&(ring_ms, _, alarm)| LaterRing {
            minute_of_day: alarm.alarm.minute_of_day,
            ring_ms,
            day: ring_day(ring_ms, now_ms, tz),
        });
    AlarmsWidget {
        next,
        then,
        redraw_at_ms,
    }
}

/// The next local midnight after `now_ms`, when "Tomorrow" becomes "Today".
fn next_midnight(now_ms: f64, tz: &TimeZone) -> Option<f64> {
    let now = jiff::Timestamp::from_millisecond(now_ms as i64)
        .ok()?
        .to_zoned_datetime(tz.clone());
    let midnight = now
        .date()
        .tomorrow()
        .ok()?
        .to_zoned_datetime(tz.clone())
        .ok()?;
    Some(midnight.timestamp().as_millisecond() as f64)
}

/// Weekdays as runs of days in a row, wrapping round the week: Sunday to Thursday is one run.
/// Each run starts on a day whose day before is not among them; every day is one run from
/// Monday to Sunday.
pub fn day_runs(weekdays: &[Weekday]) -> Vec<DayRun> {
    let all = Weekday::all();
    let has = |i: usize| weekdays.contains(&all[i % 7]);
    if (0..7).all(has) {
        return vec![DayRun {
            first: Weekday::Monday,
            last: Weekday::Sunday,
        }];
    }
    (0..7)
        .filter(|&i| has(i) && !has(i + 6))
        .map(|start| {
            let len = (start..start + 7).take_while(|&i| has(i)).count();
            DayRun {
                first: all[start],
                last: all[(start + len - 1) % 7],
            }
        })
        .collect()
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
            paused_ms: 0.0,
            paused_since_ms: None,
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

    fn strip_of(name: &str, ends: f64, ringing: bool) -> RunningTimer {
        RunningTimer {
            run_id: name.to_string(),
            timer_id: None,
            name: Some(name.to_string()),
            duration_secs: 60,
            starts_at_ms: 0.0,
            ends_at_ms: ends,
            ringing,
            paused: false,
            left_ms: 0.0,
        }
    }

    #[test]
    fn with_nothing_running_the_timers_widget_shows_saved_timers_then_quick_starts() {
        let saved = [timer("a", "Eggs", true)];
        let TimersWidget::Keys { keys } =
            timers_widget(&saved, &[], vec![], &WidgetRules::default(), DAY)
        else {
            panic!("keys while nothing runs");
        };
        assert_eq!(keys[0].name.as_deref(), Some("Eggs"));
        let secs: Vec<u32> = keys[1..].iter().map(|k| k.secs).collect();
        assert_eq!(secs, vec![60, 180, 300, 600]);
    }

    #[test]
    fn a_running_timer_turns_the_widget_into_its_countdown_and_a_ringing_one_wins() {
        let rules = WidgetRules::default();
        let counting = timers_widget(
            &[],
            &[],
            vec![strip_of("Tea", 9.0, false), strip_of("Eggs", 5.0, false)],
            &rules,
            1.0,
        );
        let TimersWidget::Counting { timers } = counting else {
            panic!("counting");
        };
        let names: Vec<_> = timers
            .iter()
            .map(|t| t.timer.name.clone().unwrap())
            .collect();
        assert_eq!(names, vec!["Eggs", "Tea"], "soonest first");

        let ringing = timers_widget(
            &[],
            &[],
            vec![strip_of("Tea", 9.0, false), strip_of("Eggs", 0.5, true)],
            &rules,
            1.0,
        );
        assert!(matches!(ringing, TimersWidget::Ringing { timer } if timer.timer.run_id == "Eggs"));
    }

    #[test]
    fn a_running_timer_on_the_widget_takes_its_sets_colour() {
        let mut eggs = timer("a", "Eggs", false);
        eggs.set_id = Some("breakfast".to_string());
        let running = RunningTimer {
            timer_id: Some("a".to_string()),
            ..strip_of("Eggs", 9.0, false)
        };
        let TimersWidget::Counting { timers } =
            timers_widget(&[eggs], &[], vec![running], &WidgetRules::default(), 1.0)
        else {
            panic!("counting");
        };
        assert_eq!(timers[0].set_id.as_deref(), Some("breakfast"));
    }

    #[test]
    fn sunday_to_thursday_reads_as_one_run_across_the_weekend() {
        use Weekday::*;
        assert_eq!(
            day_runs(&[Monday, Tuesday, Wednesday, Thursday, Sunday]),
            vec![DayRun {
                first: Sunday,
                last: Thursday
            }]
        );
        assert_eq!(
            day_runs(&[Monday, Wednesday]),
            vec![
                DayRun {
                    first: Monday,
                    last: Monday
                },
                DayRun {
                    first: Wednesday,
                    last: Wednesday
                }
            ]
        );
        assert_eq!(day_runs(&[]), vec![]);
        assert_eq!(
            day_runs(&Weekday::all()),
            vec![DayRun {
                first: Monday,
                last: Sunday
            }]
        );
    }

    fn on_phone(id: &str, minute: u16, next: Option<f64>, skipped: Option<f64>) -> AlarmOnPhone {
        AlarmOnPhone {
            alarm: crate::alarms::Alarm {
                id: id.to_string(),
                name: None,
                minute_of_day: minute,
                weekdays: Weekday::all(),
                set_id: None,
                sound: None,
                armed_at_ms: 0.0,
                skipped_on: None,
                on_day: None,
            },
            ring_here: true,
            next_ring_ms: next,
            skipped_ring_ms: skipped,
            can_skip: true,
        }
    }

    #[test]
    fn the_alarms_widget_shows_the_next_alarm_then_the_one_after() {
        let hour = 60.0 * MINUTE;
        // The epoch is a Thursday, 00:00 UTC.
        let seven = on_phone("seven", 7 * 60, Some(7.0 * hour), None);
        let eight = on_phone("eight", 8 * 60, Some(DAY + 8.0 * hour), None);
        let widget = alarms_widget(&[eight, seven], 0.0, &TimeZone::UTC);
        let next = widget.next.unwrap();
        assert_eq!(next.alarm.alarm.id, "seven");
        assert_eq!(next.day, RingDay::ThisMorning);
        assert!(!next.skipped);
        let then = widget.then.unwrap();
        assert_eq!(then.minute_of_day, 8 * 60);
        assert_eq!(then.day, RingDay::Tomorrow);
    }

    #[test]
    fn a_skipped_next_ring_shows_as_skipped_and_the_one_after_is_the_next_real_ring() {
        let hour = 60.0 * MINUTE;
        let seven = on_phone("seven", 7 * 60, Some(DAY + 7.0 * hour), Some(7.0 * hour));
        let widget = alarms_widget(&[seven], 0.0, &TimeZone::UTC);
        let next = widget.next.unwrap();
        assert!(next.skipped);
        assert_eq!(next.ring_ms, 7.0 * hour);
        assert_eq!(widget.then.unwrap().day, RingDay::Tomorrow);
    }

    #[test]
    fn alarms_that_dont_ring_here_stay_off_the_widget() {
        let mut theirs = on_phone("theirs", 7 * 60, Some(1.0), None);
        theirs.ring_here = false;
        assert_eq!(
            alarms_widget(&[theirs], 0.0, &TimeZone::UTC),
            AlarmsWidget {
                next: None,
                then: None,
                redraw_at_ms: None
            }
        );
    }

    #[test]
    fn the_widget_counts_minutes_under_an_hour_and_redraws_when_the_count_changes() {
        // 44.5 minutes away reads "in 45 min" until it is 44 minutes away.
        let ring = 100.0 * MINUTE;
        let now = ring - 44.5 * MINUTE;
        assert_eq!(
            until_ring(ring, now),
            (Until::Minutes { count: 45 }, ring - 44.0 * MINUTE)
        );
        assert_eq!(until_ring(ring, ring - 1.0).0, Until::Minutes { count: 1 });
    }

    #[test]
    fn from_an_hour_on_the_widget_says_hours_to_the_nearest() {
        let ring = 1000.0 * MINUTE;
        // 9 h 20 min reads "9 h" until 8 h 29 min, when it reads "8 h".
        let (until, changes) = until_ring(ring, ring - (9.0 * 60.0 + 20.0) * MINUTE);
        assert_eq!(until, Until::Hours { count: 9 });
        assert_eq!(changes, ring - (8.0 * 60.0 + 29.0) * MINUTE);
        assert_eq!(
            until_ring(ring, ring - 9.0 * 60.0 * MINUTE).0,
            Until::Hours { count: 9 }
        );
        // An hour and a bit reads "1 h" until 59 minutes, which reads in minutes.
        let (until, changes) = until_ring(ring, ring - 80.0 * MINUTE);
        assert_eq!(until, Until::Hours { count: 1 });
        assert_eq!(changes, ring - 59.0 * MINUTE);
    }

    #[test]
    fn the_alarms_widget_redraws_at_midnight_when_tomorrow_becomes_today() {
        let hour = 60.0 * MINUTE;
        // 23:45 UTC; the alarm is at 07:00 tomorrow, "in 7 h" until 00:31.
        let now = 23.75 * hour;
        let seven = on_phone("seven", 7 * 60, Some(DAY + 7.0 * hour), None);
        let widget = alarms_widget(&[seven], now, &TimeZone::UTC);
        assert_eq!(widget.redraw_at_ms, Some(DAY));
    }
}
