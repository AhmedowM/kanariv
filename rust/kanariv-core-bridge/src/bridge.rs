//! The `cxx` bridge declarations for the C++ core host (plan §15.1).
//!
//! This module is the only place the two languages meet. Everything here is a
//! control-plane call: the audio callback and the decode loop never appear,
//! because §15.1 forbids FFI on those paths. Failures come back as the wire
//! `StatusCode` number in a struct field rather than as a C++ exception, since
//! cxx's `Exception` carries a message only and the code would be lost.

use crate::storage::RustStorage;

/// The bridge namespace is the C++ one, so neither side needs a name alias.
#[cxx::bridge(namespace = "kanariv::core")]
#[allow(unsafe_code)] // Generated trampolines; hand-written unsafe stays forbidden.
pub(crate) mod ffi {
    /// Result of a control call that carries no payload.
    struct Outcome {
        /// Wire `kanariv::types::StatusCode` number; 0 means success.
        code: i32,
        /// Diagnostic text, empty on success.
        message: String,
    }

    /// One enumerated playback device, in the wire's field order.
    struct Device {
        id: String,
        name: String,
        is_default: bool,
    }

    /// The enumeration verdict beside its payload, so a realtime refusal is not
    /// indistinguishable from a host with no devices.
    struct DeviceList {
        code: i32,
        message: String,
        devices: Vec<Device>,
    }

    /// What the daemon reads out of the core on each poll.
    struct HostStatus {
        /// Wire `kanariv::types::StatusCode` number; 0 means the core answered.
        code: i32,
        /// Diagnostic text, empty on success.
        message: String,
        /// Wire `kanariv::types::PlaybackState` number.
        state: i32,
        /// Position within the current track, in milliseconds.
        position_ms: i64,
        /// Length of the current track, in milliseconds.
        duration_ms: i64,
        /// Master volume, 0.0 to 1.0.
        volume: f32,
        /// Track the engine is rendering, 0 when stopped.
        current_track_id: i64,
        /// Queue the engine is reading, 0 when nothing is attached.
        queue_id: i64,
        /// Whether the engine is playing its queue in shuffled order.
        shuffle: bool,
        /// Wire `kanariv::types::RepeatMode` number.
        repeat: i32,
        /// Hashed id of the audio callback thread, 0 until the core reports it.
        audio_thread_id: u64,
    }

    /// Real-time FFT spectrum snapshot from the core audio tap.
    struct SpectrumSnapshot {
        /// Wire `kanariv::types::StatusCode` number; 0 means the core answered.
        code: i32,
        /// Diagnostic text, empty on success.
        message: String,
        /// Whether playback is actively producing audio.
        active: bool,
        /// Normalized `0..=255` band levels.
        bands: Vec<u8>,
    }

    /// A row's measured half, which is what the audio side is asked to re-read after the
    /// daemon rewrote the file with `kanariv-tag`. No tag text crosses: writing tags is Rust.
    struct RowMeasure {
        /// Absolute path, UTF-8; the file the probe opens.
        path: String,
        /// Scan's full-file BLAKE3 instead of the sampled fingerprint used by tag writes.
        full_hash: bool,
        /// The values a probe may leave alone, carried in so "not re-read" means
        /// "still this" on both sides.
        size: i64,
        mtime: i64,
        duration: f64,
        sample_rate: u32,
        channels: u32,
        bitrate: i32,
        fingerprint: Vec<u8>,
    }

    /// The probe's verdict with the row it re-measured: `code` 0 means
    /// `fingerprint`..`bitrate` are what the C++ would have persisted.
    struct Reregistered {
        /// Wire `kanariv::types::StatusCode` number; 0 means the probe answered.
        code: i32,
        message: String,
        /// Whether `FFmpeg` extracted usable audio metadata; false clears scan-owned tags.
        metadata_ok: bool,
        size: i64,
        mtime: i64,
        duration: f64,
        sample_rate: u32,
        channels: u32,
        bitrate: i32,
        fingerprint: Vec<u8>,
    }

    /// The engine's release of a track, with the position it held when it let go.
    struct SuspendPoint {
        /// Wire `kanariv::types::StatusCode` number; 0 means the file handles are gone.
        code: i32,
        message: String,
        /// Seconds into the track, read before the transport clock froze.
        position: f64,
    }

    /// Loudness measurement of one decoded file (`kanariv::media::analyzeLoudness`).
    struct LoudnessMeasurement {
        /// Wire `kanariv::types::StatusCode` number; 0 means the measurement succeeded.
        code: i32,
        message: String,
        integrated_lufs: f64,
        true_peak_dbtp: f64,
        gain_db: f64,
        block_energies: Vec<f64>,
    }

    struct DbTrack {
        id: i64,
        size: i64,
        mtime: i64,
        duration: f64,
        play_count: i64,
        last_played: i64,
        date_added: i64,
        last_scanned: i64,
        library_id: i64,
        path: String,
        title: String,
        artist: String,
        album: String,
        album_artist: String,
        genre: String,
        cover_art_path: String,
        fingerprint: Vec<u8>,
        sample_rate: u32,
        channels: u32,
        bitrate: i32,
        year: i32,
        track_num: i32,
        disc_num: i32,
        rating: i32,
        dirty: bool,
        source_kind: i32,
        source_key: String,
        source_available: bool,
        source_display_name: String,
        replay_gain_track: f64,
        replay_gain_album: f64,
    }

