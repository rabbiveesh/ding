//! "Say it": a spoken or typed sentence understood as an alarm or a timer. English times and
//! dates are read by `interim`, lengths of time by jiff's friendly duration format; Ding's own
//! part is only the glue: repeating days ("weekdays", "every day"), "in 20 min", a bare "6"
//! that could be either half of the day, the set named, and what's left over as the name.

use interim::{parse_date_string, Dialect};
use jiff::civil::Date;
use jiff::tz::TimeZone;
use jiff::{Span, Timestamp, Unit};

use crate::alarm_times::alarm_times;
use crate::alarms::Day;
use crate::runs::Weekday;
use crate::sets::Set;

/// An alarm as understood from a sentence, every part of it still the user's to change.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct SaidAlarm {
    pub minute_of_day: u16,
    /// The days it repeats on, Monday first; none means once.
    pub weekdays: Vec<Weekday>,
    /// For one that rings once, the day it was said to ring on ("tomorrow", "friday").
    pub on_day: Option<Day>,
    pub name: Option<String>,
    pub set_id: Option<String>,
}

/// A timer as understood from a sentence.
#[derive(uniffi::Record, Clone, Debug, PartialEq)]
pub struct SaidTimer {
    pub secs: u32,
    pub name: Option<String>,
}

/// What a sentence was understood as.
#[derive(uniffi::Enum, Clone, Debug, PartialEq)]
pub enum Said {
    Alarm {
        alarm: SaidAlarm,
    },
    Timer {
        timer: SaidTimer,
    },
    /// Neither a time of day nor a length of time was found.
    NotUnderstood,
}

/// Words that only say what kind of thing is wanted, never part of its name.
const FILLER: [&str; 21] = [
    "a", "alarm", "an", "and", "at", "for", "me", "on", "please", "set", "start", "the", "timer",
    "to", "up", "wake", "make", "today", "tomorrow", "next", "this",
];

/// Understands `text` at `now_ms` in the time zone named `time_zone`: a length of time is a
/// timer ("pasta 9 minutes"), "in" and a length is an alarm that long from now ("in 20 min"),
/// and a time of day is an alarm ("wake 6:45 weekdays", "every day 6", "tomorrow 7am"). A
/// time that could be either half of the day is the sooner one. A day named on its own makes
/// the alarm repeat on that day, since an alarm rings at a time of day, not on a date.
#[uniffi::export]
pub fn understand(text: String, now_ms: f64, time_zone: String, sets: Vec<Set>) -> Said {
    let tz = TimeZone::get(&time_zone).unwrap_or_else(|_| TimeZone::system());
    let mut words = words(&text);
    let set_id = take_set(&mut words, &sets);
    let (weekdays, once_on) = take_days(&mut words);
    let said_day = take_day_word(&mut words);

    if let Some(secs) = take_in_duration(&mut words) {
        let at = now_ms + f64::from(secs) * 1000.0;
        return Said::Alarm {
            alarm: SaidAlarm {
                minute_of_day: minute_of_day(at, &tz).unwrap_or(0),
                weekdays,
                on_day: None,
                name: name_of(&words),
                set_id,
            },
        };
    }
    if let Some(secs) = take_duration(&mut words) {
        return Said::Timer {
            timer: SaidTimer {
                secs,
                name: name_of(&words),
            },
        };
    }
    let half = half_of_day(&mut words, !weekdays.is_empty());
    let Some((minute_of_day, read_date)) = take_time(&mut words, half, now_ms, &time_zone, &tz)
    else {
        return Said::NotUnderstood;
    };
    let on_day = if weekdays.is_empty() {
        let today = local_today(now_ms, &tz);
        let date = read_date
            .or_else(|| {
                once_on
                    .and_then(|day| today.and_then(|t| coming(t, day, minute_of_day, now_ms, &tz)))
            })
            .or_else(|| {
                let today = today?;
                let offset = said_day?;
                today.checked_add(jiff::Span::new().days(offset)).ok()
            });
        date.filter(|&d| rings_after(d, minute_of_day, now_ms, &tz))
            .map(Day::from)
    } else {
        None
    };
    Said::Alarm {
        alarm: SaidAlarm {
            minute_of_day,
            weekdays,
            on_day,
            name: name_of(&words),
            set_id,
        },
    }
}

fn local_today(now_ms: f64, tz: &TimeZone) -> Option<Date> {
    Some(
        Timestamp::from_millisecond(now_ms as i64)
            .ok()?
            .to_zoned_datetime(tz.clone())
            .date(),
    )
}

