//! The tag writes: `tag edit` and `tag batch`.
//!
//! `dispatch_tag.cpp`'s two handlers, split the way the plan splits them: the file is
//! rewritten here in Rust by [`kanariv_tag`] over `lofty`, and the core is asked only for
//! what belongs to the audio side — the re-measurement (a BLAKE3 pass and an `FFmpeg`
//! probe) and the release/reopen of a track that is playing. The order is the C++ one and
//! it is not arbitrary — the file is written before the row, so a failed write leaves the
//! database agreeing with the bytes on disk, and a track that is playing is released before
//! the write and reopened after it, on every failure path.
//!
//! With no core attached the whole family still answers `Unsupported`: without it the row
//! would be persisted with numbers that were never re-read, and a playing track would be
//! left without its file handles.

use std::path::Path;

use kanariv_ipc::{Command, Dispatch, StatusCode, TagBatchEditEntryResult, WireError};

use crate::dispatch::{reply, Daemon};
use crate::reads::{db_error, missing};

/// The eight fields `Service::Impl::handle(TagEdit)` accepts, in its order.
const ALLOWED: [&str; 8] = [
    "title",
    "artist",
    "album",
    "album_artist",
    "genre",
    "year",
    "track_number",
    "disc_number",
];

/// One write's shape: what the rewritten row measures, or the refusal that stopped it.
pub(crate) type Write = Result<Measured, WireError>;

/// What a tag write works from: the row's path, the eight fields `lofty` writes, and the
/// measured values the core's probe starts from so it can hand back what it could not read.
#[derive(Debug, Clone, Default, PartialEq)]
pub(crate) struct Request {
    pub path: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub album_artist: String,
    pub genre: String,
    pub year: i32,
    pub track_number: i32,
    pub disc_number: i32,
    pub size: i64,
    pub mtime: i64,
    pub duration: f64,
    pub sample_rate: u32,
    pub channels: u32,
    pub bitrate: i32,
    pub fingerprint: [u8; 32],
}

/// What the rewritten file measured back, which is what the row becomes.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Measured {
    /// Whether the C++ audio probe succeeded; a failed scan probe clears stale tags.
    pub metadata_ok: bool,
    pub size: i64,
    pub mtime: i64,
    pub duration: f64,
    pub sample_rate: u32,
    pub channels: u32,
    pub bitrate: i32,
    pub fingerprint: [u8; 32],
}

pub(crate) fn dispatch(daemon: &Daemon, command: &Command) -> Dispatch {
    match command {
        Command::TagEdit { id, field, value } => tag_edit(daemon, *id, field, value),
        Command::TagBatchEdit { dry_run, entries } => tag_batch_edit(daemon, *dry_run, entries),
        other => unreachable!("tags::dispatch got an unowned command: {other:?}"),
    }
}

/// `handle(TagEdit)`: validate, merge, gate on the format, release, write, persist, reopen.
fn tag_edit(daemon: &Daemon, id: i64, field: &str, value: &str) -> Dispatch {
    if id == 0 {
        return Err(invalid("tag edit: invalid id"));
    }
    if !ALLOWED.contains(&field) {
        return Err(invalid(format!("invalid field: {field}")));
    }
    // A daemon with no core refuses the whole family before it reads anything: the writer is
    // Rust and always present, but the re-measurement and the reopen are not, and an answer
    // that names the missing half beats a row persisted from numbers nobody re-read.
    if !daemon.has_probe() {
        return Err(unported());
    }
    let row = {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        store.get_track(id).map_err(missing)?
    };
    let merged = merge(row.clone(), field, value)?;
    let request = request_for(&merged);

    // The format gate comes before the release, so an unwritable file never suspends a
    // playing track. The list is the writer's own, and its text names only the extension.
    if !kanariv_tag::can_write(Path::new(&request.path)) {
        return Err(invalid(format!(
            "tag write not supported for this format: {}",
            extension_of(&request.path)
        )));
    }
    let (loaded, held, was_paused) = daemon.holder(id);
    let mut position = held;
    if loaded {
        // The engine's position is the one to reopen at: it reads it before the transport
        // clock freezes, which a status poll after the release cannot recover.
        position = daemon
            .tag_suspend()
            .expect("has_probe() answered for the core")?;
    }
    let measured = write(daemon, &request, field, loaded, position, was_paused, id)?;
    let mut updated = merged;
    apply(&mut updated, measured);
    let store_err = {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        store.update_track(&updated).err()
    };
    if let Some(error) = store_err {
        if loaded {
            let _ = daemon.tag_resume(id, position, was_paused);
        }
        return Err(db_error(error));
    }
    if loaded {
        if let Some(Err(error)) = daemon.tag_resume(id, position, was_paused) {
            return Err(error);
        }
    }
    daemon.log().info(&format!(
        "tag edit id={id} field={field} file={} suspended={loaded}",
        request.path
    ));
    reply(&kanariv_ipc::Reply::Empty)
}

