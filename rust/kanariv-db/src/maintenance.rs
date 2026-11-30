//! `src/db/maintenance.cpp`: reconciling library rows against the filesystem.
//!
//! The rule that shapes this file is that a pass may only delete what it positively failed to
//! find. A path it could not check -- a filesystem error, a path the platform cannot represent --
//! is `Unknown`, and an `Unknown` row is neither reported nor pruned. Files are never deleted;
//! only rows are.

use std::io::ErrorKind;
use std::path::Path;

use crate::error::DbError;
use crate::model::TrackRow;
use crate::{Result, Store};

/// `PathState`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PathState {
    /// A regular file is there.
    Present,
    /// Nothing is there, and the filesystem said so cleanly.
    Missing,
    /// The check itself failed, so no conclusion is drawn.
    Unknown,
}

/// `classifyPath`: an empty stored path is missing because no file can be named by it, and
/// anything short of a clean negative is `Unknown`.
///
/// Rust's `Path` is the wide path on Windows, so the UTF-8 round trip the C++ needs
/// (`pathFromUtf8`) costs nothing here and cannot silently lose a character.
#[must_use]
pub fn classify_path(path: &str) -> PathState {
    if path.is_empty() {
        return PathState::Missing;
    }
    match Path::new(path).metadata() {
        Ok(meta) if meta.is_file() => PathState::Present,
        Ok(_) => PathState::Missing,
        // `is_regular_file` answers "not there" for a missing parent directory too, which is
        // what `isAbsenceError` covers with the raw Windows codes 2 and 3.
        Err(err) if matches!(err.kind(), ErrorKind::NotFound | ErrorKind::NotADirectory) => {
            PathState::Missing
        }
        Err(_) => PathState::Unknown,
    }
}

/// `types::LibraryMaintenanceReport`, with the group vectors already reduced to the two counts
/// the wire carries.
#[derive(Clone, Debug, Default)]
pub struct MaintenanceReport {
    /// Rows examined (`tracks_checked`).
    pub tracks_checked: u64,
    /// Rows whose files are gone (`missing_tracks`).
    pub missing_tracks: Vec<TrackRow>,
    /// Paths held by more than one row (`duplicate_groups`).
    pub duplicate_groups: u64,
    /// Redundant rows inside those paths (`duplicateTracks()`).
    pub duplicate_tracks: u64,
}

impl Store {
    /// `libraryReport`: a read-only pass over one library's rows.
    ///
    /// # Errors
    /// `InvalidArg` for a non-positive library, `NotFound` for a library the table does not
    /// hold, otherwise the store's own error.
    pub fn library_report(&self, library_id: i64) -> Result<MaintenanceReport> {
        if library_id <= 0 {
            return Err(DbError::invalid_arg("invalid library id"));
        }
        let known = self
            .list_libraries()?
            .into_iter()
            .any(|library| library.id == library_id);
        if !known {
            return Err(DbError::not_found("library not found"));
        }
        // The C++ builds the same `TrackQuery` with nothing but `library_id`, which is
        // `ORDER BY id` over that library, so the missing list comes back in row order.
        let rows = self.list_tracks(Some(library_id))?;
        let mut report = MaintenanceReport::default();
        let mut per_path: std::collections::HashMap<String, u64> = std::collections::HashMap::new();
        for row in rows {
            report.tracks_checked += 1;
            if classify_path(&row.path) == PathState::Missing {
                report.missing_tracks.push(row.clone());
            }
            if !row.path.is_empty() {
                *per_path.entry(row.path).or_insert(0) += 1;
            }
        }
        for count in per_path.values().filter(|count| **count > 1) {
            report.duplicate_groups += 1;
            report.duplicate_tracks += count - 1;
        }
        Ok(report)
    }

