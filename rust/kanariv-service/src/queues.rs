//! The queue mutations, and with them the queue half of the engine.
//!
//! `src/service/dispatch_queue.cpp` owns the command shape and `src/engine/engine_queue.cpp`
//! owns the four facts the daemon keeps about a queue: which one is active, where the cursor
//! sits, which permutation shuffle plays it in, and what its repeat mode is. Those facts are
//! what the handlers change and what the engine record persists, so both files land in one
//! Rust module: a handler that edited the store but not the permutation would leave
//! `queue list --order playback` answering the old order.
//!
//! Two rules run through the file, both inherited from C++:
//!
//! - **The store is authoritative for membership; memory is authoritative for order.** A
//!   remove or a clear never renumbers anything and never touches the permutation, so the
//!   permutation goes stale on purpose. `playback_order` is what makes that safe: valid entries
//!   first, then whatever the permutation no longer names, in listing order. Only two commands
//!   edit it deliberately -- an add extends it and a move translates it.
//! - **A persist failure rolls the memory back.** `switchQueue`, `setShuffle` and `setRepeat`
//!   write the engine record as part of the change, because the next daemon start reads only
//!   the record. Each restores the fields it moved so memory never runs ahead of the file.
//!
//! Not here: `PlayFiles` and the direct-file branch of `QueueAdd`, both of which call
//! `ensureLibraryTrack` (fingerprint, decoder duration, tag metadata) and so arrive with the
//! media phase.

use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

use kanariv_db::{DbError, Store, TrackRow};
use kanariv_ipc::model::RepeatMode;
use kanariv_ipc::{Command, Dispatch, QueueAddItem, QueueRemoveItem, StatusCode, WireError};

use crate::dispatch::{reply, Daemon};
use crate::engine_state::frozen_position_ms;
use crate::reads::{db_error, missing};
use crate::state::Playback;
use crate::wire;

/// `contracts::queueBatchChunk`: the enqueue runs in transactions of this size, so a failure
/// partway through leaves the earlier chunks committed (K5).
const QUEUE_BATCH_CHUNK: usize = 500;

/// `detail::resolveAddQuery`'s search cap.
const ADD_SEARCH_LIMIT: i64 = 50;

pub(crate) fn dispatch(daemon: &Daemon, command: &Command) -> Dispatch {
    match command {
        Command::QueueCreate { name } => queue_create(daemon, name),
        Command::QueueDelete { qid } => queue_delete(daemon, *qid),
        Command::QueueSwitch { qid } => queue_switch(daemon, *qid),
        Command::QueueAdd { query, search } => queue_add(daemon, query, *search),
        Command::QueueAddBatch { queries, search } => queue_add_batch(daemon, queries, *search),
        Command::QueueRemove { id_or_index } => queue_remove(daemon, id_or_index),
        Command::QueueRemoveBatch { selectors } => queue_remove_batch(daemon, selectors),
        Command::QueueMove { from, to } => queue_move(daemon, *from, *to),
        Command::QueueClear => queue_clear(daemon),
        Command::QueueShuffle { on } => queue_shuffle(daemon, *on),
        Command::QueueRepeat { mode } => queue_repeat(daemon, *mode),
        Command::PlayFiles { paths, save } => play_files(daemon, paths, *save),
        other => unreachable!("queues::dispatch got a non-queue command: {other:?}"),
    }
}

/// `PlayFiles`: validate every path, ensure rows in order, create a temp/saved queue,
/// enqueue in chunks, stop any playing track, switch to the new queue, and play.
fn play_files(daemon: &Daemon, paths: &[String], save: bool) -> Dispatch {
    if paths.is_empty() {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "play files: missing paths",
        ));
    }
    for raw in paths {
        let path = std::path::Path::new(raw);
        let is_regular = std::fs::metadata(path).is_ok_and(|meta| meta.is_file());
        if !is_regular {
            return Err(WireError::new(
                StatusCode::NotFound,
                format!("track not found: {raw}"),
            ));
        }
        if !kanariv_media::has_audio_extension(path) {
            return Err(WireError::new(
                StatusCode::Unsupported,
                format!("unsupported file type: {raw}"),
            ));
        }
    }
    if !daemon.has_engine() || !daemon.has_probe() {
        return Err(WireError::new(
            StatusCode::Unsupported,
            "not ported yet: this daemon answers without the engine",
        ));
    }

    let qid = {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        let mut ids = Vec::with_capacity(paths.len());
        for raw in paths {
            let generic = crate::media::generic_of(std::path::Path::new(raw));
            let row = crate::media::ensure_track(daemon, store, &generic)?;
            ids.push(row.id);
        }
        let first = std::path::Path::new(&paths[0])
            .file_name()
            .and_then(|name| name.to_str())
            .unwrap_or("");
        let qid = store
            .create_queue(&format!("temp: {first}"), 1)
            .map_err(db_error)?;
        if !save {
            store.set_queue_temp(qid, true).map_err(db_error)?;
        }
        enqueue_in_chunks(store, qid, &ids).map_err(db_error)?;
        note_enqueued(daemon, store, qid, ids.len());
        qid
    };

    // Stop first: `Engine::play` while playing restarts the current track instead of starting
    // the newly created queue.
    daemon.engine_stop()?;
    if let Err(err) = daemon
        .engine_switch_queue(qid)
        .and_then(|()| daemon.engine_play(qid))
    {
        daemon.sync_playback();
        daemon.state().note_changed();
        return Err(err);
    }
    daemon.state().note_changed();
    daemon.status("")
}

