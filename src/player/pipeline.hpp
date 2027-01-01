#pragma once

/**
 * @file pipeline.hpp
 * @brief Single-track playback pipeline shared by Player and Engine.
 * @details Both playback paths own the same graph: a device sink draining an
 * SPSC ring, a producer thread that decodes into it, a wall-clock position and
 * the transport state machine around open/start/stop/seek. Player and Engine
 * each had a copy, and the copies drifted (preroll depth, clock math, error
 * handling). This header holds the graph once; the owner supplies a Source and
 * the pipeline owns everything else.
 *
 * @par Lock protocol
 * - `controlMutex_` serializes control operations end to end, so requestPreroll(),
 *   play() and seek() never interleave on one graph.
 * - `mtx_` guards the graph (ring, sink, source, clock, transport state). It is
 *   held for bookkeeping only -- never across a Source call or a ring wait.
 *   Device start/stop may run under it: the audio callback takes no pipeline
 *   mutex, so joining it cannot wait on `mtx_`. Owners may therefore call
 *   control operations while holding their own locks as long as the Source
 *   does not need them.
 * - The producer thread takes `mtx_` in the same short sections and never
 *   `controlMutex_`; the audio callback takes neither (AudioOutput::stop()
 *   joins it before the ring is reset or the graph replaced).
 *
 * @par Generation tokens
 * Every transport mutation bumps `gen_` before it touches the decoder or the
 * ring. A producer samples the generation when it starts a chunk and
 * re-validates it under its own decoder lock and again before the ring write,
 * so a chunk that straddles a seek/open/stop is discarded instead of being
 * played over the new position or consuming the new decoder's first frames.
 *
 * @par Terminal transitions
 * The producer thread commits a clean end of stream (after the ring drains) and
 * a decode failure itself, under `mtx_`, so a concurrent control operation
 * cannot race with it: whichever runs first wins, exactly as when the state
 * machine and the decode loop shared one mutex.
 *
 * @par Reentrancy
 * A Source may call control operations from inside produce(): the Engine's
 * auto-advance does exactly that at a track boundary. This is safe because no
 * control operation waits for the producer thread (the producer never holds
 * `controlMutex_`), and the preroll fill produces with an explicit Preroll mode so a
 * source with a richer state machine can skip its transition decisions there.
 */

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <expected>
#include <kanariv/fwd.hpp>
#include <kanariv/player/output.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/ring.hpp>
#include <memory>
#include <mutex>
#include <optional>
#include <span>
#include <stop_token>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

namespace kanariv::player::detail {

/**
 * @brief Producer epoch handed to Source::produce().
 * @details The source calls current() under its own decoder lock before it
 * decodes anything; when the epoch moved, the chunk's output would land in a
 * replaced graph and must not consume decoder frames.
 */
struct SourceToken {
    const std::atomic<std::uint64_t>* generation{nullptr};
    std::uint64_t value{0};