/// `handle(TagBatchEdit)`: the same pipeline per entry, but nothing throws — every failure
/// is one line of the report, and the reply always carries the counts.
fn tag_batch_edit(
    daemon: &Daemon,
    dry_run: bool,
    entries: &[kanariv_ipc::TagBatchEditEntry],
) -> Dispatch {
    if !daemon.has_probe() {
        return Err(unported());
    }
    let mut results = Vec::with_capacity(entries.len());
    let mut succeeded = 0_u64;
    let mut failed = 0_u64;
    for entry in entries {
        let mut outcome = TagBatchEditEntryResult {
            field: entry.field.clone(),
            path: entry.path.clone(),
            ..TagBatchEditEntryResult::default()
        };
        // Resolution, then the field, then the dry-run stop: the C++ validates an entry
        // it will not write exactly as one it will.
        let resolved = match resolve(daemon, entry) {
            Ok(id) => id,
            Err(message) => {
                outcome.error = message;
                results.push(outcome);
                failed += 1;
                continue;
            }
        };
        outcome.id = Some(resolved);
        if !ALLOWED.contains(&entry.field.as_str()) {
            outcome.error = format!("invalid field: {}", entry.field);
            results.push(outcome);
            failed += 1;
            continue;
        }
        if dry_run {
            outcome.ok = true;
            results.push(outcome);
            succeeded += 1;
            continue;
        }
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        match commit_entry(daemon, store, entry, resolved) {
            Ok(()) => {
                outcome.ok = true;
                succeeded += 1;
            }
            Err(message) => {
                outcome.error = message;
                failed += 1;
            }
        }
        results.push(outcome);
    }
    reply(&kanariv_ipc::Reply::TagBatchEditResult {
        succeeded,
        failed,
        results,
    })
}

/// One batch entry's write: `tag edit`'s pipeline with every failure turned into that
/// entry's text, which is what keeps the report total instead of first-error.
fn commit_entry(
    daemon: &Daemon,
    store: &kanariv_db::Store,
    entry: &kanariv_ipc::TagBatchEditEntry,
    id: i64,
) -> Result<(), String> {
    let row = store
        .get_track(id)
        .map_err(|error| missing(error).message)?;
    let merged = merge(row, &entry.field, &entry.value).map_err(|error| error.message)?;
    let request = request_for(&merged);
    // The batch refuses with the whole path, which the single form does not; a client
    // compares these entry texts as they came.
    if !kanariv_tag::can_write(Path::new(&request.path)) {
        return Err(format!(
            "tag write not supported for this format: {}",
            request.path
        ));
    }
    let (loaded, held, was_paused) = daemon.holder(id);
    let mut position = held;
    if loaded {
        position = daemon
            .tag_suspend()
            .expect("has_probe() answered for the core")
            .map_err(|error| error.message)?;
    }
    let measured = write(
        daemon,
        &request,
        &entry.field,
        loaded,
        position,
        was_paused,
        id,
    )
    .map_err(|error| error.message)?;
    let mut updated = merged;
    apply(&mut updated, measured);
    if let Err(error) = store.update_track(&updated) {
        if loaded {
            let _ = daemon.tag_resume(id, position, was_paused);
        }
        return Err(db_error(error).message);
    }
    if loaded {
        if let Some(Err(error)) = daemon.tag_resume(id, position, was_paused) {
            return Err(error.message);
        }
    }
    Ok(())
}

