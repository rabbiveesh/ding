//! This device's recents: read from run history, plus the user's answers to "Save this
//! timer?", kept in their own change log.

use std::sync::Arc;

use crate::error::DingError;
use crate::log::{edits_of, Log};
use crate::recents::{
    answer_edits, answer_id, answers, recents, AnswerEdit, Recent, RecentRules, SaveAnswer,
};
use crate::run_book::RunBook;
use crate::store::ChangeStore;
use crate::stored::RECENTS;
use crate::timer_book::TimerBook;
use crate::timers::Timer;

/// The one-off timers run lately, and the answers to saving them.
#[derive(uniffi::Object)]
pub struct RecentBook {
    answers: Log<AnswerEdit>,
    runs: Arc<RunBook>,
    timers: Arc<TimerBook>,
    rules: RecentRules,
}

#[uniffi::export]
impl RecentBook {
    /// Reads the stored answers. Recents themselves come from `runs`, leaving out what is
    /// already saved in `timers`.
    #[uniffi::constructor]
    pub fn open(
        store: Arc<dyn ChangeStore>,
        device: String,
        runs: Arc<RunBook>,
        timers: Arc<TimerBook>,
    ) -> Result<Arc<Self>, DingError> {
        Ok(Arc::new(RecentBook {
            answers: Log::open(store, RECENTS, device)?,
            runs,
            timers,
            rules: RecentRules::default(),
        }))
    }

    /// How many stored saves of answers this app couldn't read.
    pub fn unreadable_saves(&self) -> u32 {
        self.answers.unreadable()
    }

    /// Takes in saves that arrived in storage from elsewhere (through sync).
    pub fn reload(&self) -> Result<(), DingError> {
        self.answers.reload()
    }

    /// The recents at `now_ms`, last run first.
    pub fn recents(&self, now_ms: f64) -> Vec<Recent> {
        let answers = self.answers.read(answers);
        recents(
            &self.runs.history(),
            &self.timers.timers(),
            &answers,
            self.rules,
            now_ms,
        )
    }

    /// Saves a recent as a timer under `name` (a recent without a name needs one), in the
    /// set `set_id` (or in none), and answers its suggestion, so it leaves recents.
    pub fn save(
        &self,
        recent: Recent,
        name: String,
        set_id: Option<String>,
        at_ms: f64,
    ) -> Result<Timer, DingError> {
        let timer = self
            .timers
            .add_timer(name, recent.duration_secs, set_id, at_ms)?;
        self.answer(&recent, SaveAnswer::Saved, at_ms)?;
        Ok(timer)
    }

    /// "Not now" to saving a recent: the suggestion goes, and the recent expires as usual.
    pub fn decline(&self, recent: Recent, at_ms: f64) -> Result<(), DingError> {
        self.answer(&recent, SaveAnswer::Declined, at_ms)
    }
}

