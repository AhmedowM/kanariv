//! The `cxx` bridge declarations for the C++ core host (plan §15.1).
//!
//! This module is the only place the two languages meet. Everything here is a
//! control-plane call: the audio callback and the decode loop never appear,
//! because §15.1 forbids FFI on those paths. Failures come back as the wire
//! `StatusCode` number in a struct field rather than as a C++ exception, since
//! cxx's `Exception` carries a message only and the code would be lost.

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
        /// Hashed id of the audio callback thread, 0 until the core reports it.
        audio_thread_id: u64,
    }

    unsafe extern "C++" {
        include!("kanariv/core/host.hpp");

        /// Opaque owner of the C++ core; Rust holds it by `UniquePtr`.
        type CoreHost;

        /// Hashed id of the calling thread.
        fn thread_id() -> u64;

        /// Builds a host; the calling thread becomes the control thread.
        fn create_host() -> UniquePtr<CoreHost>;

        /// Opens the daemon's database and attaches an engine to it.
        fn attach(self: Pin<&mut CoreHost>, db_path: &str, simulated: bool) -> Outcome;

        /// Stops the engine's threads and persists its state.
        fn shutdown(self: Pin<&mut CoreHost>);

        /// Polls the core. Never blocks on a realtime lock.
        fn status(self: &CoreHost) -> HostStatus;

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

        /// Names the calling thread through `kanariv::utils`.
        fn name_control_thread(self: Pin<&mut CoreHost>, name: &str) -> Outcome;

        /// Marks the calling thread realtime, so later entries are refused.
        fn forbid_current_thread(self: Pin<&mut CoreHost>);
    }
}
