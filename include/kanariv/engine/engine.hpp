#pragma once

// Lifecycle
/**
 * @file engine.hpp
 * @brief Playback engine -- state machine, gapless, decode/monitor loops and persistence.
 * @ingroup kanariv_engine
 * @details Core `Engine` class (`kanariv.engine` re-exports it via `engine.hpp`).
 * History/shuffle internals live in src/engine/ (NOT installed).
 * Core class is Engine which owns:
 * - Playback state machine (`Stopped -> Playing -> Paused -> Playing`,
 *   next/prev with shuffle/repeat, see queueNextLocked/queuePrevLocked).
 * - Gapless transition: the shared playback pipeline prerolls its ring to half
 *   capacity before the device starts and its producer thread continuously
 *   refills it from the engine's Source; engineTick arms gaplessArmed_ (CAS
 *   0->1) when remaining <= gaplessMs (300 ms) and calls next().
 * - Threads: the pipeline's producer thread runs the engine's Source (SPSC
 *   ring, decodeMtx_, per-chunk generation token); monitorLoop runs on
 *   monitorThread_ polling every pollMs (default 10 ms) via monMtx_/monCv_
 *   and calling engineTick() (history + progress + gapless).
 * - Persistence: engine state (shuffle, repeat, cursor, current track, volume,
 *   shuffle permutation, active queue) is loaded at attach and saved on
 *   transport transitions through the `contracts::IPlaybackStateStore` port.
 * - History: doHistoryMark uses shouldMarkPlayed(historyThresholdPct/Secs)
 *   with atomic CAS on markedPlayed_ and a database-owned transaction.
 * Locking: two engine mutexes with a documented ownership split and a fixed
 * order -- `queueMutex_` then `decodeMtx_` then the pipeline's own graph
 * mutex; never the reverse.
 * - `queueMutex_` (timed mutex) owns `state_`, `currentTrack_`, `startedMs_`
 *   and the compound invariant of `queue_` (cursor + shuffle permutation).
 *   Fast/monitor paths try_lock; transport commands (play/next/prev/pause/
 *   stop/seek) wait boundedly (500 ms) and report Busy on timeout.
 * - `decodeMtx_` (mutex) owns the decoders (`reader_`/`decoder_`), `duration_`,
 *   `suspendPos_` and the fade / crossfade counters. The audio graph itself
 *   (ring, sink, producer thread, position clock) belongs to the shared
 *   `player::detail::Pipeline`, whose control operations serialize internally
 *   and never wait on the producer.
 * - Crossfade fields are mutated only by the producer thread under `decodeMtx_`;
 *   `std::atomic<bool> crossfadeActive_` is the lock-free signal the monitor
 *   thread observes (it never reads the crossfade members themselves).
 * - Lock-free readers use only the atomics published by the owning writer
 *   (`playbackState_`, `hasCurrent_`, `state_.currentTrackId`, `volume_`,
 *   `markedPlayed_`, `gaplessArmed_`). Persistence and history operations go
 *   through the backend-neutral contracts::Storage ports and never hold
 *   `decodeMtx_` across a database write.
 * Events: a bounded event queue (64 slots) with drop-on-full, dispatched via
 * pushEvent to callbacks under cbMutex_.
 * Implementation details (atomics, threads, mpsc queue, ring, DB rows) live
 * in src/engine/engine.cpp behind Engine::Impl (pimpl) so this header stays
 * cheap; the public API is unchanged.
 */

#include <array>
#include <cstddef>
#include <cstdint>
#include <expected>
#include <functional>
#include <kanariv/contracts/storage.hpp>
#include <kanariv/engine/config.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/parametric_band.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::engine {

class QueueManager;
class CurrentTrackView;
class EngineEventBus;

namespace detail {
/**
 * @brief Service-only access to `Engine`'s implementation.
 * @ingroup kanariv_engine
 * @details Declared here so `Engine` can name it as its single friend; the
 * definition lives in the internal header `src/engine/engine_access.hpp` and
 * is never installed.
 */
struct EngineAccess;
} // namespace detail

