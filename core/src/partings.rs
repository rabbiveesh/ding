//! Someone stopped sharing: the person who stays in a household is told when the other one
//! leaves, and whether sync went off with them (in a build where sync is a one-time purchase).

use crate::unlock::SyncAccess;

/// A member of a household, as the cloud names them.
#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct HouseholdMember {
    pub uid: String,
    pub email: String,
}

/// A household the user is in, with its members, as seen at one sync.
#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct HouseholdSeen {
    pub household: String,
    pub members: Vec<HouseholdMember>,
}

/// The other person left a household the user is still in.
#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct Parting {
    /// The email of the person who left.
    pub email: String,
    /// Sync is off now, because the unlock it ran on left with them.
    pub lost_sync: bool,
}

/// Who left the user `me`'s households between the sync that saw `before` and the one that
/// sees `now`, where sync now stands at `access`. Leaving a household oneself is not a
/// parting to be told about: only households the user is still in count.
#[uniffi::export]
pub fn partings(
    me: String,
    before: Vec<HouseholdSeen>,
    now: Vec<HouseholdSeen>,
    access: SyncAccess,
) -> Vec<Parting> {
    let lost_sync = access == SyncAccess::Locked;
    before
        .into_iter()
        .filter_map(|was| {
            let is = now.iter().find(|h| h.household == was.household)?;
            Some((was, is))
        })
        .flat_map(|(was, is)| {
            was.members
                .into_iter()
                .filter(|m| m.uid != me && !is.members.iter().any(|n| n.uid == m.uid))
                .collect::<Vec<_>>()
        })
        .map(|m| Parting {
            email: m.email,
            lost_sync,
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn seen(household: &str, members: &[&str]) -> HouseholdSeen {
        HouseholdSeen {
            household: household.to_string(),
            members: members
                .iter()
                .map(|m| HouseholdMember {
                    uid: m.to_string(),
                    email: format!("{m}@example.com"),
                })
                .collect(),
        }
    }

    #[test]
    fn the_person_who_stays_hears_that_the_other_one_left() {
        assert_eq!(
            partings(
                "me".into(),
                vec![seen("h", &["me", "them"])],
                vec![seen("h", &["me"])],
                SyncAccess::Unlocked
            ),
            vec![Parting {
                email: "them@example.com".into(),
                lost_sync: false
            }]
        );
    }

    #[test]
    fn staying_behind_without_the_unlock_says_sync_went_off() {
        assert_eq!(
            partings(
                "me".into(),
                vec![seen("h", &["me", "them"])],
                vec![seen("h", &["me"])],
                SyncAccess::Locked
            ),
            vec![Parting {
                email: "them@example.com".into(),
                lost_sync: true
            }]
        );
    }

    #[test]
    fn leaving_oneself_is_not_news() {
        assert!(partings(
            "me".into(),
            vec![seen("h", &["me", "them"])],
            vec![],
            SyncAccess::Locked
        )
        .is_empty());
    }

    #[test]
    fn someone_joining_is_not_a_parting() {
        assert!(partings(
            "me".into(),
            vec![seen("h", &["me"])],
            vec![seen("h", &["me", "them"])],
            SyncAccess::Free
        )
        .is_empty());
    }
}
