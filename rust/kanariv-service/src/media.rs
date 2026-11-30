//! The media commands: `library add`, `library scan`, and `library analyze`.
//!
//! `dispatch_library.cpp`'s file-discovery and loudness handlers, with the same split the tag
//! writes ended with: Rust owns the walk, tag text, album grouping, EBU R128 album integration,
//! and rows, while the C++ probe owns the fingerprint, stat, `FFmpeg` audio columns, and
//! per-file `FFmpeg` loudness decode. [`kanariv_core_bridge`] is not imported directly: the
//! daemon's probe/loudness methods already turn its code into a `WireError`.
//!
//! A configured scan uses the C++ scanner's deduplication, metadata merge and 500-row batches;
//! an unmatched root uses its insert-only fallback. Without an attached core all three answer
//! `Unsupported`, because none can produce a fingerprint or loudness measurement the audio side
//! actually measured.

use std::collections::BTreeMap;
use std::fs::ReadDir;
use std::path::{Path, PathBuf};

use kanariv_ipc::{Command, Dispatch, Reply, StatusCode, WireError};

use crate::dispatch::{reply, Daemon};
use crate::reads::db_error;
use crate::tags::Request;

pub(crate) fn dispatch(daemon: &Daemon, command: &Command) -> Dispatch {
    match command {
        Command::LibraryAdd { path, recursive } => library_add(daemon, path, *recursive),
        Command::LibraryScan { path, full_hash } => {
            library_scan(daemon, path.as_deref(), *full_hash)
        }
        Command::LibraryAnalyze {
            library_id,
            reanalyze,
        } => library_analyze(daemon, *library_id, *reanalyze),
        other => unreachable!("media::dispatch got an unowned command: {other:?}"),
    }
}

/// `handle(LibraryScan)`: a matching library root gets the configured scanner's upsert
/// semantics; every other root gets the insert-only fallback.
fn library_scan(daemon: &Daemon, path: Option<&str>, full_hash: bool) -> Dispatch {
    if !daemon.has_probe() {
        return Err(unported());
    }
    let root = if let Some(path) = path {
        PathBuf::from(path)
    } else {
        let db = &daemon.options().db_path;
        let parent = db
            .parent()
            .filter(|parent| !parent.as_os_str().is_empty())
            .map_or_else(std::env::current_dir, |parent| Ok(parent.to_path_buf()))
            .unwrap_or_else(|_| PathBuf::from("."));
        parent.join("music")
    };
    let library = {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        store.list_libraries().ok().and_then(|libraries| {
            libraries
                .into_iter()
                .find(|library| Path::new(&library.path) == root)
        })
    };
    match library {
        Some(library) => configured_scan(daemon, &library, &root, full_hash),
        None => direct_scan(daemon, &root, full_hash),
    }
}

fn configured_scan(
    daemon: &Daemon,
    library: &kanariv_db::Library,
    root: &Path,
    full_hash: bool,
) -> Dispatch {
    if !root.exists() {
        return Err(WireError::new(StatusCode::NotFound, "path not found"));
    }
    let root_text = generic_of(root);
    daemon.log().info(&format!(
        "scan started root={root_text} mode={}",
        mode_name(full_hash)
    ));
    let before = {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        store.count_tracks().unwrap_or(0)
    };
    let mut totals = kanariv_db::ScanTotals::default();
    let mut batch = Vec::with_capacity(500);
    let mut files = ScanFiles::new(root, daemon, true);
    for file in files.by_ref() {
        let generic = generic_of(&file);
        match measure_file(daemon, &generic, full_hash) {
            Ok(row) if row.fingerprint == [0; 32] => {
                totals.scanned += 1;
                totals.failed += 1;
                daemon.log().error(&format!(
                    "scan: refusing to store all-zero fingerprint file={generic}"
                ));
            }
            Ok(row) => batch.push(row),
            Err(error) => {
                totals.failed += 1;
                daemon.log().warn(&format!(
                    "scan skipped file={generic} reason={}",
                    error.message
                ));
            }
        }
        if batch.len() == 500 {
            merge_totals(&mut totals, persist_batch(daemon, library.id, &batch)?);
            batch.clear();
        }
    }
    if !batch.is_empty() {
        merge_totals(&mut totals, persist_batch(daemon, library.id, &batch)?);
    }
    totals.failed += files.skipped;
    let after = {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        store.count_tracks().unwrap_or(before)
    };
    daemon.log().info(&format!(
        "scan finished root={root_text} scanned={} added={} updated={} failed={}",
        totals.scanned, totals.added, totals.updated, totals.failed
    ));
    {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        if let Err(error) = store.touch_library(library.id) {
            daemon
                .log()
                .warn(&format!("scan: recording last_scanned failed: {error}"));
        }
    }
    reply(&Reply::ScanReport {
        added: after.saturating_sub(before),
    })
}