/// Whether `minute_of_day` on `date` is still to come at `now_ms`.
fn rings_after(date: Date, minute_of_day: u16, now_ms: f64, tz: &TimeZone) -> bool {
    date.at((minute_of_day / 60) as i8, (minute_of_day % 60) as i8, 0, 0)
        .to_zoned_datetime(tz.clone())
        .is_ok_and(|at| at.timestamp().as_millisecond() as f64 > now_ms)
}

/// The coming `weekday` from `today` on whose `minute_of_day` is still to come.
fn coming(
    today: Date,
    weekday: Weekday,
    minute_of_day: u16,
    now_ms: f64,
    tz: &TimeZone,
) -> Option<Date> {
    (0..=7)
        .filter_map(|n| today.checked_add(jiff::Span::new().days(n)).ok())
        .find(|&d| {
            Weekday::from(d.weekday()) == weekday && rings_after(d, minute_of_day, now_ms, tz)
        })
}

/// "today", "tonight" (0) or "tomorrow" (1) days from today, taken out of the words ("tonight"
/// stays, for the half of the day).
fn take_day_word(words: &mut Vec<String>) -> Option<i64> {
    let day = if words.iter().any(|w| w == "tomorrow") {
        Some(1)
    } else if words.iter().any(|w| w == "today" || w == "tonight") {
        Some(0)
    } else {
        None
    };
    words.retain(|w| w != "today" && w != "tomorrow");
    day
}

/// The sentence as lowercase words, punctuation gone except within times ("6:45", "6.45").
fn words(text: &str) -> Vec<String> {
    text.to_lowercase()
        .replace("half an hour", "30 minutes")
        .replace("an hour", "1 hour")
        .replace("a minute", "1 minute")
        .replace("o'clock", "")
        .replace("oclock", "")
        .replace("a.m.", "am")
        .replace("p.m.", "pm")
        .replace("a.m", "am")
        .replace("p.m", "pm")
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || c == ':' || c == '.' || c == '-' {
                c
            } else {
                ' '
            }
        })
        .collect::<String>()
        .split_whitespace()
        .map(|w| w.trim_matches(|c| c == '.' || c == '-').to_string())
        .filter(|w| !w.is_empty())
        .flat_map(split_am_pm)
        .collect()
}

/// "6:40am" as two words, "6:40" and "am".
fn split_am_pm(word: String) -> Vec<String> {
    for half in ["am", "pm"] {
        if let Some(time) = word.strip_suffix(half) {
            if !time.is_empty() && time.chars().all(|c| c.is_ascii_digit() || c == ':') {
                return vec![time.to_string(), half.to_string()];
            }
        }
    }
    vec![word]
}

/// Where the words `phrase` appear in `words`, in a row.
fn find(words: &[String], phrase: &[String]) -> Option<usize> {
    if phrase.is_empty() || phrase.len() > words.len() {
        return None;
    }
    (0..=words.len() - phrase.len()).find(|&i| words[i..i + phrase.len()] == *phrase)
}

/// The set the sentence names (the longest name that appears), taken out of the words.
fn take_set(words: &mut Vec<String>, sets: &[Set]) -> Option<String> {
    let mut named: Vec<(&Set, Vec<String>)> = sets
        .iter()
        .map(|set| (set, self::words(&set.name)))
        .filter(|(_, name)| !name.is_empty())
        .collect();
    named.sort_by_key(|(_, name)| std::cmp::Reverse(name.len()));
    named.into_iter().find_map(|(set, name)| {
        let at = find(words, &name)?;
        words.drain(at..at + name.len());
        Some(set.id.clone())
    })
}

fn weekday(word: &str) -> Option<Weekday> {
    use Weekday::*;
    let word = word
        .strip_suffix('s')
        .filter(|w| w.len() >= 3)
        .unwrap_or(word);
    [
        (Monday, "monday"),
        (Tuesday, "tuesday"),
        (Wednesday, "wednesday"),
        (Thursday, "thursday"),
        (Friday, "friday"),
        (Saturday, "saturday"),
        (Sunday, "sunday"),
    ]
    .into_iter()
    .find(|(_, name)| {
        word == *name || (word.len() >= 3 && name.starts_with(word) && word.len() <= 4)
    })
    .map(|(day, _)| day)
}