impl RecentBook {
    fn answer(&self, recent: &Recent, answer: SaveAnswer, at_ms: f64) -> Result<(), DingError> {
        let recent = answer_id(recent.name.as_deref(), recent.duration_secs);
        let fact = uuid::Uuid::new_v4().to_string();
        self.answers.save(at_ms, |_| {
            Ok((edits_of(&fact, answer_edits(&recent, answer)), ()))
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::recents::SaveSuggestion;
    use crate::store::memory::MemoryStore;

    const MINUTE: f64 = 60_000.0;

    struct Phone {
        store: Arc<MemoryStore>,
        runs: Arc<RunBook>,
        timers: Arc<TimerBook>,
        recents: Arc<RecentBook>,
    }

    fn open(store: Arc<MemoryStore>) -> Phone {
        let device = "phone".to_string();
        let runs = RunBook::open(store.clone(), device.clone()).unwrap();
        let timers = TimerBook::alone(store.clone(), &device);
        let recents =
            RecentBook::open(store.clone(), device, runs.clone(), timers.clone()).unwrap();
        Phone {
            store,
            runs,
            timers,
            recents,
        }
    }

    fn run_to_the_end(phone: &Phone, name: Option<&str>, secs: u32, at: f64) {
        let run = phone
            .runs
            .start_one_off(name.map(str::to_string), secs, at, 0)
            .unwrap();
        phone.runs.stop(run.run_id, run.ends_at_ms).unwrap();
    }

    #[test]
    fn saving_a_recent_makes_it_a_saved_timer_and_takes_it_out_of_recents() {
        let phone = open(Arc::new(MemoryStore::default()));
        run_to_the_end(&phone, None, 300, 0.0);
        let recent = phone.recents.recents(10.0 * MINUTE).remove(0);
        assert_eq!(recent.save_suggestion, SaveSuggestion::Offered);

        let pasta = phone
            .recents
            .save(recent, "Pasta".to_string(), None, 10.0 * MINUTE)
            .unwrap();
        assert_eq!(phone.timers.timers(), vec![pasta]);
        assert!(phone.recents.recents(11.0 * MINUTE).is_empty());
    }

    #[test]
    fn a_recent_kept_in_a_set_lands_in_that_set() {
        let phone = open(Arc::new(MemoryStore::default()));
        run_to_the_end(&phone, Some("Eggs"), 420, 0.0);
        let recent = phone.recents.recents(10.0 * MINUTE).remove(0);

        let eggs = phone
            .recents
            .save(
                recent,
                "Eggs".to_string(),
                Some("kitchen".to_string()),
                10.0 * MINUTE,
            )
            .unwrap();
        assert_eq!(eggs.set_id.as_deref(), Some("kitchen"));
        assert_eq!(phone.timers.timers(), vec![eggs]);
    }

    #[test]
    fn a_declined_suggestion_stays_declined_after_reopening_the_app() {
        let phone = open(Arc::new(MemoryStore::default()));
        run_to_the_end(&phone, Some("Tea"), 180, 0.0);
        let recent = phone.recents.recents(10.0 * MINUTE).remove(0);
        phone.recents.decline(recent, 10.0 * MINUTE).unwrap();

        let reopened = open(phone.store.clone());
        let recent = reopened.recents.recents(11.0 * MINUTE).remove(0);
        assert_eq!(recent.save_suggestion, SaveSuggestion::None);
    }

    #[test]
    fn an_answer_saved_by_an_older_version_of_the_app_still_counts() {
        let phone = open(Arc::new(MemoryStore::default()));
        run_to_the_end(&phone, Some("Tea"), 180, 0.0);
        let old = change_graph::record(
            &[],
            &answer_id(Some("Tea"), 180),
            vec![change_graph::Edit::Set(AnswerEdit::Answer(
                SaveAnswer::Declined,
            ))],
            &change_graph::Stamp {
                at: 1.0,
                device: "phone".to_string(),
            },
        );
        phone
            .store
            .put("recents:old".to_string(), crate::stored::encode(&old))
            .unwrap();

        let reopened = open(phone.store.clone());
        let recent = reopened.recents.recents(11.0 * MINUTE).remove(0);
        assert_eq!(recent.save_suggestion, SaveSuggestion::None);
    }

    #[test]
    fn saved_on_one_phone_and_not_now_on_another_at_once_adds_up_to_saved() {
        let store = Arc::new(MemoryStore::default());
        let phone = open(store.clone());
        run_to_the_end(&phone, Some("Tea"), 180, 0.0);
        let recent = phone.recents.recents(10.0 * MINUTE).remove(0);
        // Two phones answer without having seen each other's answer.
        let other = RecentBook::open(
            store.clone(),
            "other".to_string(),
            phone.runs.clone(),
            phone.timers.clone(),
        )
        .unwrap();
        other.decline(recent.clone(), 10.0 * MINUTE).unwrap();
        phone
            .recents
            .save(recent, "Tea".to_string(), None, 10.0 * MINUTE)
            .unwrap();

        let reopened = open(store);
        let answers = reopened.recents.answers.read(answers);
        assert_eq!(answers.values().collect::<Vec<_>>(), [&SaveAnswer::Saved]);
        assert!(reopened.recents.recents(11.0 * MINUTE).is_empty());
    }
}
