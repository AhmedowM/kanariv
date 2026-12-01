//! In-memory playback state, with no audio device behind it.
//!
//! The C++ engine answers `pos` from a clock rather than from a decode counter
//! (`Engine::position` is time-based), so the playhead a client sees is
//! reproducible without decoding anything: remember the offset the transport is
//! sitting at, when it started running from there, and the track length. Pausing
//! freezes the offset, stopping clears the track.
//!
//! The status sequence and its condvar are the `status_seq_` / `status_cv_` pair:
//! a mutating handler bumps it, and a `StatusWait` parks outside the dispatch lock
//! until it moves. Reads never bump it, which is the invariant `--watch` relies on
//! to avoid a reply storm.

use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Condvar, Mutex};
use std::time::{Duration, Instant};

use kanariv_ipc::model::{PlaybackState, RepeatMode};

/// `resumeEpsilon` in `dispatch_playback.cpp`: a persisted position within this
/// many seconds of an endpoint is not a mid-track resume.
pub const RESUME_EPSILON: f64 = 0.5;

/// The transport, as far as the daemon's replies are concerned.
#[derive(Clone, Debug)]
pub struct Playback {
    /// Current playback state.
    pub state: PlaybackState,
    /// Seconds into the track when the clock was last frozen.
    pub offset: f64,
    /// When `offset` became live; only meaningful while playing.
    pub running_since: Option<Instant>,
    /// Current track duration in seconds.
    pub duration: f64,
    /// Current track database ID (`0` if none).
    pub track_id: i64,
    /// Active queue database ID.
    pub queue_id: i64,
    /// Current output volume scalar (`0.0..=1.0+`).
    pub volume: f32,
    /// `EngineAccess::preMuteVolume`, restored when an unmute has no level.
    pub pre_mute_volume: f32,
    /// Whether shuffle is enabled.
    pub shuffle: bool,
    /// Active repeat mode.
    pub repeat: RepeatMode,
    /// `queue_.cursor`: the next position index in the active queue. Part of the
    /// persisted engine state, so it lives here rather than in the queue commands.
    pub cursor: i64,
    /// `queue_.perm`: the shuffle permutation over queue *positions*, which is what
    /// `queue list --order playback` reorders by and what the sidecar stores.
    pub shuffle_perm: Vec<i64>,
    /// `state_.currentPath`: the sidecar's track identity, which survives a library
    /// rebuild that changes the row id.
    pub current_path: String,
}

impl Default for Playback {
    fn default() -> Self {
        Self {
            state: PlaybackState::Stopped,
            offset: 0.0,
            running_since: None,
            duration: 0.0,
            track_id: 0,
            queue_id: 1,
            volume: 1.0,
            // The C++ engine's restore level starts at half scale: with no sidecar the
            // engine loads a default `EngineState`, whose `pre_mute_volume` is 0.5.
            pre_mute_volume: 0.5,
            shuffle: false,
            repeat: RepeatMode::Off,
            cursor: 0,
            shuffle_perm: Vec::new(),
            current_path: String::new(),
        }
    }
}

impl Playback {
    /// `Engine::position`: the frozen offset, or the clock advanced past it,
    /// clamped to the track length.
    #[must_use]
    pub fn position(&self) -> f64 {
        let raw = match self.running_since {
            Some(since) if self.state == PlaybackState::Playing => {
                self.offset + since.elapsed().as_secs_f64()
            }
            _ => self.offset,
        };
        if self.duration > 0.0 {
            raw.min(self.duration)
        } else {
            raw
        }
    }

    /// Returns `true` when the output volume is muted (`0.0`).
    #[must_use]
    pub fn muted(&self) -> bool {
        self.volume == 0.0
    }
}