    [[nodiscard]] bool current() const noexcept {
        return generation != nullptr && generation->load(std::memory_order_acquire) == value;
    }
};

/**
 * @brief Why the pipeline is asking a Source for samples.
 * @details Preroll fills run on the producer (or pump) thread, ahead of or just after the device
 * start; a source whose produce() also drives track transitions (the Engine) must not take them
 * there.
 */
enum class ProduceMode : std::uint8_t {
    Playback, ///< Steady-state fill of the ring for an audible position.
    Preroll   ///< Initial fill before play(); decode only.
};

/**
 * @brief Audio producer feeding a Pipeline's ring.
 * @details Called from the pipeline's producer thread (and from the preroll fill on
 * the caller's thread), one chunk at a time. The pipeline never holds its own
 * mutex across the call, so the source owns all locking around the decoder.
 * Implementations may be shared with parked producer threads; they must stay
 * alive until the last in-flight produce() returns (the pipeline keeps a
 * shared_ptr).
 *
 * KANARIV_API is for the split-DLL build only: the engine derives from this
 * interface in its own DLL, so the vtable and typeinfo must leave player.dll.
 * The header stays in `src/` -- no installed contract carries it.
 */
/// How one produce call ended.
enum class PipelineStatus : std::uint8_t {
    Continue,    ///< More audio may follow (possibly after a stall).
    EndOfStream, ///< No new frames and none will come: the track is over.
    Failed       ///< Decoder/IO failure; never a clean end of stream.
};

/**
 * @brief Audio producer feeding a Pipeline's SPSC ring.
 * @details Single-epoch: seek(0) or seek(seconds) repositions the stream, and
 * produce() returns interleaved float samples until EndOfStream or Failed.
 * Must be KANARIV_API: in the split-DLL build engine.dll implements this
 * interface in its own DLL, so the vtable and typeinfo must leave player.dll.
 * The header stays in `src/` -- no installed contract carries it.
 */
class KANARIV_API PipelineSource {
  public:
    /// One chunk: produced frames plus how the call ended.
    struct Result {
        /// Interleaved samples in the span handed to produce(); empty on
        /// stall, end of stream or failure.
        std::span<const float> samples{};
        PipelineStatus status{PipelineStatus::Continue};
        /// Failure reason for lastError(); empty means a generic message.
        std::string_view error{};
    };

    PipelineSource() = default;
    PipelineSource(const PipelineSource&) = delete;
    PipelineSource& operator=(const PipelineSource&) = delete;
    virtual ~PipelineSource() = default;

    /**
     * @brief Fill @p out with interleaved samples for the current epoch.
     * @param out Scratch span sized by the shared chunk policy; overwrite it.
     * @param token Epoch snapshot; return an empty result when it is stale.
     * @param mode Preroll for the pre-device fill, Playback while sounding.
     * @return Produced frames and the end condition.
     * @par Thread safety
     * Serialized with seek() by the implementation; called from at most one
     * thread at a time for a given epoch, but a stale call may overlap the
     * control thread.
     */
    virtual Result produce(std::span<float> out, SourceToken token, ProduceMode mode) = 0;

    /**
     * @brief Reposition the producer.
     * @return Error when the underlying decoder cannot seek.
     * @par Thread safety
     * Not overlapping produce(); the pipeline never calls it from the producer
     * thread itself.
     */
    virtual kanariv::utils::Expected<void> seek(double seconds) = 0;
};

/**
 * @brief Ring + device sink + producer thread + transport state for one track.
 * @details One instance lives as long as its owner (Player or Engine). open()
 * replaces the graph while the old one is quiesced, requestPreroll() schedules a ring fill
 * before the device starts, and play()/pause()/resume()/stop()/seek() drive
 * the state machine:
 *
 *     Stopped <-> Playing <-> Paused
 *       any ------------> Error   (decode/device failure; open() clears it)
 *
 * The owner keeps its own richer state machine when it has one (the engine's
 * queue); this one describes the audio device and the clock.
 *
 * KANARIV_API is for the split-DLL build only; see Source. The header stays in
 * `src/` so the pipeline remains an internal seam, not an installed contract.
 */
/**
 * @struct PipelineConfig
 * @brief Sink and graph configuration fixed for the pipeline's lifetime.
 */
struct PipelineConfig {
    /// Default ring capacity in frames; 0 means clock-only (no ring, no
    /// device) unless open() overrides it per graph.
    std::size_t ringFrames{0};
    /// Initial user volume, clamped to [0, 1].
    float volume{1.0f};
    /// Initial per-track gain (ReplayGain); 1.0 is neutral.
    float gain{1.0f};
    /// Non-owning logger; must outlive the pipeline.
    kanariv::utils::Logger* logger{nullptr};
    /// Start the background decode producer thread (set false for pull-driven pump()).
    bool enableProducerThread{true};
    /// Configured playback device (opaque id, name, or legacy index).
    std::string deviceId{};
    /// Display name paired with deviceId.
    std::string deviceName{};
    /// Force miniaudio's silent null backend (headless/test use).
    bool useNullBackend{false};
};

class KANARIV_API Pipeline {
  public:
    using ExpectedVoid = kanariv::utils::Expected<void>;