/**
 * @brief Main playback engine -- queue, decoding, gapless, history and persistence.
 * @ingroup kanariv_engine
 * @details See file-level docs for state machine, threading and persistence.
 * Public mutators that touch the queue state use `tryLockQueue()` (non-blocking,
 * `Busy` on contention); transport commands (play/next/prev/pause/stop/seek)
 * instead wait up to 500 ms via `tryLockQueueFor()` so a colliding command
 * executes instead of failing. The lock order is `queueMutex_` then
 * `decodeMtx_` then the playback pipeline's graph mutex. `currentTrack_`,
 * `startedMs_` and `state_` are queue-lock state; `duration_`, `suspendPos_`
 * and the decoders are decode-lock state, while the audio graph (ring, sink,
 * producer thread, position clock) belongs to the shared pipeline. Published
 * atomics (`playbackState_`, `hasCurrent_`,
 * `volume_`, `markedPlayed_`, `gaplessArmed_`, `crossfadeActive_` and the
 * atomic fields of `state_`) keep the lock-free API surfaces consistent.
 *
 * Error codes: `InvalidArg` (null/empty args), `State` (no db / not
 * playing/paused), `NotFound` (empty queue / no event), `Busy` (queue
 * locked / transaction begin failed), `Internal` (SQLite / decoder),
 * `NoMem` (perm too large).
 *
 * Thread safety: thread-safe for concurrent play/pause/next/prev/stop/seek/
 * setVolume/position/currentTrackId and the other accessors; each call either
 * takes the documented lock or reads a published atomic. `queueMutex_` is
 * try_lock on fast paths and bounded-wait on transport commands, so callers
 * must still handle Busy (budget exceeded).
 * @see kanariv::types::PlaybackState
 * @see kanariv::engine::EngineConfig
 */
class KANARIV_API Engine final {
  public:
    using ExpectedVoid = kanariv::utils::Expected<void>; ///< Void or Error.
    using ExpectedEngine =
        kanariv::utils::Expected<std::unique_ptr<Engine>>; ///< Engine ptr or Error.
    /// Host-supplied reader factory for non-filesystem tracks (e.g. WASM MemorySource or Android
    /// SAF).
    using SourceResolver =
        std::function<kanariv::utils::Expected<std::unique_ptr<kanariv::media::Reader>>(
            const kanariv::types::TrackRow&)>;

    /**
     * @brief Creates an Engine with no database attached.
     * @ingroup kanariv_engine
     * @param cfg Engine configuration (poll/gapless/history thresholds).
     * @return Owning Engine or Error from init().
     * @details Creates the playback pipeline and optionally monitorThread_ via
     * init().
     * No database is opened; optionally attach persistence with
     * attachStorage().
     * @par Thread safety
     * Thread-safe; constructs internal atomics/threads.
     * @see attachStorage
     */
    static ExpectedEngine create(const kanariv::engine::EngineConfig& cfg = {});

    /**
     * @brief Attaches already-open persistence ports.
     * @ingroup kanariv_engine
     * @param storage Complete port aggregate (every port populated and open).
     * @return Success or Error InvalidArg / loadState failure.
     * @retval StatusCode::InvalidArg if a port is missing or the store is closed.
     * @par Ownership
     * The engine retains shared ownership of every port and keeps them attached
     * until shutdown or replacement; callers may release their own copies after
     * this call returns.
     * @par Thread safety
     * Thread-safe; loads persisted state under the queue lock.
     * @see loadState
     */
    ExpectedVoid attachStorage(kanariv::contracts::Storage storage);

    /** @brief Tears down threads and persists state. @ingroup kanariv_engine */
    ~Engine();

    /**
     * @brief Shuts down monitor/decode threads and persists state.
     * @ingroup kanariv_engine
     * @details Stops monRun_/decodeRun_, notifies cvs, joins jthreads
     * via request_stop(), persists cursorPos from queue_.cursor via
     * saveState(), then stops AudioOutput and resets decoder/reader/ring.
     * Idempotent.
     * @par Thread safety
     * Thread-safe; joins threads and locks where needed.
     */
    void shutdown();

    /**
     * @brief Starts or resumes playback.
     * @ingroup kanariv_engine
     * @param queueId Active queue id (0 defaults to 1).
     * @return Success or Error State/Busy/NotFound/Internal.
     * @retval StatusCode::State if no db.
     * @retval StatusCode::Busy if the queue stays contended past the wait budget.
     * @retval StatusCode::NotFound if queue empty, or track file not
     * playable without allowSimulatedPlayback.
     * @retval StatusCode::Device if the audio device cannot be created
     * without allowSimulatedPlayback.
     * @details State machine:
     * - Paused -> Playing: resume (no dequeue), restart monotonic clock,
     *   start AudioOutput. Fails State when the paused track is suspended
     *   for a tag write (no decoder to start; the daemon reopens it).
     * - Playing -> Playing: restart current track (seek 0 under decodeMtx_,
     *   ring reset).
     * - Stopped -> Playing: queueNextLocked under queueMutex_ (bounded
     *   500 ms wait), then doPlayTrack.
     * @par Blocking
     * Gapless playback requests the next track's preroll before returning and pushes a
     * `TrackStarted` event when playback begins.
     * @par Thread safety
     * Thread-safe; Stopped path waits boundedly on queueMutex_, decoder
     * under decodeMtx_.
     * @see pause
     * @see resume
     * @see stop
     */
    // Playback transport
    /**
     * @brief Starts or resumes playback on the active queue.
     * @ingroup kanariv_engine
     */
    ExpectedVoid play();

