//! How saves travel to the cloud: a bundle is several stored entries (key and value)
//! sent together as one compressed document, versioned like everything stored.
//!
//! - Format 1: deflate of `{"format":1,"entries":[{"key":"..","value":{..}}]}`, each value
//!   being the stored entry's JSON as it is.

use std::io::{Read, Write};

use flate2::{read::DeflateDecoder, write::DeflateEncoder, Compression};
use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;

/// The bundle format written today.
pub const BUNDLE_FORMAT: u32 = 1;

/// How many bytes of entries go in one bundle at most, before compression. Firestore
/// documents hold up to 1 MiB, and compressing never grows JSON this size meaningfully.
pub const BUNDLE_BYTES: usize = 700_000;

/// One stored entry: its key and its bytes.
#[derive(Clone, Debug, PartialEq)]
pub struct Entry {
    pub key: String,
    pub value: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
struct Wire {
    format: u32,
    entries: Vec<WireEntry>,
}

#[derive(Serialize, Deserialize)]
struct WireEntry {
    key: String,
    value: Box<RawValue>,
}

#[derive(Debug, thiserror::Error)]
pub enum BundleError {
    #[error("unreadable bundle: {0}")]
    Unreadable(String),
    #[error("bundle has format {0}, newer than this app understands")]
    TooNew(u32),
}

/// Whether the entry can travel in a bundle: every save is stored as JSON; anything else
/// is damaged and stays where it is.
pub fn sendable(entry: &Entry) -> bool {
    serde_json::from_slice::<&RawValue>(&entry.value).is_ok()
}

/// The entries as one bundle. Only sendable entries can be bundled.
pub fn encode_bundle(entries: &[Entry]) -> Vec<u8> {
    let wire = Wire {
        format: BUNDLE_FORMAT,
        entries: entries
            .iter()
            .map(|entry| WireEntry {
                key: entry.key.clone(),
                value: serde_json::from_slice::<&RawValue>(&entry.value)
                    .expect("only sendable entries are bundled")
                    .to_owned(),
            })
            .collect(),
    };
    let json = serde_json::to_vec(&wire).expect("bundles always serialize");
    let mut deflate = DeflateEncoder::new(Vec::new(), Compression::default());
    deflate.write_all(&json).expect("writing to memory");
    deflate.finish().expect("writing to memory")
}

/// The entries of a bundle.
pub fn decode_bundle(bytes: &[u8]) -> Result<Vec<Entry>, BundleError> {
    #[derive(Deserialize)]
    struct Format {
        format: u32,
    }
    let mut json = Vec::new();
    DeflateDecoder::new(bytes)
        .read_to_end(&mut json)
        .map_err(|e| BundleError::Unreadable(e.to_string()))?;
    let unreadable = |e: serde_json::Error| BundleError::Unreadable(e.to_string());
    match serde_json::from_slice::<Format>(&json)
        .map_err(unreadable)?
        .format
    {
        1 => Ok(serde_json::from_slice::<Wire>(&json)
            .map_err(unreadable)?
            .entries
            .into_iter()
            .map(|entry| Entry {
                key: entry.key,
                value: entry.value.get().as_bytes().to_vec(),
            })
            .collect()),
        newer => Err(BundleError::TooNew(newer)),
    }
}

/// The entries split into bundles of at most `BUNDLE_BYTES` each (an entry bigger than
/// that goes alone).
pub fn into_bundles(entries: Vec<Entry>) -> Vec<Vec<Entry>> {
    let mut bundles: Vec<Vec<Entry>> = Vec::new();
    let mut size = 0;
    for entry in entries {
        let entry_size = entry.key.len() + entry.value.len();
        match bundles.last_mut() {
            Some(bundle) if size + entry_size <= BUNDLE_BYTES => {
                size += entry_size;
                bundle.push(entry);
            }
            _ => {
                size = entry_size;
                bundles.push(vec![entry]);
            }
        }
    }
    bundles
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(key: &str, value: &str) -> Entry {
        Entry {
            key: key.to_string(),
            value: value.as_bytes().to_vec(),
        }
    }

    #[test]
    fn a_bundle_reads_back_the_same_entries_byte_for_byte() {
        let entries = vec![
            entry("changes:a", r#"{"format":2,"changes":[]}"#),
            entry("runs:b", r#"{ "format" : 2 , "changes":[1.50]}"#),
        ];
        assert_eq!(decode_bundle(&encode_bundle(&entries)).unwrap(), entries);
    }

    #[test]
    fn a_damaged_entry_is_not_sent() {
        assert!(!sendable(&entry("changes:a", "not json")));
        assert!(sendable(&entry("changes:a", "{}")));
    }

    #[test]
    fn a_bundle_from_a_newer_app_is_refused_rather_than_misread() {
        let mut deflate = DeflateEncoder::new(Vec::new(), Compression::default());
        deflate.write_all(br#"{"format":9,"entries":[]}"#).unwrap();
        assert!(matches!(
            decode_bundle(&deflate.finish().unwrap()),
            Err(BundleError::TooNew(9))
        ));
    }

    #[test]
    fn many_saves_split_into_bundles_that_each_fit_in_a_cloud_document() {
        let big = format!(r#""{}""#, "x".repeat(300_000));
        let entries: Vec<Entry> = (0..5).map(|n| entry(&format!("k{n}"), &big)).collect();
        let bundles = into_bundles(entries);
        assert_eq!(bundles.len(), 3);
        for bundle in bundles {
            assert!(encode_bundle(&bundle).len() < 1_000_000);
        }
    }
}