    explicit Pipeline(PipelineConfig cfg);
    ~Pipeline();
    Pipeline(const Pipeline&) = delete;
    Pipeline& operator=(const Pipeline&) = delete;

    /**
     * @brief Install a new graph: ring, sink and source.
     * @param sampleRate Output rate in hertz; 0 falls back to 48000.
     * @param channels Output channels; 0 falls back to 2.
     * @param source Producer feeding the ring; may be null for clock-only.
     * @param ringFrames Ring capacity in frames for this graph; nullopt uses
     * Config::ringFrames. 0 installs a clock-only graph (no ring, no device).
     * @return Device creation error; on failure the pipeline stays closed.
     * @details Stops and releases whatever was installed first. The old graph
     * is only torn down here, so the ring and source seen by a parked producer
     * stay alive (shared ownership) until its chunk returns.
     */
    ExpectedVoid open(std::uint32_t sampleRate, std::uint32_t channels,
                      std::shared_ptr<PipelineSource> source,
                      std::optional<std::size_t> ringFrames = std::nullopt);

    /**
     * @brief Release the graph and return to Stopped.
     * @details Stops the device, drops the ring/source, and rewinds the clock.
     * The producer thread keeps running (parked) so the pipeline can be
     * reopened; the destructor stops and joins it.
     */
    void close();

    /**
     * @brief Ask the producer to fill the ring ahead of the device start.
     * @details Returns immediately. The producer thread (or the next `pump()`
     * when `enableProducerThread` is false) fills up to
     * prerollFrames(capacity) using the shared chunk policy, stopping early on
     * end of stream (short files are buffered whole) or a stall. A decode
     * failure moves the pipeline to Error (observable through `state()` and
     * `lastError()`); it is not reported here. A control operation that
     * supersedes the graph (seek, stop, close, reopen) discards the fill.
     */
    void requestPreroll();

    /**
     * @brief Start producing and start the device.
     * @retval StatusCode::State Not opened, already playing, or in Error.
     * @retval StatusCode::Device Device start failed; state becomes Error.
     * @details A Stopped pipeline that still has a source rewinds it to 0
     * first (end of stream or stop() must not replay from the middle); a seek
     * performed while stopped keeps its position.
     */
    ExpectedVoid play();

    /** @brief Ready/Stopped -> Paused without starting the audio device. */
    ExpectedVoid preparePaused();

    /** @brief Playing -> Paused; folds elapsed time into the clock. */
    ExpectedVoid pause();

    /** @brief Paused -> Playing; resumes the device and the clock. */
    ExpectedVoid resume();

    /**
     * @brief Any -> Stopped; stops the device, clears the ring and the clock.
     * @details Keeps the source (a later play() rewinds it), so stop() is
     * restartable without reopening.
     */
    ExpectedVoid stop();

    /**
     * @brief Reposition the source, clear the ring and rebase the clock.
     * @param seconds Target position; the caller validates it.
     * @details Stops the device when playing, seeks the source, resets the
     * ring and restarts the device, publishing Playing last. A stopped or
     * paused graph is left in its state with the new clock value.
     */
    ExpectedVoid seek(double seconds);

    /**
     * @brief Move the clock without touching the source or the ring.
     * @param seconds New base position; a playing clock restarts from now.
     */
    void rebase(double seconds);

    /** @brief Set the user volume (clamped to [0, 1]) on the current sink. */
    void setVolume(float volume);
    void setSleepFadeGain(float gain) noexcept;

    /** @brief Set the per-track gain on the current sink (NaN/negative -> 1). */
    void setGain(float gain);

    /** @brief Set playback rate multiplier `[0.5, 2.0]` for the position clock. */
    void setPlaybackRate(double rate) noexcept;