fn direct_scan(daemon: &Daemon, root: &Path, full_hash: bool) -> Dispatch {
    const DIRECT_BATCH_SIZE: usize = 64;
    let root_text = generic_of(root);
    daemon.log().info(&format!(
        "scan started root={root_text} mode={} (direct)",
        mode_name(full_hash)
    ));
    let mut added = 0_u64;
    let mut seen = 0_u64;
    let mut pending: Vec<(String, kanariv_db::TrackRow)> = Vec::with_capacity(DIRECT_BATCH_SIZE);
    let flush_direct = |pending: &mut Vec<(String, kanariv_db::TrackRow)>,
                        added: &mut u64|
     -> Result<(), WireError> {
        if pending.is_empty() {
            return Ok(());
        }
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        store
            .transaction(|| {
                for (generic, row) in pending.drain(..) {
                    if store.find_by_path(&generic).is_ok_and(|existing| {
                        existing.size == row.size && existing.mtime == row.mtime
                    }) {
                        continue;
                    }
                    match store.insert_track(&row) {
                        Ok(_) => *added += 1,
                        Err(error) => daemon
                            .log()
                            .warn(&format!("scan insert failed file={generic} err={error}")),
                    }
                }
                Ok(())
            })
            .map_err(db_error)
    };
    for file in ScanFiles::new(root, daemon, false) {
        let generic = generic_of(&file);
        let Ok(row) = measure_file(daemon, &generic, full_hash) else {
            continue;
        };
        if row.fingerprint == [0; 32] {
            continue;
        }
        seen += 1;
        pending.push((generic, row));
        if pending.len() >= DIRECT_BATCH_SIZE {
            flush_direct(&mut pending, &mut added)?;
        }
    }
    flush_direct(&mut pending, &mut added)?;
    daemon.log().info(&format!(
        "scan finished root={root_text} scanned={seen} added={added}"
    ));
    reply(&Reply::ScanReport { added })
}

fn persist_batch(
    daemon: &Daemon,
    library_id: i64,
    batch: &[kanariv_db::TrackRow],
) -> Result<kanariv_db::ScanTotals, WireError> {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.apply_scan_batch(batch, library_id).map_err(db_error)
}

fn merge_totals(total: &mut kanariv_db::ScanTotals, batch: kanariv_db::ScanTotals) {
    total.scanned += batch.scanned;
    total.added += batch.added;
    total.updated += batch.updated;
    total.failed += batch.failed;
}

fn measure_file(
    daemon: &Daemon,
    generic_path: &str,
    full_hash: bool,
) -> Result<kanariv_db::TrackRow, WireError> {
    let measured = daemon
        .scan_probe(generic_path, full_hash)
        .expect("has_probe() answered for the core")?;
    let tags = if measured.metadata_ok {
        kanariv_tag::read(Path::new(generic_path)).unwrap_or_default()
    } else {
        kanariv_tag::ReadFields::default()
    };
    Ok(kanariv_db::TrackRow {
        path: generic_path.to_string(),
        fingerprint: measured.fingerprint,
        size: measured.size,
        mtime: measured.mtime,
        duration: measured.duration,
        sample_rate: measured.sample_rate,
        channels: measured.channels,
        bitrate: measured.bitrate,
        title: tags.title,
        artist: tags.artist,
        album: tags.album,
        album_artist: tags.album_artist,
        genre: tags.genre,
        year: tags.year,
        track_num: tags.track,
        disc_num: tags.disc,
        ..Default::default()
    })
}