/// `TagBatchEdit`'s id resolution, which the C++ does per entry and reports in the entry.
fn resolve(daemon: &Daemon, entry: &kanariv_ipc::TagBatchEditEntry) -> Result<i64, String> {
    if let Some(id) = entry.id {
        return Ok(id);
    }
    let Some(path) = entry.path.as_deref() else {
        return Err("no id or path specified".to_string());
    };
    let guard = daemon.store().map_err(|error| error.message)?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store
        .find_by_path(path)
        .map(|row| row.id)
        .map_err(|_| format!("track not found for path '{path}'"))
}

/// `App`-side merge of one field into the row. The three numeric ones are parsed the way
/// `std::stoi` plus its full-consumption check parses them.
fn merge(
    mut row: kanariv_db::TrackRow,
    field: &str,
    value: &str,
) -> Result<kanariv_db::TrackRow, WireError> {
    let number = |field: &str| -> Result<i32, WireError> {
        parse_whole(value).ok_or_else(|| invalid(format!("invalid {field}: {value}")))
    };
    match field {
        "title" => row.title = value.to_string(),
        "artist" => row.artist = value.to_string(),
        "album" => row.album = value.to_string(),
        "album_artist" => row.album_artist = value.to_string(),
        "genre" => row.genre = value.to_string(),
        "year" => row.year = number(field)?,
        "track_number" => row.track_num = number(field)?,
        "disc_number" => row.disc_num = number(field)?,
        _ => return Err(invalid(format!("invalid field: {field}"))),
    }
    Ok(row)
}

/// The row as the writer wants it, measured values included.
fn request_for(row: &kanariv_db::TrackRow) -> Request {
    Request {
        path: row.path.clone(),
        title: row.title.clone(),
        artist: row.artist.clone(),
        album: row.album.clone(),
        album_artist: row.album_artist.clone(),
        genre: row.genre.clone(),
        year: row.year,
        track_number: row.track_num,
        disc_number: row.disc_num,
        size: row.size,
        mtime: row.mtime,
        duration: row.duration,
        sample_rate: row.sample_rate,
        channels: row.channels,
        bitrate: row.bitrate,
        fingerprint: row.fingerprint,
    }
}

/// The re-registered values onto the row. A field the core could not re-read comes back as
/// what it was given, which is why the request carries them.
fn apply(row: &mut kanariv_db::TrackRow, measured: Measured) {
    row.size = measured.size;
    row.mtime = measured.mtime;
    row.duration = measured.duration;
    row.sample_rate = measured.sample_rate;
    row.channels = measured.channels;
    row.bitrate = measured.bitrate;
    row.fingerprint = measured.fingerprint;
}

/// The file half in Rust, then the core's re-measurement of what the file became, with the
/// reopen the C++ performs on both of its failure paths: a track that was released has to be
/// reopened even when the write refused, or playback is left suspended.
fn write(
    daemon: &Daemon,
    request: &Request,
    field: &str,
    loaded: bool,
    position: f64,
    was_paused: bool,
    id: i64,
) -> Result<Measured, WireError> {
    if let Err(error) = write_file(request) {
        daemon.log().warn(&format!(
            "tag write failed file={} field={} err={}",
            request.path, field, error.message
        ));
        if loaded {
            daemon.tag_resume(id, position, was_paused);
        }
        return Err(error);
    }
    daemon
        .tag_probe(request)
        .expect("has_probe() answered for the core")
        .map_err(|error| {
            // The service logs nothing on a failed re-registration and writes no row: the
            // file is ahead of the database until the next scan, which is what resumes.
            if loaded {
                daemon.tag_resume(id, position, was_paused);
            }
            error
        })
}