    /** @brief Current playback rate multiplier `[0.5, 2.0]`. */
    [[nodiscard]] double playbackRate() const noexcept;

    /// @brief Current transport state (atomic read).
    [[nodiscard]] kanariv::types::PlaybackState state() const noexcept;

    /**
     * @brief Force the Error state with a reason (owner-side open failures).
     * @details Stops the device and bumps the generation, so nothing keeps
     * producing over a graph the owner could not build.
     */
    void fail(std::string_view reason);

    /// @brief Reason recorded for the most recent failure; empty when none.
    [[nodiscard]] std::string lastError() const;

    /// @brief Base position plus elapsed time while playing; 0 when stopped.
    /// @details A clock-only graph (no ring/device) advances the same way, so
    /// an owner can keep one position source for device and simulated playback.
    [[nodiscard]] std::chrono::duration<double> position() const noexcept;

    /// @brief Frames currently buffered in the ring (0 when clock-only).
    [[nodiscard]] std::size_t bufferedFrames() const noexcept;

    /// @brief Copies recent mono PCM samples from the active output tap.
    [[nodiscard]] bool copyRecentPcm(std::span<float> out,
                                     std::uint32_t& sampleRateOut) const noexcept;
    void setDspSettings(const OutputDspSettings& settings) noexcept;
    [[nodiscard]] OutputDspSettings dspSettings() const noexcept;

    /// @brief Copies only new mono PCM samples written since @p cursor.
    [[nodiscard]] bool copyPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                                    std::uint64_t& cursor, std::size_t& countOut) const noexcept;
    [[nodiscard]] bool copyStereoPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                                          std::uint64_t& cursor,
                                          std::size_t& framesOut) const noexcept;

    /**
     * @brief Synchronously decodes up to @p maxChunks into the ring buffer.
     * @details Used when `Config::enableProducerThread` is false (e.g. single-threaded WASM).
     */
    void pump(std::size_t maxChunks = 4);

  private:
    using Ring = kanariv::utils::SpscRing<float>;

    enum class ProduceStep : std::uint8_t { Produced, RingFull, Idle };

    ProduceStep produceOne(std::vector<float>& scratch, bool blockOnFull);
    void producerLoop(std::stop_token st);
    /// Runs a pending preroll fill on the calling producer/pump thread.
    void runPendingPreroll(std::vector<float>& scratch);
    void failLocked(std::string_view reason);
    void finishEndOfStream(const SourceToken& token, const Ring& ring);
    void finishFailed(const SourceToken& token, const Ring& ring, std::string_view why);

    PipelineConfig cfg_;
    /// Serializes control operations; see @par Lock protocol.
    mutable std::mutex controlMutex_;
    /// Guards the graph and the clock; see @par Lock protocol.
    mutable std::mutex mtx_;
    std::condition_variable cv_;
    std::jthread producer_;

    std::shared_ptr<Ring> ring_;
    std::shared_ptr<PipelineSource> source_;
    std::unique_ptr<AudioOutput> output_;
    bool opened_{false};
    /// play() must rewind: set by stop() and by a clean end of stream.
    bool needsRewind_{false};
    bool prerollPending_{false}; ///< Set by requestPreroll(); guarded by mtx_.
    std::uint32_t sampleRate_{48000};
    std::uint32_t channels_{2};
    double baseSec_{0.0};
    int64_t startMs_{0};
    double playbackRate_{1.0};
    float volume_{1.0f};
    std::atomic<float> sleepFadeGain_{1.0f};
    float gain_{1.0f};
    OutputDspSettings dspSettings_{};
    std::atomic<std::uint64_t> gen_{0};
    std::atomic<kanariv::types::PlaybackState> state_{kanariv::types::PlaybackState::Stopped};
    std::string lastErr_;
    std::vector<float> pumpScratch_;
};

} // namespace kanariv::player::detail