fn mode_name(full_hash: bool) -> &'static str {
    if full_hash {
        "full"
    } else {
        "sampled"
    }
}

/// Lazy pre-order walk matching `recursive_directory_iterator`: directory symlinks are not
/// followed, while a symlink to a regular file is still a candidate.
struct ScanFiles<'a> {
    stack: Vec<ReadDir>,
    daemon: &'a Daemon,
    report: bool,
    skipped: u64,
}

impl<'a> ScanFiles<'a> {
    fn new(root: &'a Path, daemon: &'a Daemon, report: bool) -> Self {
        let mut out = Self {
            stack: Vec::new(),
            daemon,
            report,
            skipped: 0,
        };
        match std::fs::read_dir(root) {
            Ok(entries) => out.stack.push(entries),
            Err(error) => {
                out.walk_error(root, &error);
                out.stack.clear();
            }
        }
        out
    }

    fn walk_error(&self, path: &Path, error: &std::io::Error) {
        if self.report {
            self.daemon
                .log()
                .error(&format!("scan walk error: {} ({error})", generic_of(path)));
        }
    }

    fn skipped(&mut self, path: &Path, error: &std::io::Error) {
        self.skipped += 1;
        if self.report {
            self.daemon.log().warn(&format!(
                "scan skipped file={} reason={error}",
                generic_of(path)
            ));
        }
    }
}

impl Iterator for ScanFiles<'_> {
    type Item = PathBuf;

    fn next(&mut self) -> Option<Self::Item> {
        loop {
            let step = self.stack.last_mut()?.next();
            let entry = match step {
                Some(Ok(entry)) => entry,
                Some(Err(error)) => {
                    self.walk_error(Path::new(""), &error);
                    self.stack.clear();
                    continue;
                }
                None => {
                    self.stack.pop();
                    continue;
                }
            };
            let path = entry.path();
            let kind = match entry.file_type() {
                Ok(kind) => kind,
                Err(error) => {
                    self.skipped(&path, &error);
                    continue;
                }
            };
            if kind.is_dir() {
                match std::fs::read_dir(&path) {
                    Ok(entries) => self.stack.push(entries),
                    Err(error) => {
                        self.walk_error(&path, &error);
                        self.stack.clear();
                    }
                }
                continue;
            }
            let regular = if kind.is_symlink() {
                match entry.metadata() {
                    Ok(meta) => meta.is_file(),
                    Err(error) => {
                        self.skipped(&path, &error);
                        continue;
                    }
                }
            } else {
                kind.is_file()
            };
            if regular && kanariv_media::has_audio_extension(&path) {
                return Some(path);
            }
        }
    }
}

/// `handle(LibraryAdd)`: one file, or a walk of a directory, then `Empty`.
fn library_add(daemon: &Daemon, path: &str, recursive: bool) -> Dispatch {
    if path.is_empty() {
        return Err(invalid("library add: missing path"));
    }
    let root = PathBuf::from(path);
    if !root.exists() {
        return Err(WireError::new(
            StatusCode::NotFound,
            format!("path not found: {path}"),
        ));
    }
    // After the path checks, so a client that named a file that is not there still hears that
    // first: the C++ has no mode without a probe, so this ordering is only ever Rust's own.
    if !daemon.has_probe() {
        return Err(unported());
    }
    if root.is_file() {
        // The row is recorded in the generic spelling either way, because that is what
        // `pathToUtf8` writes: a client that passes backslashes gets forward slashes back.
        let generic = generic_of(&root);
        add_file(daemon, &generic)?;
        return reply(&kanariv_ipc::Reply::Empty);
    }
    if root.is_dir() {
        // The count is the C++'s `added`, which nothing in the reply reports; walking in the
        // OS's order keeps the rows the walk inserts in the same sequence both sides use.
        for file in walk(&root, recursive) {
            let generic = generic_of(&file);
            // A failure here is invisible on the wire, so it goes to the log the C++ writes
            // nothing for -- the C++ skips silently and a Rust refusal would look like one.
            if let Err(error) = add_file(daemon, &generic) {
                daemon.log().warn(&format!(
                    "library add skipped file={generic} err={}",
                    error.message
                ));
            }
        }
        return reply(&kanariv_ipc::Reply::Empty);
    }
    Err(invalid(format!("not a file or directory: {path}")))
}