/// `QueueCreate`: a new queue inherits the configured default repeat mode, which is why
/// `repeat_default` reaches the daemon through `Options` rather than being read per command --
/// the C++ composes it once into `config_.base` at service start.
fn queue_create(daemon: &Daemon, name: &str) -> Dispatch {
    if name.is_empty() {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "queue create: missing name",
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    // `createQueue(name)` takes library 1 by default; the command names no library.
    let id = store.create_queue(name, 1).map_err(db_error)?;
    let repeat = daemon.options().repeat_default;
    if repeat != RepeatMode::Off {
        store
            .set_queue_repeat(id, repeat_to_int(repeat))
            .map_err(db_error)?;
    }
    reply(&kanariv_ipc::Reply::QueueCreated {
        id,
        name: name.to_string(),
    })
}

/// `QueueDelete`: the active queue is protected, because the engine's cursor and permutation
/// refer to it and there is nothing to play afterwards.
fn queue_delete(daemon: &Daemon, qid: i64) -> Dispatch {
    if qid == daemon.state().snapshot().queue_id {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "cannot delete the active queue",
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.get_queue(qid).map_err(missing)?;
    store.delete_queue(qid).map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `QueueSwitch`, which is the handler's `getQueue` plus `Engine::Impl::switchQueue`: reset the
/// cursor, drop the permutation (it indexes the queue being left), and adopt the queue row's
/// own repeat mode.
///
/// The shuffle *flag* survives the switch -- the next shuffle regenerates a permutation for the
/// new queue -- and an already-active queue is a successful no-op that still bumps the status
/// sequence, because the C++ answers `statusAfterChange` either way.
fn queue_switch(daemon: &Daemon, requested: i64) -> Dispatch {
    let qid = if requested == 0 { 1 } else { requested };
    // The guard is scoped to the change, because `status` below reads the store itself and the
    // store lock is not reentrant -- exactly as the C++ releases `queueMutex_` before
    // `buildStatus` takes `dbMutex_`.
    {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        let target = store.get_queue(qid).map_err(|err| match err {
            // The db layer's NotFound carries no wire message, so the handler supplies this
            // one. It names the id the client sent, not the normalized queue.
            DbError::NotFound(_) => WireError::new(
                StatusCode::NotFound,
                format!("queue not found: {requested}"),
            ),
            other => db_error(other),
        })?;
        // The switch is the engine's (`Engine::switchQueue`), and it is what resets the
        // cursor and the permutation the listing orders by. A refusal from it leaves the
        // mirror where it was, as it leaves the C++ service's own state.
        daemon.engine_switch_queue(qid)?;

        let mut changed = true;
        let previous = {
            let mut playback = daemon
                .state()
                .playback
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            if playback.queue_id == qid {
                changed = false;
            }
            let previous = (
                playback.queue_id,
                playback.cursor,
                std::mem::take(&mut playback.shuffle_perm),
                playback.repeat,
            );
            if changed {
                playback.queue_id = qid;
                playback.cursor = 0;
                playback.repeat = repeat_from_int(target.repeat_mode);
            }
            previous
        };
        let after = daemon.state().snapshot();
        if changed {
            if let Err(err) = daemon.save_engine_state(store, &after, frozen_position_ms(&after)) {
                let mut playback = daemon
                    .state()
                    .playback
                    .lock()
                    .unwrap_or_else(std::sync::PoisonError::into_inner);
                playback.queue_id = previous.0;
                playback.cursor = previous.1;
                playback.shuffle_perm = previous.2;
                playback.repeat = previous.3;
                return Err(err);
            }
        }
    }
    daemon.state().note_changed();
    daemon.status("")
}

/// `QueueAdd`: one query resolves to a track set, and the whole command shares that set's
/// outcome -- an unresolvable query is a command-level error, where the batch form reports it
/// per item because one bad entry must not hide the others.
fn queue_add(daemon: &Daemon, query: &str, search: bool) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let qid = daemon.state().snapshot().queue_id;
    store.get_queue(qid).map_err(missing)?;
    let resolved = resolve_add_query(daemon, store, query, search)?;
    let mut have = queued_ids(store, qid);
    let mut fresh: Vec<i64> = Vec::new();
    let mut items = Vec::with_capacity(resolved.len());
    for row in &resolved {
        let queued = have.contains(&row.id);
        if !queued {
            have.push(row.id);
            fresh.push(row.id);
        }
        items.push(QueueAddItem {
            query: query.to_string(),
            track: Some(wire::track(row)),
            status: if queued { "duplicate" } else { "added" }.to_string(),
            detail: None,
        });
    }
    if !fresh.is_empty() {
        enqueue_in_chunks(store, qid, &fresh).map_err(db_error)?;
        let count = fresh.len();
        note_enqueued(daemon, store, qid, count);
        daemon.state().note_changed();
    }
    reply(&kanariv_ipc::Reply::QueueAddReport { items })
}

/// `QueueAddBatch`: per-query outcomes, and the K5 re-read -- chunks committed before a failure
/// stay in the queue, so each item reports what actually landed.
fn queue_add_batch(daemon: &Daemon, queries: &[String], search: bool) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let qid = daemon.state().snapshot().queue_id;
    store.get_queue(qid).map_err(missing)?;
    let mut have = queued_ids(store, qid);
    let mut fresh: Vec<i64> = Vec::new();
    let mut items: Vec<QueueAddItem> = Vec::new();
    for query in queries {
        let resolved = match resolve_add_query(daemon, store, query, search) {
            Ok(rows) => rows,
            Err(err) => {
                items.push(QueueAddItem {
                    query: query.clone(),
                    track: None,
                    status: "failed".to_string(),
                    // A query that matched nothing reports the query back as "not found";
                    // any other failure keeps its own message.
                    detail: Some(if err.code == StatusCode::NotFound {
                        "not found".to_string()
                    } else {
                        err.message.clone()
                    }),
                });
                continue;
            }
        };
        for row in &resolved {
            let queued = have.contains(&row.id);
            if !queued {
                have.push(row.id);
                fresh.push(row.id);
            }
            items.push(QueueAddItem {
                query: query.clone(),
                track: Some(wire::track(row)),
                status: if queued { "duplicate" } else { "added" }.to_string(),
                detail: None,
            });
        }
    }
    if !fresh.is_empty() {
        let enqueued = enqueue_in_chunks(store, qid, &fresh);
        let landed = match enqueued {
            Ok(()) => fresh.len(),
            Err(err) => {
                let wire = db_error(err);
                let landed_rows = store.list_queue_items(qid).ok();
                let mut landed_count = 0_usize;
                for item in &mut items {
                    if item.status != "added" {
                        continue;
                    }
                    let present = item.track.as_ref().is_some_and(|track| {
                        landed_rows
                            .as_ref()
                            .is_some_and(|rows| rows.iter().any(|row| row.track_id == track.id))
                    });
                    if present {
                        landed_count += 1;
                        continue;
                    }
                    item.status = "failed".to_string();
                    item.detail = Some(wire.message.clone());
                }
                if landed_count == 0 {
                    return Err(wire);
                }
                landed_count
            }
        };
        note_enqueued(daemon, store, qid, landed);
        daemon.state().note_changed();
    }
    reply(&kanariv_ipc::Reply::QueueAddReport { items })
}

/// `QueueRemove`: one `#pos:`/`#id:` selector, and the queue as it is afterwards.
fn queue_remove(daemon: &Daemon, id_or_index: &str) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let qid = daemon.state().snapshot().queue_id;
    store.get_queue(qid).map_err(missing)?;
    let selector = parse_selector(id_or_index).map_err(|message| {
        WireError::new(StatusCode::InvalidArg, format!("queue remove: {message}"))
    })?;
    let mut index = selector.number;
    if selector.by_track_id {
        let found = store
            .queue_index_of(qid, selector.number)
            .map_err(db_error)?;
        let Some(at) = found else {
            return Err(WireError::new(StatusCode::NotFound, "queue item not found"));
        };
        index = i64::try_from(at).unwrap_or(0);
    }
    store.remove_at_index(qid, index).map_err(missing)?;
    let rows = store.queue_tracks(qid).map_err(db_error)?;
    daemon.state().note_changed();
    reply(&kanariv_ipc::Reply::QueueTracks(wire::tracks(&rows)))
}

