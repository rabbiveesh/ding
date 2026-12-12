//! The one row of one-tap starts on the Now tab: what was run lately, by name, then the
//! durations run most often, without saying anything twice.

use crate::recents::Recent;

/// A timer started with one tap: a length, and a name when it had one.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct OneTap {
    pub name: Option<String>,
    pub duration_secs: u32,
}

/// The recents first, as they are (newest first, names kept), then each of the durations run
/// most often that no recent already starts.
#[uniffi::export]
pub fn one_taps(recents: Vec<Recent>, quick_starts_secs: Vec<u32>) -> Vec<OneTap> {
    let mut row: Vec<OneTap> = recents
        .into_iter()
        .map(|recent| OneTap {
            name: recent.name,
            duration_secs: recent.duration_secs,
        })
        .collect();
    for secs in quick_starts_secs {
        if !row.iter().any(|tap| tap.duration_secs == secs) {
            row.push(OneTap {
                name: None,
                duration_secs: secs,
            });
        }
    }
    row
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::recents::SaveSuggestion;

    fn recent(name: Option<&str>, secs: u32) -> Recent {
        Recent {
            name: name.map(str::to_string),
            duration_secs: secs,
            last_run_ms: 0.0,
            runs: 1,
            save_suggestion: SaveSuggestion::None,
        }
    }

    fn tap(name: Option<&str>, secs: u32) -> OneTap {
        OneTap {
            name: name.map(str::to_string),
            duration_secs: secs,
        }
    }

    #[test]
    fn what_ran_lately_comes_first_with_its_name_then_the_usual_lengths() {
        let row = one_taps(
            vec![recent(Some("Eggs"), 420), recent(None, 1500)],
            vec![60, 300],
        );
        assert_eq!(
            row,
            vec![
                tap(Some("Eggs"), 420),
                tap(None, 1500),
                tap(None, 60),
                tap(None, 300)
            ]
        );
    }

    #[test]
    fn a_usual_length_that_ran_lately_shows_once() {
        let row = one_taps(
            vec![recent(Some("Tea"), 300), recent(None, 60)],
            vec![60, 180, 300],
        );
        assert_eq!(
            row,
            vec![tap(Some("Tea"), 300), tap(None, 60), tap(None, 180)]
        );
    }

    #[test]
    fn with_nothing_run_yet_the_usual_lengths_fill_the_row() {
        assert_eq!(
            one_taps(vec![], vec![60, 180]),
            vec![tap(None, 60), tap(None, 180)]
        );
    }
}