/// The daemon's shared state: the transport behind one lock, plus the change
/// counter waiters park on.
///
/// One lock for the whole transport is deliberate: the C++ serializes every
/// handler under `dispatchMtx_`, so a reply never observes a half-applied command.
#[derive(Debug, Default)]
pub struct State {
    /// Transport state guarded by the state mutex.
    pub playback: Mutex<Playback>,
    /// `dispatchMtx_` (S2): one handler at a time, so the status sequence is a
    /// single ordered stream and no reply sees a half-applied mutation.
    pub dispatch: Mutex<()>,
    /// Condvar notified whenever [`State::note_changed`] advances `sequence`.
    pub changed: Condvar,
    /// Monotonic status sequence counter incremented on state-changing commands.
    pub sequence: AtomicU64,
    /// Set once shutdown begins so new commands are rejected immediately.
    pub shutting_down: AtomicBool,
    /// Set by `Shutdown` to ask the service run loop to exit.
    pub shutdown_requested: AtomicBool,
    /// Mutex paired with `shutdown_cv` for waking the service run loop.
    pub shutdown_lock: Mutex<()>,
    /// Condvar notified when `shutdown_requested` becomes `true`.
    pub shutdown_cv: Condvar,
}

impl State {
    /// Creates a new [`State`] initialized with the given [`Playback`] snapshot.
    #[must_use]
    pub fn new(playback: Playback) -> Self {
        Self {
            playback: Mutex::new(playback),
            dispatch: Mutex::new(()),
            changed: Condvar::new(),
            sequence: AtomicU64::new(0),
            shutting_down: AtomicBool::new(false),
            shutdown_requested: AtomicBool::new(false),
            shutdown_lock: Mutex::new(()),
            shutdown_cv: Condvar::new(),
        }
    }

    /// `noteStateChanged`: publish the new sequence, then wake the waiters.
    pub fn note_changed(&self) -> u64 {
        let next = self.sequence.fetch_add(1, Ordering::AcqRel) + 1;
        self.changed.notify_all();
        next
    }

    /// `waitForStatusChange`: park outside the dispatch lock until the sequence
    /// moves, and report whether it did before the budget ran out.
    #[must_use]
    pub fn wait_for_change(&self, timeout: Duration) -> bool {
        let seen = self.sequence.load(Ordering::Acquire);
        let deadline = Instant::now() + timeout;
        let guard = self
            .playback
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let mut guard = guard;
        loop {
            if self.sequence.load(Ordering::Acquire) != seen {
                return true;
            }
            if self.shutting_down.load(Ordering::Acquire) {
                return false;
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return false;
            }
            let (next, wait) = self
                .changed
                .wait_timeout(guard, remaining)
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            guard = next;
            if wait.timed_out() {
                return self.sequence.load(Ordering::Acquire) != seen;
            }
        }
    }

    /// A snapshot of the transport, taken under the lock.
    #[must_use]
    pub fn snapshot(&self) -> Playback {
        self.playback
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .clone()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_stopped_transport_reports_the_frozen_offset() {
        let playback = Playback {
            duration: 240.0,
            offset: 12.0,
            ..Playback::default()
        };
        assert!((playback.position() - 12.0).abs() < f64::EPSILON);
        assert_eq!(playback.state, PlaybackState::Stopped);
    }

    #[test]
    fn a_running_clock_advances_and_clamps() {
        let mut playback = Playback {
            duration: 0.05,
            state: PlaybackState::Playing,
            running_since: Some(Instant::now()),
            ..Playback::default()
        };
        std::thread::sleep(Duration::from_millis(20));
        assert!(playback.position() > 0.0);
        playback.duration = 0.01;
        let clamped = playback.position();
        assert!(
            (clamped - 0.01).abs() < f64::EPSILON,
            "the track length clamps the clock"
        );
    }

    #[test]
    fn zero_volume_is_mute_and_nothing_else_is_not() {
        let mut playback = Playback::default();
        assert!(!playback.muted());
        playback.volume = 0.0;
        assert!(playback.muted());
    }

    #[test]
    fn a_wait_wakes_on_a_change_and_expires_without_one() {
        let state = State::default();
        let before = state.sequence.load(Ordering::Acquire);
        assert!(
            !state.wait_for_change(Duration::from_millis(60)),
            "an idle wait must time out rather than hang"
        );
        assert_eq!(state.sequence.load(Ordering::Acquire), before);

        let waiter = {
            let shared = &state;
            std::thread::scope(|scope| {
                let handle = scope.spawn(move || shared.wait_for_change(Duration::from_secs(5)));
                std::thread::sleep(Duration::from_millis(30));
                shared.note_changed();
                handle.join()
            })
        };
        assert!(
            waiter.expect("waiter joined"),
            "a bump must release the parked waiter"
        );
        assert_eq!(state.sequence.load(Ordering::Acquire), before + 1);
    }
}
