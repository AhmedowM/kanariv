#pragma once

#include <cstdint>

/**
 * @file wire.hpp
 * @brief Dep-free wire vocabulary shared by the engine and the IPC layer.
 * @defgroup kanariv_types kanariv wire value types
 * @details First inhabitant of the `kanariv::types` layer: plain scalar types
 * that both `kanariv::engine` and `kanariv::ipc` depend on, so neither component
 * has to include the other. `RepeatMode` and `PlaybackState` cross the
 * daemon/client boundary (fields of `kanariv::ipc::Status` and of several
 * commands) and have a fixed `std::uint8_t` underlying type. Their JSON wire
 * text lives in `types/format.hpp`, together with its inverse.
 *
 * These values are owned directly by `kanariv::types`. This
 * layer is deliberately dependency-free (no `fwd.hpp`, no std headers) so it
 * can sit at the bottom of the component graph.
 */

namespace kanariv::types {

/**
 * @brief Timestamp unit for every persisted and wire-carried time value.
 * @ingroup kanariv_types
 * @details Epoch milliseconds (UTC). Every `*_at`, `*_added`, `*_scanned` and
 * `*_played` record field uses this unit, the database stores it as an INTEGER,
 * and the IPC codecs pass it through unchanged.
 */
using UnixMillis = std::int64_t;

/**
 * @brief Repeat mode for queue advancement.
 * @ingroup kanariv_types
 * @details Controls wrap behaviour in Engine::queueNextLocked and
 * Engine::queuePrevLocked when the cursor reaches the end or start.
 * - `Off`: linear; shuffle wrappers reshuffle and non-shuffle wraps to 0.
 * - `All`: same wrap as Off; single-track repeat is only via `One`.
 * - `One`: repeats the current track without advancing the cursor.
 * @see kanariv::ipc::Status
 */
enum class RepeatMode : std::uint8_t {
    Off = 0, ///< Advance normally and wrap according to the active queue mode.
    All = 1, ///< Repeat the queue after its last item.
    One = 2  ///< Repeat the current track without advancing.
};

// The wire order is authoritative: persisted columns and IPC payloads encode
// these values. Changing an enumerator value is a storage/wire break.
static_assert(static_cast<int>(RepeatMode::Off) == 0, "RepeatMode::Off wire value changed");
static_assert(static_cast<int>(RepeatMode::All) == 1, "RepeatMode::All wire value changed");
static_assert(static_cast<int>(RepeatMode::One) == 2, "RepeatMode::One wire value changed");

/**
 * @brief Playback state machine (wire value).
 * @ingroup kanariv_types
 * @details The process-wide playback vocabulary: the engine's transport state
 * and the player's fault state share this enum.
 * State transitions (Engine):
 * - `Stopped -> Playing` via Engine::play().
 * - `Playing -> Paused` via Engine::pause().
 * - `Paused -> Playing` via Engine::resume() / play() resume path.
 * - `Playing -> Playing` (restart) via play() when already playing (seek 0).
 * - Any -> `Stopped` via Engine::stop().
 * `Error` is the player's arm: a decoder or audio-device failure ends
 * playback and only a reopen clears it. The engine never emits it, so it does
 * not appear in `ipc::Status` payloads.
 * @see kanariv::ipc::Status
 */
enum class PlaybackState : std::uint8_t {
    Stopped = 0, ///< No track is currently playing.
    Ready = 1,   ///< The engine is initialized and ready to play.
    Playing = 2, ///< Audio playback is active.
    Paused = 3,  ///< Playback is paused with the current position retained.
    Error = 4    ///< Playback stopped on a decoder/device failure; reopen to play.
};

/**
 * @brief ReplayGain normalization mode.
 * @ingroup kanariv_types
 */
enum class ReplayGainMode : std::uint8_t {
    Off = 0,   ///< No replay gain (raw volume).
    Track = 1, ///< Per-track gain normalization (replay_gain_track).
    Album = 2, ///< Per-album gain normalization (replay_gain_album).
};
// Both Track and Album consume TrackRow::replayGainTrack / replayGainAlbum, which
// only kanariv::library::analyzeLibrary writes (as the last step of the explicit
// analysis pass). Album mode falls back to the track gain when the album column
// is still 0 (unanalyzed); 0 in both columns means the mode is a no-op.

/**
 * @brief Starting position policy when activating a queue or track.
 * @ingroup kanariv_types
 */
enum class TrackPosition : std::uint8_t {
    SavedPosition = 0, ///< Resume at the queue's saved entry and timestamp.
    TrackStart = 1,    ///< Start the selected entry from the beginning (default).
};
static_assert(static_cast<int>(TrackPosition::SavedPosition) == 0);
static_assert(static_cast<int>(TrackPosition::TrackStart) == 1);

/**
 * @brief Insertion or move target relative to the active playback order.
 * @ingroup kanariv_types
 */
enum class QueueInsertTarget : std::uint8_t {
    Append = 0,     ///< Add after all entries already scheduled in the current cycle.
    Next = 1,       ///< Add immediately after the currently playing entry.
    AtPosition = 2, ///< Add at the requested zero-based position in visible playback order.
};
static_assert(static_cast<int>(QueueInsertTarget::Append) == 0);
static_assert(static_cast<int>(QueueInsertTarget::Next) == 1);
static_assert(static_cast<int>(QueueInsertTarget::AtPosition) == 2);

/**
 * @brief Policy for applying shuffle to a queue mid-playback.
 * @ingroup kanariv_types
 */
enum class ShuffleMode : std::uint8_t {
    Upcoming = 0,  ///< Keep current entry and already-played prefix fixed; shuffle upcoming.
    All = 1,       ///< Keep current entry first, shuffle all other entries.
    NextCycle = 2, ///< Leave current cycle unchanged; apply new order at next cycle/start.
};
static_assert(static_cast<int>(ShuffleMode::Upcoming) == 0);
static_assert(static_cast<int>(ShuffleMode::All) == 1);
static_assert(static_cast<int>(ShuffleMode::NextCycle) == 2);

/**
 * @brief Repeat-cycle shuffle policy persisted per queue.
 * @ingroup kanariv_types
 */
enum class ShuffleCyclePolicy : std::uint8_t {
    Reshuffle = 0, ///< Generate a new shuffle order at each repeated cycle (default).
    Reuse = 1,     ///< Repeat the same saved shuffle order.
};
static_assert(static_cast<int>(ShuffleCyclePolicy::Reshuffle) == 0);
static_assert(static_cast<int>(ShuffleCyclePolicy::Reuse) == 1);

/**
 * @brief Policy when removing or clearing the currently playing queue entry.
 * @ingroup kanariv_types
 */
enum class PlayingEntryPolicy : std::uint8_t {
    FinishCurrent = 0,  ///< Remove entry, let audio finish, then continue with next (default).
    StopAndAdvance = 1, ///< Stop audio immediately and play next remaining entry (or stop).
    Stop = 2,           ///< Remove entry and stop playback without advancing.
    Reject = 3,         ///< Fail with StatusCode::State if the playing entry is targeted.
};
static_assert(static_cast<int>(PlayingEntryPolicy::FinishCurrent) == 0);
static_assert(static_cast<int>(PlayingEntryPolicy::StopAndAdvance) == 1);
static_assert(static_cast<int>(PlayingEntryPolicy::Stop) == 2);
static_assert(static_cast<int>(PlayingEntryPolicy::Reject) == 3);

} // namespace kanariv::types