/// `writeFileTags` over `lofty`: the whole writable subset of the row, so a field cleared to
/// empty is removed from the file instead of written as an empty frame or a `"0"`.
fn write_file(request: &Request) -> Result<(), WireError> {
    kanariv_tag::write(
        Path::new(&request.path),
        &kanariv_tag::Fields {
            title: &request.title,
            artist: &request.artist,
            album: &request.album,
            album_artist: &request.album_artist,
            genre: &request.genre,
            year: request.year,
            track: request.track_number,
            disc: request.disc_number,
        },
    )
    .map_err(|error| WireError::new(status_of(&error), error.message()))
}

/// The wire code for a writer refusal: a container this writer does not take is the C++'s
/// `InvalidArg`, and anything the file itself refused is its `Io`.
fn status_of(error: &kanariv_tag::Error) -> StatusCode {
    match error {
        kanariv_tag::Error::Unsupported(_) => StatusCode::InvalidArg,
        kanariv_tag::Error::Unreadable(_) | kanariv_tag::Error::SaveFailed(_) => StatusCode::Io,
    }
}

/// `std::stoi` on a whole string: it skips leading whitespace and takes a sign, but the
/// C++'s `pos != value.size()` check then refuses anything left over, so `"5x"` and `"0x10"`
/// are errors rather than a 5 and a 0.
fn parse_whole(value: &str) -> Option<i32> {
    let text = value.trim_start();
    text.parse::<i32>().ok()
}

/// `std::filesystem::path::extension`, which the C++ error text prints.
pub(crate) fn extension_of(path: &str) -> String {
    let name = path
        .rsplit(['/', '\\'])
        .next()
        .filter(|name| !name.is_empty())
        .unwrap_or(path);
    match name.rfind('.') {
        // A leading dot is the whole name (`.hidden`), and a trailing one has nothing after
        // it; `std::filesystem` reports no extension for either.
        Some(0) | None => String::new(),
        Some(index) if index + 1 >= name.len() => String::new(),
        Some(index) => name[index..].to_string(),
    }
}

fn invalid(message: impl Into<String>) -> WireError {
    WireError::new(StatusCode::InvalidArg, message)
}

/// The answer a daemon with no core gives: the writer is built in, but the measurement that
/// the row is persisted from is not.
fn unported() -> WireError {
    WireError::new(
        StatusCode::Unsupported,
        "not ported yet: this command needs the audio core's file probe",
    )
}

#[cfg(test)]
mod tests {
    use super::{extension_of, parse_whole};

    #[test]
    fn a_number_must_be_nothing_but_the_number() {
        assert_eq!(parse_whole("1975"), Some(1975));
        assert_eq!(parse_whole("+1975"), Some(1975));
        assert_eq!(parse_whole(" -3"), Some(-3), "stoi skips leading space");
        assert_eq!(parse_whole("1975 "), None);
        assert_eq!(parse_whole("19x"), None);
        assert_eq!(parse_whole("0x10"), None);
        assert_eq!(parse_whole(""), None);
        assert_eq!(
            parse_whole("99999999999"),
            None,
            "stoi would throw out_of_range"
        );
    }

    #[test]
    fn an_extension_is_what_filesystem_calls_one() {
        assert_eq!(extension_of(r"C:/music/a.flac"), ".flac");
        assert_eq!(extension_of(r"C:\music.tar.gz"), ".gz");
        assert_eq!(extension_of("C:/music/noext"), "");
        assert_eq!(extension_of(".hidden"), "", "a leading dot is the name");
        assert_eq!(extension_of("a."), "");
    }
}