    struct DbTrackResult {
        code: i32,
        message: String,
        track: DbTrack,
    }

    struct DbQueue {
        id: i64,
        name: String,
        repeat_mode: i32,
        temp: bool,
        library_id: i64,
    }

    struct DbQueueResult {
        code: i32,
        message: String,
        queue: DbQueue,
    }

    struct DbQueueListResult {
        code: i32,
        message: String,
        queues: Vec<DbQueue>,
    }

    struct DbBoolResult {
        code: i32,
        message: String,
        value: bool,
    }

    struct DbUsizeResult {
        code: i32,
        message: String,
        value: usize,
    }

    struct DbOptionalUsizeResult {
        code: i32,
        message: String,
        has_value: bool,
        value: usize,
    }

    struct DbHistoryEntry {
        id: i64,
        track_id: i64,
        started_at: i64,
        completed_at: i64,
        position_ms: i64,
        completion_pct: f64,
        queue_id: i64,
        title: String,
        artist: String,
        path: String,
        duration: f64,
    }

    struct DbHistoryListResult {
        code: i32,
        message: String,
        entries: Vec<DbHistoryEntry>,
    }

    struct DbLibraryStatsResult {
        code: i32,
        message: String,
        tracks: u64,
        queues: u64,
        playlists: u64,
        total_duration_ms: i64,
        total_play_time_ms: i64,
    }

    struct DbEngineState {
        queue_name: String,
        cursor_pos: i64,
        current_path: String,
        has_current_track_id: bool,
        current_track_id: i64,
        shuffle_perm: Vec<i64>,
        repeat_mode: i32,
        shuffle_enabled: bool,
        volume: f32,
        pre_mute_volume: f32,
        position_ms: i64,
    }

    struct DbEngineStateResult {
        code: i32,
        message: String,
        state: DbEngineState,
    }

    extern "Rust" {
        type RustStorage;

        fn get_track(self: &RustStorage, id: i64) -> DbTrackResult;
        fn find_by_path(self: &RustStorage, path: &[u8]) -> DbTrackResult;
        fn get_queue(self: &RustStorage, qid: i64) -> DbQueueResult;
        fn queue_exists(self: &RustStorage, qid: i64) -> DbBoolResult;
        fn list_queues(self: &RustStorage) -> DbQueueListResult;
        fn queue_count(self: &RustStorage, qid: i64) -> DbUsizeResult;
        fn queue_index_of(self: &RustStorage, qid: i64, track_id: i64) -> DbOptionalUsizeResult;
        fn queue_track_at(self: &RustStorage, qid: i64, index: i64) -> DbTrackResult;
        fn mark_played(
            self: &RustStorage,
            track_id: i64,
            started_at: i64,
            completion_pct: f64,
            duration_ms: i64,
            queue_id: i64,
        ) -> Outcome;
        fn list_history(self: &RustStorage, limit: i32) -> DbHistoryListResult;
        fn clear_history(self: &RustStorage) -> Outcome;
        fn library_stats(self: &RustStorage) -> DbLibraryStatsResult;
        fn load_state(self: &RustStorage) -> DbEngineStateResult;
        fn save_state(self: &RustStorage, state: &DbEngineState) -> Outcome;
    }

