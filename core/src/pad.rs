//! What typing on the Now pad does: how many digits each mode takes, what a digit typed in
//! Timer mode becomes (one past a timer's turns into a time of day, and the pad into Alarm
//! mode), and what is kept when the mode changes.

use crate::alarm_times::{typed_time, TIME_DIGITS};

/// The most digits a timer's minutes take ("120").
pub const TIMER_DIGITS: usize = 3;

/// What typing a digit in Timer mode makes of the pad.
#[derive(uniffi::Enum, Clone, Debug, PartialEq)]
pub enum TimerTyped {
    /// Still minutes: the digits now.
    Minutes { digits: String },
    /// One digit more than a timer takes, and together they are a time of day ("1230"): the
    /// pad switches to Alarm mode with these digits.
    Time { digits: String },
    /// The digit is not taken: a leading zero, or a fourth digit that makes no time ("2590").
    Refused,
}

/// Typing `digit` after `digits` in Timer mode.
#[uniffi::export]
pub fn type_timer_digit(digits: String, digit: u8) -> TimerTyped {
    if digit > 9 || (digits.is_empty() && digit == 0) {
        return TimerTyped::Refused;
    }
    let typed = format!("{digits}{digit}");
    if typed.len() <= TIMER_DIGITS {
        TimerTyped::Minutes { digits: typed }
    } else if typed.len() == TIME_DIGITS && typed_time(&typed).is_some() {
        TimerTyped::Time { digits: typed }
    } else {
        TimerTyped::Refused
    }
}

/// What was typed, kept when the pad switches mode (730 minutes reads 7:30 as a time, and
/// back): only what the new mode can't take goes. A timer has no leading zeros, and fewer
/// digits than a time of day.
#[uniffi::export]
pub fn kept_digits(digits: String, alarm_mode: bool) -> String {
    if alarm_mode {
        digits.chars().take(TIME_DIGITS).collect()
    } else {
        digits
            .trim_start_matches('0')
            .chars()
            .take(TIMER_DIGITS)
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn typing(keys: &[u8]) -> TimerTyped {
        let mut digits = String::new();
        let mut last = TimerTyped::Refused;
        for &key in keys {
            last = type_timer_digit(digits.clone(), key);
            if let TimerTyped::Minutes { digits: d } | TimerTyped::Time { digits: d } = &last {
                digits = d.clone();
            }
        }
        last
    }

    #[test]
    fn up_to_three_digits_are_a_timers_minutes() {
        assert_eq!(
            typing(&[1, 2, 0]),
            TimerTyped::Minutes {
                digits: "120".into()
            }
        );
    }

    #[test]
    fn a_fourth_digit_that_makes_a_time_switches_to_that_time() {
        assert_eq!(
            typing(&[1, 2, 3, 0]),
            TimerTyped::Time {
                digits: "1230".into()
            }
        );
        assert_eq!(typing(&[7, 3, 0, 5]), TimerTyped::Refused); // 73:05
        assert_eq!(
            typing(&[2, 3, 5, 9]),
            TimerTyped::Time {
                digits: "2359".into()
            }
        );
    }

    #[test]
    fn a_fourth_digit_that_makes_no_time_is_refused() {
        assert_eq!(type_timer_digit("259".into(), 0), TimerTyped::Refused);
        assert_eq!(type_timer_digit("127".into(), 5), TimerTyped::Refused);
        assert_eq!(type_timer_digit("2400".into(), 1), TimerTyped::Refused);
    }

    #[test]
    fn a_timer_never_starts_with_zero() {
        assert_eq!(type_timer_digit(String::new(), 0), TimerTyped::Refused);
        assert_eq!(
            type_timer_digit("1".into(), 0),
            TimerTyped::Minutes {
                digits: "10".into()
            }
        );
    }

    #[test]
    fn switching_mode_keeps_what_the_other_mode_can_take() {
        assert_eq!(kept_digits("730".into(), true), "730");
        assert_eq!(kept_digits("0730".into(), false), "730");
        assert_eq!(kept_digits("1230".into(), false), "123");
    }
}