/// The days the sentence says the alarm repeats on ("weekdays", "every monday", "mondays"),
/// and a day named once ("friday", "next friday") for an alarm that rings once that day,
/// taken out of the words.
fn take_days(words: &mut Vec<String>) -> (Vec<Weekday>, Option<Weekday>) {
    use Weekday::*;
    let work_week = vec![Monday, Tuesday, Wednesday, Thursday, Friday];
    let phrases: Vec<(&str, Vec<Weekday>)> = vec![
        ("every day", Weekday::all()),
        ("everyday", Weekday::all()),
        ("daily", Weekday::all()),
        ("weekdays", work_week.clone()),
        ("work days", work_week.clone()),
        ("weekends", vec![Saturday, Sunday]),
        ("weekend", vec![Saturday, Sunday]),
        (
            "sun-thu",
            vec![Sunday, Monday, Tuesday, Wednesday, Thursday],
        ),
    ];
    let mut days = Vec::new();
    for (phrase, these) in phrases {
        let phrase = self::words(phrase);
        if let Some(at) = find(words, &phrase) {
            words.drain(at..at + phrase.len());
            days.extend(these);
        }
    }
    // "sunday to thursday", "monday through friday": a run of days.
    let mut i = 0;
    while i + 2 < words.len() {
        let (from, joiner, to) = (weekday(&words[i]), &words[i + 1], weekday(&words[i + 2]));
        if let (Some(from), true, Some(to)) = (from, joiner == "to" || joiner == "through", to) {
            let all = Weekday::all();
            let start = all.iter().position(|d| *d == from).unwrap_or(0);
            let end = all.iter().position(|d| *d == to).unwrap_or(0);
            let len = (end + 7 - start) % 7 + 1;
            days.extend((start..start + len).map(|k| all[k % 7]));
            words.drain(i..i + 3);
        } else {
            i += 1;
        }
    }
    // "every monday" and "mondays" repeat; "monday" and "next monday" are once.
    let mut once = None;
    let mut i = 0;
    while i < words.len() {
        let Some(day) = weekday(&words[i]) else {
            i += 1;
            continue;
        };
        let every = i > 0 && words[i - 1] == "every";
        let plural = words[i].ends_with('s') && weekday(words[i].trim_end_matches('s')).is_some();
        if every || plural {
            days.push(day);
        } else {
            once = Some(day);
        }
        words.remove(i);
        if every {
            words.remove(i - 1);
            i -= 1;
        }
    }
    days.sort();
    days.dedup();
    (days, once)
}

/// Which half of the day the sentence means, if it says so: "wake" and "morning" are the
/// morning, "evening" and "tonight" the evening (true). Otherwise an alarm that repeats is
/// taken to be in the morning, as most are; one that rings once is the sooner (none).
fn half_of_day(words: &mut Vec<String>, repeats: bool) -> Option<bool> {
    let says = |list: &[&str]| words.iter().any(|w| list.contains(&w.as_str()));
    let half = if says(&["evening", "tonight", "night"]) {
        Some(true)
    } else if repeats || says(&["wake", "morning", "mornings"]) {
        Some(false)
    } else {
        None
    };
    words.retain(|w| !["morning", "mornings", "evening", "tonight", "night"].contains(&w.as_str()));
    half
}

/// The longest run of words that reads as a length of time, in seconds, taken out of the words.
fn take_duration(words: &mut Vec<String>) -> Option<u32> {
    let (start, end, secs) = (0..words.len())
        .flat_map(|i| (i + 1..=words.len()).map(move |j| (i, j)))
        .filter_map(|(i, j)| Some((i, j, length_secs(&words[i..j].join(" "))?)))
        .max_by_key(|(i, j, _)| (j - i, std::cmp::Reverse(*i)))?;
    words.drain(start..end);
    Some(secs)
}

/// "in" and a length of time: how long from now, taken out of the words.
fn take_in_duration(words: &mut Vec<String>) -> Option<u32> {
    let at = words.iter().position(|w| w == "in")?;
    let end = (at + 2..=words.len())
        .rev()
        .find(|&j| length_secs(&words[at + 1..j].join(" ")).is_some())?;
    let secs = length_secs(&words[at + 1..end].join(" "))?;
    words.drain(at..end);
    Some(secs)
}

fn length_secs(text: &str) -> Option<u32> {
    let span: Span = text.parse().ok()?;
    let secs = span.total(Unit::Second).ok()?;
    (1.0..100.0 * 3600.0)
        .contains(&secs)
        .then_some(secs.round() as u32)
}