    /**
     * @brief Plays a specific queue occurrence by stable entry ID.
     * @ingroup kanariv_engine
     * @param entryId Stable QueueItem::id in the active queue.
     */
    ExpectedVoid playEntry(int64_t entryId);

    /**
     * @brief Plays the first occurrence of @p trackId in the active queue's playback order.
     * @ingroup kanariv_engine
     * @param trackId TrackRow id to select (must be in the active queue).
     * @return Success or Error NotFound/InvalidArg/Busy/Device.
     */
    ExpectedVoid playTrack(int64_t trackId);

    /**
     * @brief Pauses playback.
     * @ingroup kanariv_engine
     * @return Success or Error State/Busy.
     * @retval StatusCode::State if not playing.
     * @retval StatusCode::Busy if `queueMutex_` stays contended past the wait
     * budget; playback and the persisted state are left untouched (retry).
     * @details Waits boundedly (500 ms) on `queueMutex_`, then stops the
     * output and saves the paused position under `decodeMtx_`.
     * @par Thread safety
     * Thread-safe; takes `queueMutex_` then `decodeMtx_` (the engine's
     * queue-to-decode lock order).
     */
    ExpectedVoid pause();

    /**
     * @brief Resumes from paused.
     * @ingroup kanariv_engine
     * @return Success or Error State if not paused, or if the paused track is
     * suspended for a tag write (the decoder is closed; only
     * the daemon's tag-write path may reopen it).
     * @par Thread safety
     * Thread-safe; notifies decode/monitor cvs.
     */
    ExpectedVoid resume();

    /**
     * @brief Stops playback and resets position/ring.
     * @ingroup kanariv_engine
     * @return Success, or Error Busy when the queue lock stays contended past
     * the wait budget.
     * @retval StatusCode::Busy if `queueMutex_` cannot be acquired; playback
     * state, cursor and persisted position are left untouched so the caller
     * can retry.
     * @details Waits boundedly (500 ms) for `queueMutex_`, then, under that
     * lock: clears the resume position, moves the queue cursor back onto the
     * stopped track (by track identity, mapped through the shuffle
     * permutation when one is active), persists the cursor, tears down
     * decoder/output/ring under `decodeMtx_`, and saves state. An
     * already-stopped engine returns success without touching anything.
     * @par Thread safety
     * Thread-safe; takes `queueMutex_` then `decodeMtx_` (the engine's
     * queue-to-decode lock order).
     * @see play
     */
    ExpectedVoid stop();

    /**
     * @brief Seeks to a position in the current track.
     * @ingroup kanariv_engine
     * @param seconds Target position in seconds [0, duration].
     * @return Success or Error State/InvalidArg/Internal/Busy.
     * @retval StatusCode::State if no current track, or the track is
     * suspended for a tag write (no decoder to seek).
     * @retval StatusCode::InvalidArg if seconds is NaN/inf/negative.
     * @retval StatusCode::Internal if decoder seek fails (state restored).
     * @retval StatusCode::Busy if `queueMutex_` stays contended past the wait
     * budget; nothing is changed (retry).
     * @details Waits boundedly (500 ms) for `queueMutex_` (lock order
     * queue-to-decode), then holds decodeMtx_ to serialize with the producer's
     * Source (decoder_->decode) and to clamp the target against `duration_`,
     * then repositions the shared pipeline (clock, ring and source seek in one
     * serialized operation).
     * The playback state found on entry is restored afterwards (and after a
     * failed seek), so seeking while paused does not start audio and seeking
     * while stopped does not begin playback.
     * @par Thread safety
     * Thread-safe; takes `queueMutex_` then `decodeMtx_`.
     */
    ExpectedVoid seek(double seconds);

    /**
     * @brief Sets playback volume and persists it.
     * @ingroup kanariv_engine
     * @param g Volume in [0,1] (clamped; NaN/inf -> 0).
     * @return Success (always).
     * @details Updates volume_ atomically first (so a contended lock never
     * loses the new level), then takes `queueMutex_` best-effort to publish
     * state_.volume and persist via saveState(), and `decodeMtx_` to forward
     * to AudioOutput::setVolume. Returns success even when both locks are
     * contended; the persisted value is refreshed by the next save.
     * @par Thread safety
     * Thread-safe; atomic volume plus queue-then-decode locks.
     */
    ExpectedVoid setVolume(float g);

