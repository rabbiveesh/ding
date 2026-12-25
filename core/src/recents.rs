//! Recents: the one-off timers run lately, and when to suggest saving one. Recents are
//! read from run history; the only thing stored for them is the user's answer to "Save
//! this timer?", in its own change log.

use std::collections::BTreeMap;

use change_graph::{merge, Change, Edit, Record};
use serde::{Deserialize, Serialize};

use crate::runs::{Run, RunOutcome};
use crate::timers::Timer;

/// The rules for recents, as data so they can be tuned without touching the logic.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct RecentRules {
    /// A recent disappears this long after it was last run...
    pub expire_after_days: u32,
    /// ...unless it was run at least this many times and the save suggestion is still
    /// unanswered: then the suggestion is prominent and the recent stays.
    pub prominent_after_runs: u32,
}

impl Default for RecentRules {
    fn default() -> Self {
        RecentRules {
            expire_after_days: 7,
            prominent_after_runs: 3,
        }
    }
}

/// Whether to suggest saving a recent as a timer.
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum SaveSuggestion {
    /// Not now: it hasn't finished yet, or the user has answered.
    None,
    /// "Save this timer?", after it finished.
    Offered,
    /// Run often enough that saving it is suggested prominently.
    Prominent,
}

/// A one-off timer run lately. Runs with the same name and length are one recent.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct Recent {
    pub name: Option<String>,
    pub duration_secs: u32,
    pub last_run_ms: f64,
    /// How many times it has been run.
    pub runs: u32,
    pub save_suggestion: SaveSuggestion,
}

/// What the user said to "Save this timer?".
#[derive(uniffi::Enum, Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub enum SaveAnswer {
    Saved,
    Declined,
}

/// A field of an answer. Each answer is a fact of its own (a record with a fresh id), so
/// answers given on two phones at once never compete: they add up (`answers`). Answers
/// saved before that are records named after their recent, with no `Recent` field.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(tag = "field", content = "value", rename_all = "camelCase")]
pub enum AnswerEdit {
    Answer(SaveAnswer),
    /// The recent it answers (`answer_id`).
    Recent(String),
}

#[derive(Serialize, Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum AnswerField {
    Answer,
    Recent,
}

pub type AnswerChange = Change<AnswerEdit>;

#[derive(Default)]
pub struct AnswerDraft {
    answer: Option<SaveAnswer>,
    recent: Option<String>,
}

impl Record for AnswerDraft {
    type Edit = AnswerEdit;
    type Field = AnswerField;

    fn field(edit: &AnswerEdit) -> AnswerField {
        match edit {
            AnswerEdit::Answer(_) => AnswerField::Answer,
            AnswerEdit::Recent(_) => AnswerField::Recent,
        }
    }

    fn apply(&mut self, edit: &AnswerEdit) {
        match edit {
            AnswerEdit::Answer(answer) => self.answer = Some(*answer),
            AnswerEdit::Recent(recent) => self.recent = Some(recent.clone()),
        }
    }
}

/// The id of the recent an answer is about: its name and length.
pub fn answer_id(name: Option<&str>, duration_secs: u32) -> String {
    serde_json::to_string(&(name, duration_secs)).expect("a name and length always serialize")
}

/// The edits that record `answer` to the recent `recent`, as a new fact.
pub fn answer_edits(recent: &str, answer: SaveAnswer) -> Vec<Edit<AnswerEdit>> {
    vec![
        Edit::Set(AnswerEdit::Recent(recent.to_string())),
        Edit::Set(AnswerEdit::Answer(answer)),
    ]
}

/// What the answers add up to, by recent. Saving outweighs "Not now": once saved on any
/// phone, the timer exists, whatever was said elsewhere.
pub fn answers(changes: &[AnswerChange]) -> BTreeMap<String, SaveAnswer> {
    let mut answers = BTreeMap::new();
    for merged in merge::<AnswerDraft>(changes) {
        if merged.deleted {
            continue;
        }
        let Some(answer) = merged.record.answer else {
            continue;
        };
        let recent = merged.record.recent.unwrap_or(merged.id);
        answers
            .entry(recent)
            .and_modify(|said| {
                if answer == SaveAnswer::Saved {
                    *said = SaveAnswer::Saved;
                }
            })
            .or_insert(answer);
    }
    answers
}