/// `QueueRemoveBatch`: selectors apply in request order against the queue the previous one
/// left, so positions shift between entries.
fn queue_remove_batch(daemon: &Daemon, selectors: &[String]) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let qid = daemon.state().snapshot().queue_id;
    store.get_queue(qid).map_err(missing)?;
    let mut items: Vec<QueueRemoveItem> = Vec::new();
    let mut changed = false;
    for raw in selectors {
        let mut item = QueueRemoveItem {
            selector: raw.clone(),
            track: None,
            status: String::new(),
            detail: None,
        };
        let Ok(selector) = parse_selector(raw) else {
            item.status = "failed".to_string();
            item.detail = Some(
                parse_selector(raw)
                    .err()
                    .unwrap_or("invalid idOrIndex (use #pos:<n> or #id:<n>)")
                    .to_string(),
            );
            items.push(item);
            continue;
        };
        let rows = store.queue_tracks(qid).map_err(db_error)?;
        let mut index = selector.number;
        if selector.by_track_id {
            let found = store
                .queue_index_of(qid, selector.number)
                .map_err(db_error)?;
            let Some(at) = found else {
                item.status = "missing".to_string();
                items.push(item);
                continue;
            };
            index = i64::try_from(at).unwrap_or(0);
        }
        if index < 0 || usize::try_from(index).unwrap_or(usize::MAX) >= rows.len() {
            item.status = "missing".to_string();
            items.push(item);
            continue;
        }
        item.track = Some(wire::track(&rows[usize::try_from(index).unwrap_or(0)]));
        if let Err(err) = store.remove_at_index(qid, index) {
            let wire = db_error(err);
            item.track = None;
            item.status = if wire.code == StatusCode::NotFound {
                "missing".to_string()
            } else {
                "failed".to_string()
            };
            item.detail = Some(wire.message.clone());
            items.push(item);
            continue;
        }
        item.status = "removed".to_string();
        changed = true;
        items.push(item);
    }
    if changed {
        daemon.state().note_changed();
    }
    reply(&kanariv_ipc::Reply::QueueRemoveReport { items })
}