/// `addSingleFile`: the extension gate, then the row.
///
/// The gate belongs to `library add` alone. `ensureLibraryTrack`, which is the same builder the
/// `queue add`/`playlist add` path of a new file uses, has none: those branches reach here only
/// after the caller has already decided the path names an audio file.
fn add_file(daemon: &Daemon, generic_path: &str) -> Result<(), WireError> {
    if !kanariv_media::has_audio_extension(Path::new(generic_path)) {
        return Err(WireError::new(
            StatusCode::Unsupported,
            format!("unsupported file type: {generic_path}"),
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    ensure_track(daemon, store, generic_path).map(|_| ())
}

/// `ensureLibraryTrack`: measure the file, read its tags, insert the row, and hand back what
/// the library ended up with -- the new one, or the duplicate the insert refused for.
///
/// The returned row carries its id, which is what the queue path needs; `library add` discards
/// it. The probe comes before the tag read because the C++ propagates its failure first, and a
/// file the core cannot measure must not become a row.
pub(crate) fn ensure_track(
    daemon: &Daemon,
    store: &kanariv_db::Store,
    generic_path: &str,
) -> Result<kanariv_db::TrackRow, WireError> {
    // The probe first, because the C++ propagates its failure before it builds a row.
    let measured = daemon
        .tag_probe(&Request {
            path: generic_path.to_string(),
            ..Default::default()
        })
        .expect("has_probe() answered for the core")?;

    // Tag text is lofty's, which is what Phase E's swap asked for: a row added by this daemon
    // reads its text from the same Rust writer that edits it later.
    let tags = kanariv_tag::read(Path::new(generic_path)).unwrap_or_default();
    let row = kanariv_db::TrackRow {
        path: generic_path.to_string(),
        fingerprint: measured.fingerprint,
        size: measured.size,
        mtime: measured.mtime,
        duration: measured.duration,
        sample_rate: measured.sample_rate,
        channels: measured.channels,
        bitrate: measured.bitrate,
        title: tags.title,
        artist: tags.artist,
        album: tags.album,
        album_artist: tags.album_artist,
        genre: tags.genre,
        year: tags.year,
        track_num: tags.track,
        disc_num: tags.disc,
        ..Default::default()
    };
    match store.insert_track(&row) {
        Ok(id) => Ok(kanariv_db::TrackRow { id, ..row }),
        // A duplicate is not a failure to the C++: it is the row the library already had.
        Err(kanariv_db::DbError::AlreadyExists(_)) => store
            .find_by_fingerprint(&row.fingerprint)
            .or_else(|_| store.find_by_path(&row.path))
            .map_err(crate::reads::db_error),
        Err(error) => Err(crate::reads::db_error(error)),
    }
}

/// `recursive_directory_iterator` with `skip_permission_denied`, or a flat
/// `directory_iterator`: unreadable entries are dropped rather than ending the walk.
///
/// Pre-order, because that is what the C++ iterator is: a subdirectory's files arrive between
/// the entries that surround it, so the rows the walk creates get ids in that interleaved
/// order. Deferring directories would put them last and renumber the library.
fn walk(root: &Path, recursive: bool) -> Vec<PathBuf> {
    let mut files = Vec::new();
    collect(root, recursive, 0, &mut files);
    files
}

fn collect(dir: &Path, recursive: bool, depth: usize, files: &mut Vec<PathBuf>) {
    // A depth guard, not a cap on real libraries: the walk is driven by a client path, and a
    // reparse-point loop descends until the stack gives out before anything else does.
    if depth > 32 {
        return;
    }
    let Ok(entries) = std::fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let child = entry.path();
        let Ok(meta) = child.symlink_metadata() else {
            continue;
        };
        if meta.is_dir() {
            if recursive {
                collect(&child, true, depth + 1, files);
            }
        } else if meta.is_file() {
            files.push(child);
        }
    }
}

/// The stored spelling: `pathToUtf8` is `generic_u8string`, so a row is recorded with forward
/// slashes even on Windows, where `read_dir` yields backslashes and a client may pass either.
pub(crate) fn generic_of(path: &Path) -> String {
    let rendered = path.to_string_lossy();
    if cfg!(windows) {
        rendered.replace('\\', "/")
    } else {
        rendered.into_owned()
    }
}

fn invalid(message: impl Into<String>) -> WireError {
    WireError::new(StatusCode::InvalidArg, message)
}

/// The refusal of a daemon with no core: the row would carry numbers nobody measured.
fn unported() -> WireError {
    WireError::new(
        StatusCode::Unsupported,
        "not ported yet: this command needs the audio core's file probe",
    )
}

/// `handle(LibraryAnalyze)`: measures per-track and album `ReplayGain` 2.0 gains.
fn library_analyze(daemon: &Daemon, library_id: Option<i64>, reanalyze: bool) -> Dispatch {
    if !daemon.has_probe() {
        return Err(unported());
    }
    let filter = library_id.filter(|&id| id != 0);
    let listed = {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        store.list_tracks(filter).map_err(db_error)?
    };

    let tracks = listed.len() as i64;
    let mut groups: BTreeMap<String, Vec<kanariv_db::TrackRow>> = BTreeMap::new();
    for track in listed {
        groups
            .entry(analyze_group_key(&track))
            .or_default()
            .push(track);
    }

    let mut analyzed = 0_i64;
    let mut failed = 0_i64;
    let mut skipped = 0_i64;

    for members in groups.values() {
        let needs_work = reanalyze || members.iter().any(|track| !already_analyzed(track));
        if !needs_work {
            skipped += members.len() as i64;
            continue;
        }

        let mut measured: Vec<(&kanariv_db::TrackRow, f64)> = Vec::with_capacity(members.len());
        let mut album_energies: Vec<f64> = Vec::new();
        let mut album_true_peak = f64::NEG_INFINITY;
        let mut group_complete = true;

        for track in members {
            match daemon.analyze_loudness(&track.path) {
                Ok(measurement) => {
                    measured.push((track, measurement.gain_db));
                    album_energies.extend_from_slice(&measurement.block_energies);
                    if measurement.true_peak_dbtp > album_true_peak {
                        album_true_peak = measurement.true_peak_dbtp;
                    }
                }
                Err(error) => {
                    group_complete = false;
                    failed += 1;
                    daemon.log().warn(&format!(
                        "analyze failed track={} err={}",
                        track.path, error.message
                    ));
                }
            }
        }

        let album_gain_db = if group_complete {
            let album_lufs = kanariv_media::loudness::integrated_loudness(&album_energies);
            kanariv_media::loudness::replay_gain_db(album_lufs, album_true_peak)
        } else {
            0.0
        };

        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        store
            .transaction(|| {
                for (track, track_gain_db) in measured {
                    // Preserve the previous album gain when any group member failed so a later pass
                    // recomputes the whole album rather than persisting a partial measurement.
                    let album_value = if group_complete {
                        album_gain_db
                    } else {
                        track.replay_gain_album
                    };
                    match store.set_replay_gain(track.id, track_gain_db, album_value) {
                        Ok(()) => analyzed += 1,
                        Err(error) => {
                            failed += 1;
                            daemon.log().warn(&format!(
                                "analyze: storing gain failed track={} err={error}",
                                track.path
                            ));
                        }
                    }
                }
                Ok(())
            })
            .map_err(db_error)?;
    }

    daemon.log().info(&format!(
        "analyze finished tracks={tracks} analyzed={analyzed} failed={failed} skipped={skipped}"
    ));

    reply(&Reply::AnalyzeReport {
        tracks,
        analyzed,
        failed,
        skipped,
    })
}

fn analyze_group_key(track: &kanariv_db::TrackRow) -> String {
    if track.album.is_empty() {
        return format!("track:{}", track.id);
    }
    let artist = if track.album_artist.is_empty() {
        &track.artist
    } else {
        &track.album_artist
    };
    format!("{artist}\x1f{}", track.album)
}

fn already_analyzed(track: &kanariv_db::TrackRow) -> bool {
    track.replay_gain_track != 0.0 && track.replay_gain_album != 0.0
}
