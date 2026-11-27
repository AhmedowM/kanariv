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

    /// Everything the daemon polls out of the core on each tick.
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
        /// Path of the current track, empty when stopped.
        track: String,
        /// Hashed id of the audio callback thread, 0 until the engine attaches.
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

        /// Polls the core. Never blocks on a realtime lock.
        fn status(self: &CoreHost) -> HostStatus;

        /// Queues a path for playback.
        fn play(self: Pin<&mut CoreHost>, path: &str) -> Outcome;

        /// Names the calling thread through `kanariv::utils`.
        fn name_control_thread(self: Pin<&mut CoreHost>, name: &str) -> Outcome;

        /// Marks the calling thread realtime, so later entries are refused.
        fn forbid_current_thread(self: Pin<&mut CoreHost>);
    }
}