/// `QueueMove`: the row moves in the store first, then the permutation is translated. The
/// translation is what keeps `--order playback` answering the sequence the user was already
/// hearing -- a move reorders the listing, not the play order.
fn queue_move(daemon: &Daemon, from: usize, to: usize) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let qid = daemon.state().snapshot().queue_id;
    store.get_queue(qid).map_err(missing)?;
    store.queue_move(qid, from, to).map_err(db_error)?;
    note_queue_moved(daemon, store, qid, from, to);
    let rows = store.queue_tracks(qid).map_err(db_error)?;
    daemon.state().note_changed();
    reply(&kanariv_ipc::Reply::QueueTracks(wire::tracks(&rows)))
}

/// `QueueClear`: the queue empties. `clearStopsPlayback` would also stop the transport with it,
/// which today means nothing -- see the note in the body.
fn queue_clear(daemon: &Daemon) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let qid = daemon.state().snapshot().queue_id;
    store.get_queue(qid).map_err(missing)?;
    store.clear_queue(qid).map_err(db_error)?;
    // `Engine::stop()` returns immediately for a transport that is not playing, and a daemon
    // without the playback commands can never be: `Play` answers `Unsupported`, so there is no
    // track to rewind the cursor onto and no play time to account. The stop transition arrives
    // with the playback slice, together with the history write it makes.
    daemon.state().note_changed();
    reply(&kanariv_ipc::Reply::QueueTracks(Vec::new()))
}

/// `QueueShuffle`: `queue shuffle on|off` sets it, a bare `queue shuffle` toggles it. Turning it
/// on regenerates the permutation for the active queue and restarts the cursor; turning it off
/// leaves no permutation at all, because the C++ snapshots `queue_.perm` by moving it out and
/// only the `on` branch refills it -- so the record says `[]` either way.
fn queue_shuffle(daemon: &Daemon, on: Option<bool>) -> Dispatch {
    // Resolved against the transport before anything is written, as the C++ resolves it while
    // holding `queueMutex_`: reading the mode before the acquisition let two toggles observe
    // the same value and both write it.
    let want = on.unwrap_or_else(|| !daemon.state().snapshot().shuffle);
    // `handle(QueueShuffle)` is an engine call: `setShuffle` with an argument,
    // `toggleShuffle` without one. The mirror update below is what a core-less daemon
    // answers from, and in either build it is what keeps the record it owns in step.
    if on.is_some() {
        daemon.engine_set_shuffle(want)?;
    } else {
        daemon.engine_toggle_shuffle()?;
    }
    {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        set_shuffle(daemon, store, want)?;
    }
    daemon.state().note_changed();
    daemon.status("")
}