const DAY_MS: f64 = 24.0 * 60.0 * 60.0 * 1000.0;

/// The recents at `now_ms`, last run first: one-offs (runs of no saved timer), grouped by
/// name and length, leaving out ones already saved and ones that expired.
pub fn recents(
    history: &[Run],
    saved: &[Timer],
    answers: &BTreeMap<String, SaveAnswer>,
    rules: RecentRules,
    now_ms: f64,
) -> Vec<Recent> {
    let mut groups: BTreeMap<(Option<&str>, u32), Vec<&Run>> = BTreeMap::new();
    for run in history.iter().filter(|run| run.timer_id.is_none()) {
        groups
            .entry((run.name.as_deref(), run.planned_secs))
            .or_default()
            .push(run);
    }
    let is_saved_timer = |name: Option<&str>, secs: u32| {
        saved
            .iter()
            .any(|timer| Some(timer.name.as_str()) == name && timer.duration_secs == secs)
    };
    let mut recents: Vec<Recent> = groups
        .into_iter()
        .filter(|((name, secs), _)| !is_saved_timer(*name, *secs))
        .filter_map(|((name, secs), runs)| {
            let answer = answers.get(&answer_id(name, secs)).copied();
            if answer == Some(SaveAnswer::Saved) {
                return None;
            }
            let last = runs
                .iter()
                .max_by(|a, b| a.started_at_ms.total_cmp(&b.started_at_ms))?;
            let count = runs.len() as u32;
            let prominent = answer.is_none() && count >= rules.prominent_after_runs;
            let expired = now_ms - last.started_at_ms > f64::from(rules.expire_after_days) * DAY_MS;
            if expired && !prominent {
                return None;
            }
            let finished = matches!(
                last.outcome,
                Some(RunOutcome::Finished | RunOutcome::Extended)
            );
            let save_suggestion = match answer {
                Some(_) => SaveSuggestion::None,
                None if prominent => SaveSuggestion::Prominent,
                None if finished => SaveSuggestion::Offered,
                None => SaveSuggestion::None,
            };
            Some(Recent {
                name: name.map(str::to_string),
                duration_secs: secs,
                last_run_ms: last.started_at_ms,
                runs: count,
                save_suggestion,
            })
        })
        .collect();
    recents.sort_by(|a, b| b.last_run_ms.total_cmp(&a.last_run_ms));
    recents
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::runs::Weekday;

    const MINUTE: f64 = 60_000.0;

    fn run(name: Option<&str>, secs: u32, at: f64, outcome: Option<RunOutcome>) -> Run {
        Run {
            id: format!("{at}"),
            timer_id: None,
            name: name.map(str::to_string),
            planned_secs: secs,
            started_at_ms: at,
            minute_of_day: 0,
            weekday: Weekday::Monday,
            added_secs: 0,
            ends_at_ms: at + f64::from(secs) * 1000.0,
            ended_at_ms: outcome.map(|_| at + f64::from(secs) * 1000.0),
            outcome,
            after: None,
            paused_ms: 0.0,
            paused_since_ms: None,
        }
    }

    fn finished(name: Option<&str>, secs: u32, at: f64) -> Run {
        run(name, secs, at, Some(RunOutcome::Finished))
    }

    fn now_recents(
        history: &[Run],
        answers: &BTreeMap<String, SaveAnswer>,
        now: f64,
    ) -> Vec<Recent> {
        recents(history, &[], answers, RecentRules::default(), now)
    }

    #[test]
    fn a_finished_one_off_shows_in_recents_with_a_save_suggestion() {
        let list = now_recents(&[finished(Some("Tea"), 180, 0.0)], &BTreeMap::new(), MINUTE);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].name.as_deref(), Some("Tea"));
        assert_eq!(list[0].save_suggestion, SaveSuggestion::Offered);
    }

    #[test]
    fn a_one_off_still_running_is_recent_but_not_yet_suggested_for_saving() {
        let list = now_recents(&[run(None, 300, 0.0, None)], &BTreeMap::new(), MINUTE);
        assert_eq!(list[0].save_suggestion, SaveSuggestion::None);
    }

    #[test]
    fn a_cancelled_one_off_is_not_suggested_for_saving() {
        let cancelled = run(None, 300, 0.0, Some(RunOutcome::CancelledEarly));
        let list = now_recents(&[cancelled], &BTreeMap::new(), MINUTE);
        assert_eq!(list[0].save_suggestion, SaveSuggestion::None);
    }

    #[test]
    fn the_same_name_and_length_run_again_is_one_recent() {
        let history = [
            finished(Some("Tea"), 180, 0.0),
            finished(Some("Tea"), 180, MINUTE),
        ];
        let list = now_recents(&history, &BTreeMap::new(), 2.0 * MINUTE);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].runs, 2);
        assert_eq!(list[0].last_run_ms, MINUTE);
    }

    #[test]
    fn recents_are_listed_last_run_first() {
        let history = [finished(Some("Tea"), 180, MINUTE), finished(None, 300, 0.0)];
        let list = now_recents(&history, &BTreeMap::new(), 2.0 * MINUTE);
        assert_eq!(list[0].name.as_deref(), Some("Tea"));
        assert_eq!(list[1].name, None);
    }

    #[test]
    fn a_recent_disappears_about_a_week_after_its_last_run() {
        let history = [finished(None, 300, 0.0)];
        assert_eq!(
            now_recents(&history, &BTreeMap::new(), 6.9 * DAY_MS).len(),
            1
        );
        assert!(now_recents(&history, &BTreeMap::new(), 7.1 * DAY_MS).is_empty());
    }

    #[test]
    fn running_the_same_timer_three_times_makes_the_suggestion_prominent_and_keeps_it() {
        let history = [
            finished(Some("Eggs"), 420, 0.0),
            finished(Some("Eggs"), 420, MINUTE),
            finished(Some("Eggs"), 420, 2.0 * MINUTE),
        ];
        let list = now_recents(&history, &BTreeMap::new(), 30.0 * DAY_MS);
        assert_eq!(list[0].save_suggestion, SaveSuggestion::Prominent);
    }

    #[test]
    fn declining_the_suggestion_hides_it_and_lets_the_recent_expire() {
        let history = [
            finished(Some("Eggs"), 420, 0.0),
            finished(Some("Eggs"), 420, MINUTE),
            finished(Some("Eggs"), 420, 2.0 * MINUTE),
        ];
        let declined = BTreeMap::from([(answer_id(Some("Eggs"), 420), SaveAnswer::Declined)]);
        assert_eq!(
            now_recents(&history, &declined, 3.0 * MINUTE)[0].save_suggestion,
            SaveSuggestion::None
        );
        assert!(now_recents(&history, &declined, 30.0 * DAY_MS).is_empty());
    }

    #[test]
    fn a_recent_saved_as_a_timer_leaves_recents() {
        let history = [finished(None, 300, 0.0)];
        let saved = BTreeMap::from([(answer_id(None, 300), SaveAnswer::Saved)]);
        assert!(now_recents(&history, &saved, MINUTE).is_empty());
    }

    #[test]
    fn a_one_off_matching_a_saved_timer_is_not_a_recent() {
        let history = [finished(Some("Tea"), 180, 0.0)];
        let tea = Timer {
            id: "t1".to_string(),
            name: "Tea".to_string(),
            duration_secs: 180,
            set_id: None,
            sound: None,
            pinned: false,
            position: None,
        };
        let list = recents(
            &history,
            &[tea],
            &BTreeMap::new(),
            RecentRules::default(),
            MINUTE,
        );
        assert!(list.is_empty());
    }

    #[test]
    fn runs_of_saved_timers_are_not_recents() {
        let mut eggs = finished(Some("Eggs"), 420, 0.0);
        eggs.timer_id = Some("t1".to_string());
        assert!(now_recents(&[eggs], &BTreeMap::new(), MINUTE).is_empty());
    }
}