    /// `libraryApplyMaintenance` with `prune_missing` set, the only option the command asks for.
    /// A dry run reports and changes nothing.
    ///
    /// # Errors
    /// As [`Store::library_report`], plus whatever a `DELETE` reports.
    pub fn apply_maintenance(&self, library_id: i64, dry_run: bool) -> Result<MaintenanceReport> {
        let report = self.library_report(library_id)?;
        if dry_run {
            return Ok(report);
        }
        for row in &report.missing_tracks {
            // Re-check before deleting: the report may be stale, and a path that cannot be
            // represented must never cost a row.
            if classify_path(&row.path) != PathState::Missing {
                continue;
            }
            self.delete_track(row.id)?;
        }
        Ok(report)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    #[test]
    fn a_classifiable_path_is_present_missing_or_unchecked() {
        let dir = std::env::temp_dir().join(format!("kanariv-db-missing-{}", std::process::id()));
        fs::create_dir_all(&dir).expect("dir");
        let file = dir.join("one.wav");
        fs::write(&file, "x").expect("file");
        assert_eq!(classify_path(&file.to_string_lossy()), PathState::Present);
        assert_eq!(
            classify_path(&dir.join("absent.wav").to_string_lossy()),
            PathState::Missing,
            "a missing file inside a real directory"
        );
        assert_eq!(
            classify_path("C:/kanariv-no-such-directory/x.wav"),
            PathState::Missing,
            "a missing parent is absence, not a failure to check (os error 3)"
        );
        assert_eq!(
            classify_path(&dir.join("gone").to_string_lossy()),
            PathState::Missing,
            "an absent name inside a real directory"
        );
        assert_eq!(
            classify_path(&dir.to_string_lossy()),
            PathState::Missing,
            "a directory is not a regular file"
        );
        assert_eq!(
            classify_path(&format!("{}\0truncated", dir.to_string_lossy())),
            PathState::Unknown,
            "a path the OS will not name is not evidence of absence"
        );
        assert_eq!(classify_path(""), PathState::Missing);
        let _ = fs::remove_dir_all(&dir);
    }

    fn seeded(root: &std::path::Path, paths: &[String]) -> Store {
        let _ = fs::remove_dir_all(root);
        fs::create_dir_all(root).expect("root");
        let store = Store::open(root.join("library.db")).expect("store");
        for (index, path) in paths.iter().enumerate() {
            let mut fingerprint = [0_u8; 32];
            for (slot, byte) in fingerprint.iter_mut().zip(path.bytes()) {
                *slot = byte;
            }
            // `tracks.fingerprint` is unique, so two rows sharing a path -- the duplicate case
            // this pass reports -- have to differ somewhere else.
            fingerprint[31] = u8::try_from(index).unwrap_or(u8::MAX);
            store
                .insert_track(&TrackRow {
                    path: path.clone(),
                    title: format!("t{index}"),
                    fingerprint,
                    ..TrackRow::default()
                })
                .expect("insert");
        }
        store
    }

    #[test]
    fn a_report_counts_missing_rows_and_redundant_duplicates() {
        let root = std::env::temp_dir().join(format!("kanariv-db-report-{}", std::process::id()));
        // Paths no other test touches: these files are absent by name, and a sibling test that
        // creates and removes its own would race the classification.
        let shared = "C:/kanariv-report-shared.wav".to_string();
        let present = root.join("here.wav").to_string_lossy().into_owned();
        let store = seeded(
            &root,
            &[
                present.clone(),
                "C:/kanariv-report-absent.wav".to_string(),
                shared.clone(),
                shared,
                String::new(),
            ],
        );
        // Seeding wipes the root, so the one file that exists is created after it.
        fs::write(&present, "x").expect("file");
        let report = store.library_report(1).expect("report");
        assert_eq!(report.tracks_checked, 5);
        let _ = fs::remove_file(&present);
        assert_eq!(
            report
                .missing_tracks
                .iter()
                .map(|row| row.id)
                .collect::<Vec<_>>(),
            vec![2, 3, 4, 5],
            "row order, and the empty path counts as missing"
        );
        assert_eq!(report.duplicate_groups, 1);
        assert_eq!(
            report.duplicate_tracks, 1,
            "two rows on one path is one redundant row"
        );
    }

    #[test]
    fn a_dry_run_deletes_nothing_and_a_prune_keeps_what_it_cannot_check() {
        let root = std::env::temp_dir().join(format!("kanariv-db-prune-{}", std::process::id()));
        fs::create_dir_all(&root).expect("temp dir");
        let absent = root
            .join("kanariv-prune-here.wav")
            .to_string_lossy()
            .replace('\\', "/");
        let gone = root
            .join("kanariv-prune-gone.wav")
            .to_string_lossy()
            .replace('\\', "/");
        let store = seeded(&root, &[absent.clone(), gone.clone()]);
        let report = store.apply_maintenance(1, true).expect("dry run");
        assert_eq!(report.missing_tracks.len(), 2);
        assert_eq!(
            store.list_tracks(None).expect("rows").len(),
            2,
            "nothing pruned"
        );

        // One of the two files reappears before the real pass. `libraryApplyMaintenance` reports
        // first and prunes from that report, so the revived row is neither counted nor deleted.
        fs::write(&absent, "x").expect("file");
        let report = store.apply_maintenance(1, false).expect("prune");
        assert_eq!(
            report
                .missing_tracks
                .iter()
                .map(|row| row.path.clone())
                .collect::<Vec<_>>(),
            vec![gone.clone()],
            "the report is the state the pass found"
        );
        let left = store.list_tracks(None).expect("rows");
        assert_eq!(
            left.iter().map(|row| row.path.clone()).collect::<Vec<_>>(),
            vec![absent.clone()],
            "the row whose file came back is the one that stayed"
        );
        let _ = fs::remove_file(&absent);
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn an_unknown_library_is_not_found_and_an_id_below_one_is_an_argument() {
        let root = std::env::temp_dir().join(format!("kanariv-db-ids-{}", std::process::id()));
        let store = seeded(&root, &[]);
        assert!(
            matches!(
                store.library_report(0),
                Err(DbError::InvalidArg(ref m)) if m == "invalid library id"
            ),
            "the id check is the pass's own, with the message the C++ carries"
        );
        assert!(
            matches!(
                store.library_report(9),
                Err(DbError::NotFound(ref m)) if m == "library not found"
            ),
            "a library the table does not hold is not a pass over nothing"
        );
        let _ = fs::remove_dir_all(&root);
    }
}
