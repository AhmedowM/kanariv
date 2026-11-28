//! The media commands: `library add`.
//!
//! `dispatch_library.cpp`'s `handle(LibraryAdd)`, with the same split the tag writes ended
//! with: the file is *read* here — extension gate in `kanariv-media`, tag text in
//! `kanariv-tag` over `lofty` — and only the measurement the audio side owns crosses the
//! bridge. [`kanariv_core_bridge`] is not imported directly: the daemon's `tag_probe` is the
//! same `probe_row` call, and it already turns the C++'s code and message into a `WireError`.
//!
//! The order is the C++'s. A row is inserted with the fingerprint the probe returned, so a
//! file the probe refused never becomes a row; a directory walk ignores a per-file failure
//! because the C++ counts only successes and answers `Empty` either way.
//!
//! Without an attached core the whole family answers `Unsupported`, as the tag writes do: the
//! extension gate and the tag text would be real, but the fingerprint, the size, the mtime and
//! the probe-derived audio columns would be invented, and `library add` exists to record them.

use std::path::{Path, PathBuf};

use kanariv_ipc::{Command, Dispatch, StatusCode, WireError};

use crate::dispatch::{reply, Daemon};
use crate::tags::Request;

pub(crate) fn dispatch(daemon: &Daemon, command: &Command) -> Dispatch {
    match command {
        Command::LibraryAdd { path, recursive } => library_add(daemon, path, *recursive),
        other => unreachable!("media::dispatch got an unowned command: {other:?}"),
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