/// `Engine::Impl::setShuffle` / `setShuffleLocked`, with the save failure rollback.
fn set_shuffle(daemon: &Daemon, store: &Store, want: bool) -> Result<(), WireError> {
    let mut playback = daemon
        .state()
        .playback
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    if playback.shuffle == want && !playback.shuffle_perm.is_empty() {
        return Ok(());
    }
    let previous = (
        playback.shuffle,
        playback.cursor,
        std::mem::take(&mut playback.shuffle_perm),
    );
    // A closure cannot move `previous.2` out on both restore paths, so the permutation is
    // cloned back rather than moved.
    let restore = |playback: &mut Playback| {
        playback.shuffle = previous.0;
        playback.cursor = previous.1;
        playback.shuffle_perm.clone_from(&previous.2);
    };
    playback.cursor = 0;
    if want {
        let count = match store.queue_count(playback.queue_id) {
            Ok(count) => count,
            Err(err) => {
                restore(&mut playback);
                return Err(db_error(err));
            }
        };
        if count > 0 {
            playback.shuffle_perm = shuffled_perm(count);
        }
    }
    playback.shuffle = want;
    playback.cursor = 0;
    let after = playback.clone();
    drop(playback);
    if let Err(err) = daemon.save_engine_state(store, &after, frozen_position_ms(&after)) {
        let mut playback = daemon
            .state()
            .playback
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        restore(&mut playback);
        return Err(err);
    }
    Ok(())
}

/// `QueueRepeat`: a mode persists the engine record, and `queue repeat` with none is a read of
/// the status, which must not wake `status --watch` (S5).
fn queue_repeat(daemon: &Daemon, mode: Option<RepeatMode>) -> Dispatch {
    if let Some(mode) = mode {
        // Same shape as shuffle: the C++ hands the mode to the engine, which persists it.
        daemon.engine_set_repeat(mode)?;
        {
            let guard = daemon.store()?;
            let store = guard.as_ref().expect("store() rejects an absent database");
            set_repeat(daemon, store, mode)?;
        }
        daemon.state().note_changed();
        return daemon.status("");
    }
    daemon.status("")
}

/// `Engine::Impl::setRepeat`: the mode is memory and record at once, and a record it cannot
/// write is an error the client hears with the old mode still in place.
fn set_repeat(daemon: &Daemon, store: &Store, mode: RepeatMode) -> Result<(), WireError> {
    let previous = {
        let mut playback = daemon
            .state()
            .playback
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let previous = playback.repeat;
        playback.repeat = mode;
        previous
    };
    let after = daemon.state().snapshot();
    if let Err(err) = daemon.save_engine_state(store, &after, frozen_position_ms(&after)) {
        let mut playback = daemon
            .state()
            .playback
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        playback.repeat = previous;
        return Err(err);
    }
    Ok(())
}

/// `Engine::Impl::noteEnqueued`: entries added to a shuffled queue extend its permutation in
/// the order they landed, so they are reachable. A queue with no permutation (shuffle off) needs
/// nothing.
pub(crate) fn note_enqueued(daemon: &Daemon, store: &Store, qid: i64, count: usize) {
    if count == 0 {
        return;
    }
    // `dispatch_queue.cpp`'s sync point: the engine's permutation is what a core-backed
    // daemon plays, so the append reaches it whether or not the mirror is shuffling.
    daemon.note_engine_enqueued(qid, count);
    let total = {
        let playback = daemon.state().snapshot();
        if playback.queue_id != qid || !playback.shuffle || playback.shuffle_perm.is_empty() {
            return;
        }
        match store.queue_count(qid) {
            Ok(total) => total,
            Err(_) => return,
        }
    };
    let start = total.saturating_sub(count);
    let mut playback = daemon
        .state()
        .playback
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    for position in start..total {
        playback
            .shuffle_perm
            .push(i64::try_from(position).unwrap_or(i64::MAX));
    }
    let after = playback.clone();
    drop(playback);
    // `saveStateBestEffort`: a record this save misses is picked up by the next one.
    let _ = daemon.save_engine_state(store, &after, frozen_position_ms(&after));
}

/// `Engine::Impl::noteQueueMoved`: the permutation lists positions, so translate the old
/// indexes to the new numbering -- the moved entry lands on `to` and everything it jumped shifts
/// by one the other way. The relative play order is what the user just edited, so it is kept.
fn note_queue_moved(daemon: &Daemon, store: &Store, qid: i64, from: usize, to: usize) {
    if from == to {
        return;
    }
    daemon.note_engine_queue_moved(qid, from, to);
    let from = i64::try_from(from).unwrap_or(i64::MAX);
    let to = i64::try_from(to).unwrap_or(i64::MAX);
    let mut playback = daemon
        .state()
        .playback
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    if playback.queue_id != qid || !playback.shuffle || playback.shuffle_perm.is_empty() {
        return;
    }
    for position in &mut playback.shuffle_perm {
        if *position == from {
            *position = to;
        } else if from < to && *position > from && *position <= to {
            *position -= 1;
        } else if to < from && *position >= to && *position < from {
            *position += 1;
        }
    }
    let after = playback.clone();
    drop(playback);
    let _ = daemon.save_engine_state(store, &after, frozen_position_ms(&after));
}