    unsafe extern "C++" {
        include!("kanariv/core/host.hpp");

        /// Opaque owner of the C++ core; Rust holds it by `UniquePtr`.
        type CoreHost;

        /// Hashed id of the calling thread.
        fn thread_id() -> u64;

        /// Builds a host; the calling thread becomes the control thread.
        fn create_host() -> UniquePtr<CoreHost>;

        /// Attaches an engine backed by Rust-owned persistence (`kanariv-db`).
        fn attach(self: Pin<&mut CoreHost>, storage: Box<RustStorage>, simulated: bool) -> Outcome;

        /// Stops the engine's threads and persists its state.
        fn shutdown(self: Pin<&mut CoreHost>);

        /// Polls the core. Never blocks on a realtime lock.
        fn status(self: &CoreHost) -> HostStatus;

        /// Computes real-time spectrum bands from the active audio tap.
        fn spectrum_bands(self: &CoreHost, bands: u16) -> SpectrumSnapshot;

        /// Starts the active queue from its cursor.
        fn play(self: Pin<&mut CoreHost>, queue_id: i64) -> Outcome;

        /// Plays one track by id (`kanariv::engine::Engine::playTrack`).
        fn play_track(self: Pin<&mut CoreHost>, track_id: i64) -> Outcome;

        /// Suspends output, keeping the position.
        fn pause(self: Pin<&mut CoreHost>) -> Outcome;

        /// Resumes a paused track.
        fn resume(self: Pin<&mut CoreHost>) -> Outcome;

        /// Stops output and resets the position.
        fn stop(self: Pin<&mut CoreHost>) -> Outcome;

        /// Advances to the next queue item.
        fn next(self: Pin<&mut CoreHost>) -> Outcome;

        /// Returns to the previous queue item.
        fn prev(self: Pin<&mut CoreHost>) -> Outcome;

        /// Seeks within the current track, in seconds.
        fn seek(self: Pin<&mut CoreHost>, seconds: f64) -> Outcome;

        /// Sets the master volume.
        fn set_volume(self: Pin<&mut CoreHost>, gain: f32) -> Outcome;

        /// Advances one synchronous decode-pump + monitor tick (single-threaded hosts).
        fn tick(self: Pin<&mut CoreHost>) -> Outcome;

        /// Registers an in-memory audio buffer keyed by source key for `SourceResolver`.
        fn register_memory_source(self: Pin<&mut CoreHost>, key: &str, bytes: &[u8]) -> Outcome;

        /// Removes a previously registered in-memory audio buffer.
        fn unregister_memory_source(self: Pin<&mut CoreHost>, key: &str);

        /// Extends the engine's shuffle permutation after an append (`EngineAccess::noteEnqueued`).
        fn note_enqueued(self: Pin<&mut CoreHost>, queue_id: i64, count: usize);

        /// Remaps it after one queue position moved (`EngineAccess::noteQueueMoved`).
        fn note_queue_moved(self: Pin<&mut CoreHost>, queue_id: i64, from: usize, to: usize);

        /// The engine's permutation for a queue, empty when shuffle does not apply.
        fn shuffle_perm(self: Pin<&mut CoreHost>, queue_id: i64) -> Vec<i64>;

        /// Sets the unmute restore level the engine persists (`EngineAccess::setPreMuteVolume`).
        fn set_pre_mute_volume(self: Pin<&mut CoreHost>, gain: f32) -> Outcome;

        /// Turns the engine's shuffle mode on or off (`Engine::setShuffle`).
        fn set_shuffle(self: Pin<&mut CoreHost>, on: bool) -> Outcome;

        /// Flips it (`Engine::toggleShuffle`), which is `queue shuffle` with no argument.
        fn toggle_shuffle(self: Pin<&mut CoreHost>) -> Outcome;

        /// Sets the repeat mode (`Engine::setRepeat`), as its wire number.
        fn set_repeat(self: Pin<&mut CoreHost>, mode: i32) -> Outcome;

        /// Makes another queue the active one (`Engine::switchQueue`).
        fn switch_queue(self: Pin<&mut CoreHost>, queue_id: i64) -> Outcome;

        /// Names the calling thread through `kanariv::utils`.
        fn name_control_thread(self: Pin<&mut CoreHost>, name: &str) -> Outcome;

        /// Marks the calling thread realtime, so later entries are refused.
        fn forbid_current_thread(self: Pin<&mut CoreHost>);

        /// Enumerates playback devices through the C++ audio layer.
        fn list_devices(self: &CoreHost) -> DeviceList;

        /// The C++ legacy-index rule; -1 means the reference is not an index.
        fn legacy_device_index(self: &CoreHost, key: &str) -> i64;

        /// Opens the selected output and plays the C++-owned fixture tone when asked.
        fn test_device(self: &CoreHost, id: &str, tone: bool) -> Outcome;

        /// Re-reads a row's measured columns the way `reregisterTrackRow` does: the BLAKE3
        /// fingerprint, the stat, and the `FFmpeg` probe. Writing the tags is Rust's job.
        fn probe_row(self: &CoreHost, measure: RowMeasure) -> Reregistered;

        /// Releases the decoder's hold on the loaded track and reports where it was.
        fn suspend_current_track(self: Pin<&mut CoreHost>) -> SuspendPoint;

        /// Reopens a track after its file was rewritten, from the row the daemon stored.
        fn resume_after_tag_write(
            self: Pin<&mut CoreHost>,
            track_id: i64,
            position: f64,
            was_paused: bool,
        ) -> Outcome;

        /// Checks whether the calling thread is marked realtime on this host.
        fn check_realtime(self: &CoreHost, entry: &str) -> Outcome;

        /// Decodes one file and measures its ReplayGain 2.0 loudness without holding `mutex_`.
        fn analyze_loudness(self: &CoreHost, path: &str) -> LoudnessMeasurement;

        /// Re-entrant file loudness measurement after the caller checked `check_realtime`.
        fn analyze_loudness_file(path: &str) -> LoudnessMeasurement;

        /// Ephemeral preview player for `kanariv preview`.
        type PreviewHost;

        /// Allocates an empty preview player wrapper.
        fn create_preview() -> UniquePtr<PreviewHost>;

        /// Creates a `Player`, opens `path`, and starts playback.
        fn open_and_play(self: Pin<&mut PreviewHost>, path: &str) -> Outcome;

        /// True while the preview player remains in `PlaybackState::Playing`.
        fn is_playing(self: &PreviewHost) -> bool;

        /// Stops active preview playback cleanly.
        fn stop(self: Pin<&mut PreviewHost>);
    }
}
