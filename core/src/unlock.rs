//! Who may sync, in a build where sync is a one-time purchase: the household sync unlock.
//!
//! One purchase covers the buyer's Google account (every phone signed in to it) and the
//! household they share with. What the store says this phone bought, what the cloud has
//! recorded for the account, and which members of each household have unlocked are handed
//! in; these rules say whether sync is on, and what the cloud is still missing so the
//! buyer's other phones and household see the unlock too.

/// How sync is had in this build: configuration of the build, not of the user.
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum SyncPlan {
    /// Sync is free for anyone signed in.
    Free,
    /// Sync needs the household sync unlock.
    Unlock,
}

/// What is on sale, and the price shown where the store can't say (a try-out build).
#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct SyncUnlockOffer {
    /// The one-time product's id in the store.
    pub product_id: String,
    /// The price in the smallest unit of `currency` (cents).
    pub try_out_price_minor: u32,
    /// ISO 4217 code of the try-out price.
    pub try_out_currency: String,
}

/// The household sync unlock on sale. The price is a placeholder until it is decided; a
/// real store shows its own.
#[uniffi::export]
pub fn sync_unlock_offer() -> SyncUnlockOffer {
    SyncUnlockOffer {
        product_id: "household_sync".to_string(),
        try_out_price_minor: 299,
        try_out_currency: "USD".to_string(),
    }
}

/// A household the user is in, and which of its members have unlocked sync.
#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct HouseholdUnlocks {
    pub household: String,
    /// Members (by uid) whose unlock the household holds.
    pub unlocked_by: Vec<String>,
}

/// Where the user's unlock stands.
#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct UnlockFacts {
    /// The signed-in user.
    pub uid: String,
    /// The store on this phone says the unlock was bought (with the store's account here).
    pub bought_here: bool,
    /// The cloud holds an unlock for the signed-in account (bought on any phone).
    pub recorded: bool,
    /// The households the user is in.
    pub households: Vec<HouseholdUnlocks>,
}

/// Whether this phone syncs, and why.
#[derive(uniffi::Enum, Clone, Debug, PartialEq, Eq)]
pub enum SyncAccess {
    /// Sync is free in this build.
    Free,
    /// The signed-in account has the unlock.
    Unlocked,
    /// Someone the user shares a household with has the unlock.
    UnlockedByHousehold { household: String },
    /// Nobody has unlocked sync yet: it waits for the purchase.
    Locked,
}

/// Whether sync runs under `plan` for the user described by `facts`.
#[uniffi::export]
pub fn sync_access(plan: SyncPlan, facts: UnlockFacts) -> SyncAccess {
    if plan == SyncPlan::Free {
        return SyncAccess::Free;
    }
    if facts.bought_here || facts.recorded {
        return SyncAccess::Unlocked;
    }
    facts
        .households
        .into_iter()
        .find(|h| !h.unlocked_by.is_empty())
        .map_or(SyncAccess::Locked, |h| SyncAccess::UnlockedByHousehold {
            household: h.household,
        })
}

/// Something the cloud should hold about the user's unlock, and doesn't yet.
#[derive(uniffi::Enum, Clone, Debug, PartialEq, Eq)]
pub enum UnlockRecord {
    /// Record the unlock for the account, so its other phones have it.
    Account,
    /// Mark the user as having unlocked in `household`, so the other member has it.
    Household { household: String },
}

/// What to record in the cloud so that the user's unlock reaches every phone it covers.
/// Only the user's own unlock is passed on: one shared with them stays where it is.
#[uniffi::export]
pub fn unlock_records(facts: UnlockFacts) -> Vec<UnlockRecord> {
    if !facts.bought_here && !facts.recorded {
        return Vec::new();
    }
    let account = (!facts.recorded).then_some(UnlockRecord::Account);
    let households = facts
        .households
        .into_iter()
        .filter(|h| !h.unlocked_by.contains(&facts.uid))
        .map(|h| UnlockRecord::Household {
            household: h.household,
        });
    account.into_iter().chain(households).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn facts(bought_here: bool, recorded: bool, households: &[(&str, &[&str])]) -> UnlockFacts {
        UnlockFacts {
            uid: "me".to_string(),
            bought_here,
            recorded,
            households: households
                .iter()
                .map(|(id, by)| HouseholdUnlocks {
                    household: id.to_string(),
                    unlocked_by: by.iter().map(|u| u.to_string()).collect(),
                })
                .collect(),
        }
    }

    #[test]
    fn a_build_with_free_sync_syncs_without_buying() {
        assert_eq!(
            sync_access(SyncPlan::Free, facts(false, false, &[])),
            SyncAccess::Free
        );
    }

    #[test]
    fn sync_waits_for_the_purchase_until_someone_buys_it() {
        assert_eq!(
            sync_access(SyncPlan::Unlock, facts(false, false, &[("h", &[])])),
            SyncAccess::Locked
        );
    }

    #[test]
    fn buying_on_this_phone_turns_sync_on() {
        assert_eq!(
            sync_access(SyncPlan::Unlock, facts(true, false, &[])),
            SyncAccess::Unlocked
        );
    }

    #[test]
    fn another_phone_on_the_same_account_syncs_without_buying_again() {
        assert_eq!(
            sync_access(SyncPlan::Unlock, facts(false, true, &[])),
            SyncAccess::Unlocked
        );
    }

    #[test]
    fn the_other_person_in_the_household_syncs_on_the_buyers_unlock() {
        assert_eq!(
            sync_access(SyncPlan::Unlock, facts(false, false, &[("h", &["them"])])),
            SyncAccess::UnlockedByHousehold {
                household: "h".to_string()
            }
        );
    }

    #[test]
    fn a_purchase_on_this_phone_is_recorded_for_the_account_and_the_household() {
        assert_eq!(
            unlock_records(facts(true, false, &[("h", &["them"])])),
            vec![
                UnlockRecord::Account,
                UnlockRecord::Household {
                    household: "h".to_string()
                }
            ]
        );
    }

    #[test]
    fn joining_a_household_after_buying_brings_the_unlock_along() {
        assert_eq!(
            unlock_records(facts(false, true, &[("h", &[])])),
            vec![UnlockRecord::Household {
                household: "h".to_string()
            }]
        );
    }

    #[test]
    fn an_unlock_already_everywhere_needs_nothing_more() {
        assert!(unlock_records(facts(true, true, &[("h", &["me"])])).is_empty());
    }

    #[test]
    fn an_unlock_shared_by_the_household_is_not_passed_on_as_ones_own() {
        assert!(unlock_records(facts(false, false, &[("h", &["them"])])).is_empty());
    }
}