/// `EngineAccess::shufflePermFor` plus `handle(QueueList)`'s reorder: the permutation names
/// positions in the queue, valid entries first, and anything it no longer names follows in
/// listing order.
pub(crate) fn playback_order(playback: &Playback, rows: &[TrackRow]) -> Vec<TrackRow> {
    if !playback.shuffle || playback.shuffle_perm.is_empty() {
        return rows.to_vec();
    }
    let mut ordered = Vec::with_capacity(rows.len());
    let mut seen = vec![false; rows.len()];
    for &position in &playback.shuffle_perm {
        let Ok(index) = usize::try_from(position) else {
            continue;
        };
        if index < rows.len() && !seen[index] {
            ordered.push(rows[index].clone());
            seen[index] = true;
        }
    }
    for (index, row) in rows.iter().enumerate() {
        if !seen[index] {
            ordered.push(row.clone());
        }
    }
    ordered
}

/// The track ids already in a queue, in listing order. `QueueAdd` dedupes against this list and
/// keeps it updated as it goes, so one batch cannot add the same track twice.
fn queued_ids(store: &Store, qid: i64) -> Vec<i64> {
    store
        .list_queue_items(qid)
        .map(|items| items.iter().map(|item| item.track_id).collect())
        .unwrap_or_default()
}

/// `detail::enqueueInChunks`.
pub(crate) fn enqueue_in_chunks(store: &Store, qid: i64, ids: &[i64]) -> Result<(), DbError> {
    let mut offset = 0;
    while offset < ids.len() {
        let end = usize::min(offset + QUEUE_BATCH_CHUNK, ids.len());
        store.enqueue_batch(qid, &ids[offset..end])?;
        offset = end;
    }
    Ok(())
}

/// `detail::resolveAddQuery`.
///
/// The direct-file branch is the one difference: C++ calls `ensureLibraryTrack`, which
/// fingerprints the file, decodes its duration and reads its tags to make a row that does not
/// exist yet. A path the library already knows resolves to the same row the C++ would end up
/// returning, because that one looks the new row up by fingerprint and falls back to the path.
fn resolve_add_query(
    daemon: &Daemon,
    store: &Store,
    query: &str,
    search: bool,
) -> Result<Vec<TrackRow>, WireError> {
    if search {
        let rows = store
            .search_tracks(query, ADD_SEARCH_LIMIT)
            .map_err(db_error)?;
        if rows.is_empty() {
            return Err(WireError::new(
                StatusCode::NotFound,
                format!("no matches for: {query}"),
            ));
        }
        return Ok(rows);
    }
    let path = std::path::Path::new(query);
    let exists = path.try_exists().unwrap_or(false);
    // The row is stored generic, so a query in native spelling still finds it.
    let generic = crate::media::generic_of(path);
    if kanariv_media::has_audio_extension(path) {
        if !exists {
            return Err(WireError::new(
                StatusCode::NotFound,
                format!("track not found: {query}"),
            ));
        }
        // A path the library knows is the row it already had; one it does not is built here,
        // which is `ensureLibraryTrack` and now the daemon's own work.
        if let Ok(row) = store.find_by_path(&generic) {
            return Ok(vec![row]);
        }
        if !daemon.has_probe() {
            return Err(WireError::new(
                StatusCode::Unsupported,
                "not ported yet: this command needs the audio core's file probe",
            ));
        }
        return crate::media::ensure_track(daemon, store, &generic).map(|row| vec![row]);
    }
    if let Some(id) = parse_id(trim_ascii(query)) {
        if id != 0 {
            return store.get_track(id).map(|row| vec![row]).map_err(missing);
        }
    }
    if let Ok(row) = store.find_by_path(query) {
        return Ok(vec![row]);
    }
    let rows = store
        .search_tracks(query, ADD_SEARCH_LIMIT)
        .map_err(db_error)?;
    if rows.is_empty() {
        return Err(WireError::new(
            StatusCode::NotFound,
            format!("track not found: {query}"),
        ));
    }
    Ok(rows)
}

/// One parsed `#pos:<n>` / `#id:<n>` selector.
struct Selector {
    number: i64,
    by_track_id: bool,
}