    // Playback state
    /** @brief Returns current volume [0,1]. @ingroup kanariv_engine
     * @return Volume level (atomic load, relaxed). */
    float volume() const noexcept;
    /** @brief Returns current playback state. @ingroup kanariv_engine
     * @return PlaybackState (atomic load, acquire). */
    kanariv::types::PlaybackState playbackState() const noexcept;

    // Sub-domain facets
    /** @brief Returns the authoritative multi-queue manager. @ingroup kanariv_engine */
    QueueManager& queueManager() noexcept;
    /** @brief Returns the authoritative multi-queue manager (read-only). @ingroup kanariv_engine */
    const QueueManager& queueManager() const noexcept;

    /** @brief Returns a read-only view of the currently loaded/active track.
     * @ingroup kanariv_engine */
    CurrentTrackView currentTrack() const noexcept;

    /** @brief Returns the engine's event and callback bus. @ingroup kanariv_engine */
    EngineEventBus events() noexcept;

    /** @brief Update live inline DSP settings (EQ, limiter, balance, mono, crossfeed). */
    void setDspSettings(bool eqEnabled, bool limiterEnabled, double preampDb,
                        const std::array<double, 10>& gainsDb, float balance, bool mono,
                        std::uint8_t crossfeedPreset) noexcept;

    /** @brief Read currently applied inline DSP settings. */
    void dspSettings(bool& eqEnabled, bool& limiterEnabled, double& preampDb,
                     std::array<double, 10>& gainsDb, float& balance, bool& mono,
                     std::uint8_t& crossfeedPreset) const noexcept;

    /** @brief Set pitch-preserving playback speed in `[0.5, 2.0]` (signalsmith-stretch). */
    void setPlaybackSpeed(double speed) noexcept;

    /** @brief Read current pitch-preserving playback speed (`1.0` = neutral passthrough). */
    [[nodiscard]] double playbackSpeed() const noexcept;

    /** @brief Set independent pitch shift in semitones `[-12.0, 12.0]` (`0.0` = neutral). */
    void setPlaybackPitchSemitones(double semitones) noexcept;

    /** @brief Read current independent pitch shift in semitones (`0.0` = neutral). */
    [[nodiscard]] double playbackPitchSemitones() const noexcept;

    /** @brief Set sleep timer fade-out gain multiplier in `[0.0f, 1.0f]`. */
    void setSleepFadeGain(float gain) noexcept;

    /** @brief Replace the series parametric EQ stage settings. */
    using ParametricBand = kanariv::types::ParametricBand;
    void setParametricEq(bool enabled, std::span<const ParametricBand> bands);

    /** @brief Read the series parametric EQ enabled flag and bands. */
    void parametricEq(bool& enabled, std::vector<ParametricBand>& bands) const;

    /**
     * @brief Live-updatable playback transition & normalization policy.
     * @ingroup kanariv_engine
     */
    struct PlaybackPolicy {
        kanariv::types::ReplayGainMode replayGain{kanariv::types::ReplayGainMode::Off};
        int fadeInMs{0};
        int fadeOutMs{0};
        int crossfadeMs{0};
        int interTrackGapMs{0};
        int gaplessMs{300};
        int historyThresholdPct{60};
        int historyThresholdSecs{90};
    };

    /**
     * @brief Update ReplayGain, fade, crossfade, and inter-track gap settings live.
     * @ingroup kanariv_engine
     * @details Thread-safe; takes effect immediately for the active track's
     * ReplayGain multiplier and fade-out window, and on subsequent transitions
     * for crossfade / gap / fade-in.
     */
    void setPlaybackPolicy(const PlaybackPolicy& policy) noexcept;

    /** @brief Read the currently active playback transition & normalization policy. */
    [[nodiscard]] PlaybackPolicy playbackPolicy() const noexcept;

    /**
     * @brief Advances to the next track per RepeatMode/shuffle.
     * @ingroup kanariv_engine
     * @return Success or Error State/Busy/NotFound/Device.
     * @details Delegates to advanceLocked with a 500 ms queue-lock budget,
     * so a colliding skip waits instead of failing Busy. Fast-path: if
     * !shuffle && repeat==One && hasCurrent, seeks decoder to 0 under
     * decodeMtx_ and resets ring without touching the queue.
     * @par Thread safety
     * Thread-safe; fast-path locks decodeMtx_, otherwise queueMutex_.
     * @see queueNextLocked
     * @see doPlayTrack
     */
    ExpectedVoid next();