/// The time of day the sentence names (and the date, if the date library read one), taken
/// out of the words.
fn take_time(
    words: &mut Vec<String>,
    half: Option<bool>,
    now_ms: f64,
    time_zone: &str,
    tz: &TimeZone,
) -> Option<(u16, Option<Date>)> {
    if let Some(found) = take_spoken_time(words, half, now_ms, time_zone) {
        return Some((found, None));
    }
    let now = Timestamp::from_millisecond(now_ms as i64)
        .ok()?
        .to_zoned_datetime(tz.clone());
    let (start, end, at) = (0..words.len())
        .flat_map(|i| (i + 1..=words.len()).map(move |j| (i, j)))
        .filter(|&(i, j)| {
            words[i..j]
                .iter()
                .any(|w| w.chars().any(|c| c.is_ascii_digit()))
        })
        .filter_map(|(i, j)| {
            Some((
                i,
                j,
                parse_date_string(&date_text(&words[i..j]), now.clone(), Dialect::Us).ok()?,
            ))
        })
        .max_by_key(|(i, j, _)| (j - i, std::cmp::Reverse(*i)))?;
    words.drain(start..end);
    let minute = at.hour() as u16 * 60 + at.minute() as u16;
    Some((minute, Some(at.date())))
}

/// Words for the date library, without the little words it doesn't take ("december 24 at 7pm").
fn date_text(words: &[String]) -> String {
    words
        .iter()
        .filter(|w| !["at", "on", "the"].contains(&w.as_str()))
        .cloned()
        .collect::<Vec<_>>()
        .join(" ")
}

/// A time said plainly: "6", "6:45", "645", "7pm", "7 pm", "noon", "midnight". Without am or
/// pm, a time either half of the day could mean is in the `half_of_day` the sentence implies
/// (true: the evening), or else the sooner one.
fn take_spoken_time(
    words: &mut Vec<String>,
    half_of_day: Option<bool>,
    now_ms: f64,
    time_zone: &str,
) -> Option<u16> {
    for (word, minute) in [("noon", 12 * 60), ("midnight", 0)] {
        if let Some(at) = words.iter().position(|w| w == word) {
            words.remove(at);
            return Some(minute);
        }
    }
    let at = words.iter().position(|w| {
        let digits: String = w.chars().filter(|c| *c != ':' && *c != '.').collect();
        !digits.is_empty() && digits.len() <= 4 && digits.chars().all(|c| c.is_ascii_digit())
    })?;
    let digits: String = words[at].chars().filter(|c| c.is_ascii_digit()).collect();
    let half = words
        .get(at + 1)
        .map(String::as_str)
        .filter(|w| *w == "am" || *w == "pm");
    let times = alarm_times(digits, now_ms, time_zone.to_string());
    let wanted = half.map(|h| h == "pm").or(half_of_day);
    let minute = match wanted {
        Some(pm) if times.len() > 1 => times
            .iter()
            .map(|t| t.minute_of_day)
            .find(|m| (*m >= 12 * 60) == pm)?,
        _ => times.first()?.minute_of_day,
    };
    words.drain(at..at + 1 + usize::from(half.is_some()));
    Some(minute)
}

fn minute_of_day(ms: f64, tz: &TimeZone) -> Option<u16> {
    let at = Timestamp::from_millisecond(ms as i64)
        .ok()?
        .to_zoned_datetime(tz.clone());
    // Rounded up to the next whole minute, so "in 20 min" is never early.
    let minute = at.hour() as u16 * 60 + at.minute() as u16;
    Some(if at.second() > 0 {
        (minute + 1) % (24 * 60)
    } else {
        minute
    })
}