/// `detail::parseQueueSelector`. A bare number used to mean "position", which silently removed a
/// different row when the client meant an id; it is rejected rather than guessed.
fn parse_selector(raw: &str) -> Result<Selector, &'static str> {
    let spec = trim_ascii(raw);
    let (number_text, by_track_id) = if let Some(rest) = spec.strip_prefix("#id:") {
        (rest, true)
    } else if let Some(rest) = spec.strip_prefix("#pos:") {
        (rest, false)
    } else {
        return Err("ambiguous idOrIndex (use #pos:<n> or #id:<n>)");
    };
    parse_id(number_text)
        .map(|number| Selector {
            number,
            by_track_id,
        })
        .ok_or("invalid idOrIndex (use #pos:<n> or #id:<n>)")
}

/// `utils::parseId`: digits only -- a leading sign is rejected even though `i64` would take it,
/// because ids and positions are never negative.
fn parse_id(text: &str) -> Option<i64> {
    if text.is_empty() || !text.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    text.parse::<i64>().ok()
}

/// `detail::trimAscii`: ASCII space, tab, newline and carriage return only.
fn trim_ascii(text: &str) -> &str {
    let is_space = |c: char| c == ' ' || c == '\t' || c == '\n' || c == '\r';
    text.trim_matches(is_space)
}

