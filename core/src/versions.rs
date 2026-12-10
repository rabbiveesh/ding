//! Two versions of one thing: when the same field (or whether it is deleted) was changed
//! on two devices that hadn't seen each other's change, the log keeps both. The newest
//! shows straight away; these are the choices the user settles it with. Any kind of
//! record works the same way.

use change_graph::{merge, Change, Edit, Record, RecordEdit};

use crate::error::UserFacing;

/// One of the competing versions: the change that made it, and the record as it would be
/// with that change (none: deleted).
pub struct Choice<R> {
    pub change_id: String,
    pub record: Option<R>,
}

/// One record's competing versions of one field, newest first.
pub struct Clash<R: Record> {
    pub record_id: String,
    /// The field the versions differ in; none: whether it is deleted.
    pub field: Option<R::Field>,
    pub choices: Vec<Choice<R>>,
}

/// Every unsettled clash in the log. A deleted record's only clash that matters is
/// whether it is deleted.
pub fn clashes<R: Record + Clone>(changes: &[Change<R::Edit>]) -> Vec<Clash<R>> {
    merge::<R>(changes)
        .into_iter()
        .flat_map(|merged| {
            let deleted = merged.deleted;
            let record = merged.record;
            let record_id = merged.id;
            merged
                .clashes
                .into_iter()
                .filter(|clash| !deleted || matches!(clash[0].edit, Edit::Deleted(_)))
                .map(|clash| Clash {
                    record_id: record_id.clone(),
                    field: match &clash[0].edit {
                        Edit::Set(edit) => Some(R::field(edit)),
                        Edit::Deleted(_) => None,
                    },
                    choices: clash
                        .into_iter()
                        .map(|change| Choice {
                            record: match &change.edit {
                                Edit::Set(edit) => {
                                    let mut version = record.clone();
                                    version.apply(edit);
                                    Some(version)
                                }
                                Edit::Deleted(true) => None,
                                Edit::Deleted(false) => Some(record.clone()),
                            },
                            change_id: change.id,
                        })
                        .collect(),
                })
                .collect::<Vec<_>>()
        })
        .collect()
}

/// A version as the app shows it.
pub struct Version<T> {
    pub change_id: String,
    pub record: Option<T>,
}

impl<R: Record> Clash<R> {
    /// The clash in terms of what the app shows, `finish` turning a record part-way through
    /// the log into one. None if a version isn't a whole record yet.
    pub fn finished<T>(
        self,
        finish: impl Fn(R, String) -> Option<T>,
    ) -> Option<(String, Vec<Version<T>>)> {
        let record_id = self.record_id;
        let versions = self
            .choices
            .into_iter()
            .map(|choice| match choice.record {
                Some(record) => finish(record, record_id.clone()).map(|t| Version {
                    change_id: choice.change_id,
                    record: Some(t),
                }),
                None => Some(Version {
                    change_id: choice.change_id,
                    record: None,
                }),
            })
            .collect::<Option<Vec<_>>>()?;
        Some((record_id, versions))
    }
}

/// Records deleted on one device while another was still changing them, as they were
/// last: the user decides whether they stay deleted.
pub fn deleted_while_edited<R: Record>(changes: &[Change<R::Edit>]) -> Vec<(String, R)> {
    merge::<R>(changes)
        .into_iter()
        .filter(|merged| merged.deleted && merged.deleted_while_edited)
        .map(|merged| (merged.id, merged.record))
        .collect()
}

/// The version the user picked is gone (it was never in this log).
#[derive(Debug, thiserror::Error, PartialEq)]
#[error("no change {0} to settle on")]
pub struct UnknownVersion(pub String);

impl UserFacing for UnknownVersion {
    fn user_message(&self) -> String {
        "That version is no longer there. Please look again.".to_string()
    }
}

/// The edit that settles a clash on the version change `change_id` made: the same edit
/// again, now made after both versions, so it replaces them.
pub fn settle_edit<E: Clone>(
    changes: &[Change<E>],
    change_id: &str,
) -> Result<RecordEdit<E>, UnknownVersion> {
    changes
        .iter()
        .find(|c| c.id == change_id)
        .map(|c| RecordEdit {
            record_id: c.record_id.clone(),
            edit: c.edit.clone(),
        })
        .ok_or_else(|| UnknownVersion(change_id.to_string()))
}

/// The edit that brings back a deleted record.
pub fn restore_edit<E>(record_id: &str) -> RecordEdit<E> {
    RecordEdit {
        record_id: record_id.to_string(),
        edit: Edit::Deleted(false),
    }
}