/// What's left once the time and days are taken: the name, if any ("Pasta").
fn name_of(words: &[String]) -> Option<String> {
    let name = words
        .iter()
        .filter(|w| !FILLER.contains(&w.as_str()))
        .cloned()
        .collect::<Vec<_>>()
        .join(" ");
    let mut chars = name.chars();
    chars
        .next()
        .map(|first| first.to_uppercase().chain(chars).collect())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ring::{Sound, Vibration};
    use jiff::civil::date;
    use Weekday::*;

    const LONDON: &str = "Europe/London";

    /// Thursday 10 December 2026 at `h:mi` in London.
    fn at(h: i8, mi: i8) -> f64 {
        date(2026, 12, 10)
            .at(h, mi, 0, 0)
            .to_zoned_datetime(TimeZone::get(LONDON).unwrap())
            .unwrap()
            .timestamp()
            .as_millisecond() as f64
    }

    fn said(text: &str) -> Said {
        said_with(text, vec![])
    }

    fn said_with(text: &str, sets: Vec<Set>) -> Said {
        understand(text.to_string(), at(15, 0), LONDON.to_string(), sets)
    }

    fn alarm(minute_of_day: u16, weekdays: Vec<Weekday>, name: Option<&str>) -> Said {
        on(minute_of_day, weekdays, None, name)
    }

    /// An alarm on day `d` of December 2026 (today is Thursday the 10th).
    fn dated(minute_of_day: u16, d: u8, name: Option<&str>) -> Said {
        let day = Day {
            year: 2026,
            month: 12,
            day: d,
        };
        on(minute_of_day, vec![], Some(day), name)
    }

    fn on(
        minute_of_day: u16,
        weekdays: Vec<Weekday>,
        on_day: Option<Day>,
        name: Option<&str>,
    ) -> Said {
        Said::Alarm {
            alarm: SaidAlarm {
                minute_of_day,
                weekdays,
                on_day,
                name: name.map(str::to_string),
                set_id: None,
            },
        }
    }

    #[test]
    fn wake_six_forty_five_weekdays_is_a_weekday_alarm() {
        assert_eq!(
            said("wake 6:45 weekdays"),
            alarm(
                6 * 60 + 45,
                vec![Monday, Tuesday, Wednesday, Thursday, Friday],
                None
            )
        );
    }

    #[test]
    fn seven_thirty_said_in_the_afternoon_is_tonight() {
        assert_eq!(said("7:30"), alarm(19 * 60 + 30, vec![], None));
    }

    #[test]
    fn in_twenty_minutes_is_an_alarm_twenty_minutes_from_now() {
        assert_eq!(said("in 20 min"), alarm(15 * 60 + 20, vec![], None));
    }

    #[test]
    fn six_sunday_rings_once_on_the_coming_sunday_but_sundays_repeat() {
        // Said on Thursday 10 December at 15:00: Sunday is the 13th.
        assert_eq!(said("6am sunday"), dated(6 * 60, 13, None));
        assert_eq!(said("6 sunday evening"), dated(18 * 60, 13, None));
        // An alarm that repeats is taken to be in the morning unless said otherwise.
        assert_eq!(said("6 sundays"), alarm(6 * 60, vec![Sunday], None));
        assert_eq!(said("every sunday at 6"), alarm(6 * 60, vec![Sunday], None));
    }

    #[test]
    fn every_day_six_repeats_daily() {
        assert_eq!(said("every day 6 am"), alarm(6 * 60, Weekday::all(), None));
    }

    #[test]
    fn pasta_nine_minutes_is_a_timer_called_pasta() {
        assert_eq!(
            said("pasta 9 minutes"),
            Said::Timer {
                timer: SaidTimer {
                    secs: 9 * 60,
                    name: Some("Pasta".to_string())
                }
            }
        );
        assert_eq!(
            said("timer for an hour"),
            Said::Timer {
                timer: SaidTimer {
                    secs: 3600,
                    name: None
                }
            }
        );
    }

    #[test]
    fn a_richer_sentence_is_read_by_the_date_library() {
        assert_eq!(said("tomorrow 7am"), dated(7 * 60, 11, None));
        assert_eq!(said("next friday 8pm"), dated(20 * 60, 11, None));
        assert_eq!(said("december 24 at 7pm"), dated(19 * 60, 24, None));
    }

    #[test]
    fn sunday_to_thursday_and_a_name_and_a_set() {
        let mornings = Set {
            id: "s1".to_string(),
            name: "Mornings".to_string(),
            sound: Sound::PhoneAlarm,
            vibration: Vibration::Standard,
            household: None,
        };
        assert_eq!(
            said_with("gym 6:30 am sunday to thursday mornings", vec![mornings]),
            Said::Alarm {
                alarm: SaidAlarm {
                    minute_of_day: 6 * 60 + 30,
                    weekdays: vec![Monday, Tuesday, Wednesday, Thursday, Sunday],
                    on_day: None,
                    name: Some("Gym".to_string()),
                    set_id: Some("s1".to_string()),
                }
            }
        );
    }

    #[test]
    fn noon_is_twelve() {
        assert_eq!(said("lunch at noon"), alarm(12 * 60, vec![], Some("Lunch")));
    }

    #[test]
    fn words_with_no_time_in_them_arent_understood() {
        assert_eq!(said("hello there"), Said::NotUnderstood);
        assert_eq!(said(""), Said::NotUnderstood);
    }

    #[test]
    fn the_words_that_say_when_never_end_up_in_the_name() {
        for sentence in [
            "tomorrow at 6:40 a.m.",
            "tomorrow at 6:40 am",
            "tomorrow at 6:40am",
            "at 6:40 a.m. tomorrow",
        ] {
            assert_eq!(said(sentence), dated(6 * 60 + 40, 11, None), "{sentence}");
        }
        assert_eq!(said("6:40 o'clock a.m."), alarm(6 * 60 + 40, vec![], None));
        assert_eq!(said("tonight at 9 p.m."), dated(21 * 60, 10, None));
        assert_eq!(said("gym tomorrow at 7pm"), dated(19 * 60, 11, Some("Gym")));
    }
}