/// `detail::shufflePerm`: a permutation of `[0, n)`, reordered.
///
/// The C++ seeds `std::mt19937` from `std::random_device`, so no two runs -- and no two daemons
/// -- agree on the order. Only its validity is testable, and that is what the parity harness
/// compares: `queue shuffle` on a queue of one, where every permutation is `[0]`. A splitmix64
/// Fisher-Yates is used here because the workspace carries no RNG and a play order is not a
/// security property.
fn shuffled_perm(len: usize) -> Vec<i64> {
    let mut perm: Vec<i64> = (0..i64::try_from(len).unwrap_or(i64::MAX)).collect();
    let mut state = seed();
    for index in (1..perm.len()).rev() {
        state = state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut mixed = state;
        mixed = mixed.wrapping_mul(0xBF58_476D_1CE4_E5B9)
            ^ (mixed >> 30).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        mixed = (mixed ^ (mixed >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        let pick = (mixed ^ (mixed >> 31)) as usize % (index + 1);
        perm.swap(index, pick);
    }
    perm
}

/// Wall clock, process id and a per-process counter: enough that two shuffles of the same second
/// in the same process differ, which is all a play order needs.
fn seed() -> u64 {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |elapsed| elapsed.as_nanos() as u64);
    nanos
        ^ (u64::from(std::process::id()) << 32)
        ^ COUNTER
            .fetch_add(1, Ordering::Relaxed)
            .wrapping_mul(0x9E37_79B9_7F4A_7C15)
}

/// `types::RepeatMode` as the integer the queue row stores and the record persists.
fn repeat_to_int(mode: RepeatMode) -> i32 {
    match mode {
        RepeatMode::One => 2,
        RepeatMode::All => 1,
        RepeatMode::Off | RepeatMode::Unknown => 0,
    }
}

fn repeat_from_int(mode: i32) -> RepeatMode {
    match mode {
        2 => RepeatMode::One,
        1 => RepeatMode::All,
        _ => RepeatMode::Off,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_bare_number_is_rejected_rather_than_guessed() {
        assert!(parse_selector("3").is_err());
        assert_eq!(
            parse_selector("3").err(),
            Some("ambiguous idOrIndex (use #pos:<n> or #id:<n>)")
        );
        assert_eq!(
            parse_selector("#pos:abc").err(),
            Some("invalid idOrIndex (use #pos:<n> or #id:<n>)")
        );
        assert_eq!(
            parse_selector("#pos:").err(),
            Some("invalid idOrIndex (use #pos:<n> or #id:<n>)")
        );
    }

    #[test]
    fn a_selector_trims_and_keeps_its_kind() {
        let pos = parse_selector("  #pos: 2 ").err();
        assert_eq!(pos, Some("invalid idOrIndex (use #pos:<n> or #id:<n>)"));
        let exact = parse_selector("\t#id:7\n").expect("selector");
        assert!(exact.by_track_id);
        assert_eq!(exact.number, 7);
        let head = parse_selector("#pos:0").expect("selector");
        assert!(!head.by_track_id);
        assert_eq!(head.number, 0);
        // `parseId` is digits only, so a sign or a space inside the number fails.
        assert!(parse_selector("#id:+7").is_err());
        assert!(parse_selector("#id:-1").is_err());
    }

    #[test]
    fn the_id_grammar_matches_the_cpp() {
        assert_eq!(parse_id("0"), Some(0));
        assert_eq!(parse_id("42"), Some(42));
        assert_eq!(parse_id("007"), Some(7));
        assert_eq!(parse_id(""), None);
        assert_eq!(parse_id(" 1"), None);
        assert_eq!(parse_id("1 "), None);
        assert_eq!(parse_id("-1"), None);
        assert_eq!(parse_id("1.0"), None);
        assert_eq!(parse_id("99999999999999999999"), None, "overflow");
    }

    #[test]
    fn a_permutation_covers_the_queue_exactly_once() {
        for len in [0_usize, 1, 2, 3, 9, 64] {
            let perm = shuffled_perm(len);
            assert_eq!(perm.len(), len);
            let mut sorted = perm.clone();
            sorted.sort_unstable();
            assert_eq!(
                sorted,
                (0..i64::try_from(len).unwrap_or(0)).collect::<Vec<_>>(),
                "{len} entries, no duplicates and none missing"
            );
        }
    }

    #[test]
    fn two_shuffles_of_a_real_queue_differ() {
        let first = shuffled_perm(12);
        let second = shuffled_perm(12);
        assert_ne!(
            first, second,
            "the seed mixes a counter, so back-to-back shuffles are not identical"
        );
    }

    #[test]
    fn a_moved_entry_translates_the_positions_it_jumped() {
        // perm = [3, 1, 4, 0, 2]: the entry naming position 1 moves to position 3, so the
        // entries naming 2 and 3 -- which shift back one slot -- name 1 and 2 afterwards.
        let mut perm = vec![3, 1, 4, 0, 2];
        remap(&mut perm, 1, 3);
        assert_eq!(perm, vec![2, 3, 4, 0, 1]);
        let mut sorted = perm.clone();
        sorted.sort_unstable();
        assert_eq!(sorted, vec![0, 1, 2, 3, 4], "still a permutation");

        // Backwards move: rows [a,b,c,d,e] become [a,e,b,c,d], so the entry naming e lands
        // on 1 and each entry it jumped shifts up one.
        let mut back = vec![0, 1, 2, 3, 4];
        remap(&mut back, 4, 1);
        assert_eq!(back, vec![0, 2, 3, 4, 1]);
    }

    /// `noteQueueMoved`'s loop, extracted so the translation is testable without a daemon.
    fn remap(perm: &mut [i64], from: i64, to: i64) {
        for position in perm {
            if *position == from {
                *position = to;
            } else if from < to && *position > from && *position <= to {
                *position -= 1;
            } else if to < from && *position >= to && *position < from {
                *position += 1;
            }
        }
    }

    #[test]
    fn an_empty_permutation_leaves_the_listing_order_alone() {
        let rows = rows(3);
        let playback = Playback {
            shuffle: true,
            shuffle_perm: Vec::new(),
            ..Playback::default()
        };
        assert_eq!(ids(&playback_order(&playback, &rows)), vec![1, 2, 3]);

        let off = Playback {
            shuffle: false,
            shuffle_perm: vec![2, 0, 1],
            ..Playback::default()
        };
        assert_eq!(
            ids(&playback_order(&off, &rows)),
            vec![1, 2, 3],
            "shuffle off ignores the permutation the record kept"
        );
    }

    #[test]
    fn a_stale_permutation_contributes_its_valid_entries_first() {
        let rows = rows(4);
        // Entries 0 and 2 were removed from the queue since the permutation was written.
        let playback = Playback {
            shuffle: true,
            shuffle_perm: vec![5, 2, 0, 3, 1],
            ..Playback::default()
        };
        assert_eq!(
            ids(&playback_order(&playback, &rows)),
            vec![3, 1, 4, 2],
            "named positions in permutation order, then the rest in listing order"
        );
    }

    fn rows(count: usize) -> Vec<TrackRow> {
        (1..=count)
            .map(|index| TrackRow {
                id: i64::try_from(index).unwrap_or(0),
                path: format!("music/{index}.flac"),
                ..TrackRow::default()
            })
            .collect()
    }

    fn ids(rows: &[TrackRow]) -> Vec<i64> {
        rows.iter().map(|row| row.id).collect()
    }

    #[test]
    fn repeat_modes_use_the_wire_integers() {
        assert_eq!(repeat_to_int(RepeatMode::Off), 0);
        assert_eq!(repeat_to_int(RepeatMode::All), 1);
        assert_eq!(repeat_to_int(RepeatMode::One), 2);
        assert_eq!(repeat_to_int(RepeatMode::Unknown), 0);
        assert_eq!(repeat_from_int(2), RepeatMode::One);
        assert_eq!(repeat_from_int(7), RepeatMode::Off);
    }
}