    /**
     * @brief Moves to the previous track.
     * @ingroup kanariv_engine
     * @return Success or Error State/Busy/NotFound/Device ("at start"/"no perm").
     * @details Bounded 500 ms wait on queueMutex_, then queuePrevLocked + doPlayTrack.
     * Shuffle path steps cursor back by 2 and clamps; non-shuffle mirrors.
     * @par Thread safety
     * Thread-safe; try_lock on queueMutex_.
     * @see queuePrevLocked
     */
    ExpectedVoid prev();

    /**
     * @brief Read-only peek of the next track in active playback order (shuffle/repeat aware).
     * @ingroup kanariv_engine
     */
    [[nodiscard]] std::optional<kanariv::types::TrackRow> peekNext() const;

    /**
     * @brief Read-only peek of the previous track in active playback order (shuffle/repeat aware).
     * @ingroup kanariv_engine
     */
    [[nodiscard]] std::optional<kanariv::types::TrackRow> peekPrev() const;

    /**
     * @brief Registers a host-supplied reader resolver for opening tracks.
     * @ingroup kanariv_engine
     * @param resolver Callback invoked before falling back to `FileReader::open`.
     *        Pass an empty function to restore default filesystem opening.
     */
    void setSourceResolver(SourceResolver resolver);

    /**
     * @brief Advances one synchronous decode-pump and monitor tick.
     * @ingroup kanariv_engine
     * @details Intended for single-threaded hosts (such as WebAssembly without
     * pthreads) when `EngineConfig::enableProducerThread` and/or
     * `EngineConfig::enableMonitorThread` are false.
     * @return Success (always).
     */
    ExpectedVoid tick();

  private:
    // The members below are service-only: they are not part of the public
    // playback API. `detail::EngineAccess` (src/engine/engine_access.hpp) is
    // the single friend that lets `src/service` reach them.
    friend struct engine::detail::EngineAccess;
    friend class QueueManager;
    friend class CurrentTrackView;
    friend class EngineEventBus;

    /**
     * @brief Constructs Engine with config defaults applied.
     * @ingroup kanariv_engine
     * @param cfg kanariv::engine::EngineConfig; zero poll/gapless/history values are replaced by
     * defaults.
     * @details Applies defaults: pollMs 10, gaplessMs 300, historyThresholdPct 60,
     * historyThresholdSecs 90; initializes atomics and copies callbacks.
     */
    explicit Engine(const kanariv::engine::EngineConfig& cfg);

    struct Impl;
    std::unique_ptr<Impl> impl_;
    std::unique_ptr<QueueManager> queueManager_;
};

/**
 * @brief Read-only facet for inspecting the currently active/loaded track.
 * @ingroup kanariv_engine
 */
class KANARIV_API CurrentTrackView final {
  public:
    /** @brief Returns current track id (or persisted id when stopped). */
    int64_t id() const noexcept;
    /** @brief Returns current track playback position in seconds. */
    double positionSeconds() const noexcept;
    /** @brief Returns current track duration in seconds. */
    double durationSeconds() const noexcept;
    /** @brief Copies recent mono PCM samples from the active audio tap. */
    bool copyRecentPcm(std::span<float> out, std::uint32_t& sampleRateOut) const noexcept;
    /** @brief Copies only new mono PCM samples written since @p cursor. */
    bool copyPcmSince(std::span<float> out, std::uint32_t& sampleRateOut, std::uint64_t& cursor,
                      std::size_t& countOut) const noexcept;
    bool copyStereoPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                            std::uint64_t& cursor, std::size_t& framesOut) const noexcept;

  private:
    friend class Engine;
    explicit CurrentTrackView(const Engine& engine) noexcept : engine_(engine) {}
    const Engine& engine_;
};

/**
 * @brief Event polling and callback configuration facet for Engine.
 * @ingroup kanariv_engine
 */
class KANARIV_API EngineEventBus final {
  public:
    /** @brief Sets runtime callbacks. */
    Engine::ExpectedVoid setCallbacks(const kanariv::engine::EngineCallbacks& cbs);
    /** @brief Pops one event from the MPSC queue (non-blocking). */
    kanariv::utils::Expected<kanariv::engine::EngineEvent> poll();
    /** @brief Drains up to @p cap events into a caller-provided buffer. */
    Engine::ExpectedVoid drain(kanariv::engine::EngineEvent* buf, size_t cap, size_t* n);
    /** @brief Drains all queued events into a vector. */
    std::vector<kanariv::engine::EngineEvent> drainAll();

  private:
    friend class Engine;
    explicit EngineEventBus(Engine& engine) noexcept : engine_(engine) {}
    Engine& engine_;
};

} // namespace kanariv::engine
