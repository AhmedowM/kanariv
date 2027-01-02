#pragma once

/**
 * @file output.hpp
 * @brief Audio output management using miniaudio
 * @ingroup kanariv_player
 *
 * This header provides audio device enumeration and playback functionality
 * using the miniaudio library. It includes:
 * - DeviceInfo/DeviceList: Audio device metadata structures
 * - enumerateDevices(): System audio device enumeration via miniaudio context
 * - AudioOutput: Lock-free audio playback with ring buffer integration
 *
 * @par Thread safety
 * - enumerateDevices(): Thread-safe (creates/destroys miniaudio context internally)
 * - AudioOutput::create(): Thread-safe
 * - AudioOutput methods: Thread-safe for control (start/stop/setVolume),
 *   the audio callback runs on the audio thread (real-time priority)
 *
 * miniaudio Integration:
 * - Uses ma_context for device enumeration
 * - Uses ma_device for playback with float32 format
 * - Data callback runs on miniaudio's internal audio thread
 * - Lock-free ring buffer communication between decode and audio threads
 *
 * Error Codes:
 * - Device: miniaudio device initialization/start/stop failed
 * - InvalidArg: Invalid configuration (sample rate, channels, null ring)
 * - NoMem: Allocation failure
 */

#include <array>
#include <cstdint>
#include <expected>
#include <kanariv/fwd.hpp>
#include <kanariv/types/parametric_band.hpp>
#include <string>
#include <vector>
#include <kanariv/types/record.hpp>
#include <memory>
#include <optional>
#include <span>
#include <string>
#include <string_view>

namespace kanariv::player {

/**
 * @brief Enumerate all available audio playback devices
 * @return DeviceList containing all playback devices
 *
 * Creates a miniaudio context, queries the system for playback devices,
 * and returns a list of DeviceInfo structures. The miniaudio context
 * is created and destroyed within this function call.
 *
 * Device IDs are opaque backend-qualified strings (`<backend>:<hex>`) derived
 * from the backend's own device identifier, so they survive re-enumeration
 * when the backend exposes a stable id; they are not guaranteed stable across
 * backend or system changes. The default device is marked with
 * isDefault = true.
 *
 * @par Thread safety
 * Thread-safe. Each call creates and destroys its own
 * miniaudio context. Can be called concurrently.
 *
 * Error Handling: On miniaudio context initialization failure, returns
 * an empty DeviceList. No exceptions thrown.
 *
 * miniaudio Integration:
 * - Uses ma_context_init() with default config
 * - Queries devices via ma_context_get_devices()
 * - Cleans up with ma_context_uninit()
 * - Only returns playback devices (capture devices ignored)
 */
KANARIV_API kanariv::types::DeviceList enumerateDevices();

/**
 * @brief Interprets a legacy numeric device id.
 * @param id Candidate device id from an old config or command.
 * @return The enumeration index when the whole string is decimal digits that
 *         fit a uint32 (configs written before ids became opaque stored the
 *         index), nullopt for every other spelling.
 */
KANARIV_API std::optional<std::uint32_t> legacyDeviceIndex(std::string_view id);

/**
 * @typedef OutputParametricBand
 * @brief Alias of shared `kanariv::types::ParametricBand` applied in series after `GraphicEq10`.
 * @ingroup kanariv_player
 */
using OutputParametricBand = kanariv::types::ParametricBand;

/**
 * @struct OutputDspSettings
 * @brief Real-time inline DSP settings applied in `AudioOutput` after the visualizer tap.
 * @ingroup kanariv_player
 */
struct OutputDspSettings {
    bool eqEnabled{false};
    bool limiterEnabled{true};
    double preampDb{0.0};
    std::array<double, 10> gainsDb{}; ///< ISO 10-band graphic EQ gains in dB [-24, +24].
    float balance{0.0f};              ///< Stereo pan balance in [-1.0 (L), +1.0 (R)].
    bool mono{false};                 ///< Downmix stereo/multi-channel output to mono.
    std::uint8_t crossfeedPreset{0};  ///< 0=Off, 1=Default(bs2b), 2=Cmoy, 3=Jmeier.
    double speed{1.0};                ///< WSOLA pitch-preserving playback speed [0.5, 2.0].
    double pitchSemitones{0.0};       ///< Independent pitch shift in semitones [-12.0, +12.0].
    bool parametricEnabled{false};    ///< Enable series parametric EQ stage.
    std::vector<OutputParametricBand> parametricBands{};
    bool bassBoostEnabled{false};     ///< Low-shelf + harmonic bass boost.
    float bassBoostDb{0.0f};          ///< Bass boost gain in dB [0.0, 12.0].
    bool reverbEnabled{false};        ///< Schroeder/Freeverb stereo reverb.
    float reverbRoomSize{0.5f};       ///< Reverb room size [0.0, 1.0].
    float reverbDamping{0.5f};        ///< Reverb high-frequency damping [0.0, 1.0].
    float reverbMix{0.25f};           ///< Reverb wet mix [0.0, 1.0].
    float stereoWidth{1.0f};          ///< Mid/Side stereo width [0.0, 2.0] (1.0 = natural).
    bool vocalRemoval{false};         ///< Karaoke center-channel vocal attenuation.
    bool autoPanEnabled{false};       ///< 8D circular azimuth auto-panner.
    float autoPanRateHz{0.25f};       ///< 8D panner LFO rate in Hz [0.05, 4.0].
    float autoPanDepth{0.85f};        ///< 8D panner depth [0.0, 1.0].
};

/**
 * @struct AudioOutputConfig
 * @brief Audio output configuration parameters
 * @ingroup kanariv_player
 */
struct AudioOutputConfig {
    /** @brief Output sample rate in hertz. */
    uint32_t sampleRate = 48000;
    /** @brief Number of output channels. */
    uint32_t channels = 2;
    /** @brief SPSC ring buffer consumed by the audio callback. */
    kanariv::utils::SpscRing<float>* ring = nullptr;
    /** @brief Initial volume, clamped to the range [0, 1]. */
    float volume = 1.0f;
    /**
     * @brief Initial gain applied on top of volume; 1.0 is neutral.
     *
     * Per-track factor owned by the caller (ReplayGain linear multiplier).
     * Kept separate from volume so a user volume change cannot silently
     * discard it. Invalid values (NaN, negative) fall back to 1.0.
     */
    float gain = 1.0f;
    /**
     * @brief Non-owning logger; null disables logging.
     * @par Ownership
     * The logger must outlive the AudioOutput.
     */
    kanariv::utils::Logger* logger{nullptr};
    /**
     * @brief Configured playback device: an opaque id from
     * enumerateDevices(), a device name, or a legacy numeric index.
     *
     * Empty and "auto" select the default device. A reference that no
     * longer resolves logs a warning and falls back to the default device,
     * so a stale config never blocks playback.
     */
    std::string deviceId{};
    /** @brief Display name paired with deviceId.
     *
     * Tried when the id is not enumerated anymore (for example after a
     * backend change) before falling back to the default device.
     */
    std::string deviceName{};
    /**
     * @brief Force miniaudio's silent null backend (`ma_backend_null`).
     *
     * Intended for headless/deterministic tests; bypasses `deviceId` /
     * `deviceName` resolution and never touches OS audio hardware.
     */
    bool useNullBackend{false};
    /** @brief Request exclusive audio device access (e.g. Android AAudio exclusive mode). */
    bool exclusiveMode{false};
    /** @brief Match output device sample rate to decoded source rate when supported. */
    bool matchSourceSampleRate{false};
    /** @brief Bit-perfect mode: bypass all inline EQ, crossfeed, balance, and DSP effects. */
    bool bitPerfectBypass{false};
};

/**
 * @class AudioOutput
 * @brief Lock-free audio output device with ring buffer integration
 * @ingroup kanariv_player
 *
 * Manages a miniaudio playback device that consumes float32 samples from
 * a lock-free SPSC ring buffer. Designed for real-time audio playback
 * with minimal latency and no allocations in the audio callback.
 *
 * @par Thread safety
 * - create()/init()/shutdown(): Thread-safe, called from control thread
 * - start()/stop(): serialized by an internal mutex; the audio callback never
 *   takes that mutex, so start/stop may block on the backend but never recurse
 *   into the real-time callback.
 * - setVolume()/volume()/setGain()/gain(): Thread-safe (atomic)
 * - audio callback: runs on the audio thread (real-time), lock-free
 *
 * Audio Pipeline:
 * 1. Decode thread writes float samples to SPSC ring buffer
 * 2. the backend invokes the audio callback on the audio thread
 * 3. The callback reads from the ring, applies volume and gain and zero-fills
 *    any remaining buffer space (silence on underrun)
 *
 * Volume Control:
 * - Output level is `volume * gain`; both factors are atomic and applied in the
 *   audio callback (lock-free)
 * - Volume is the user-facing level: range 0.0 to 1.0, clamped with
 *   utils::clampVolume()
 * - Gain is the per-track, session-independent factor (for example a
 *   ReplayGain linear multiplier): any finite value >= 0
 * - Changes take effect on next audio callback
 *
 * Lifecycle:
 *   create() (which calls init()) -> start() -> (playback) -> stop() -> shutdown()
 *   A default-constructed object may call init() explicitly.
 *   Destructor calls shutdown() automatically.
 */
class KANARIV_API AudioOutput {
  public:
    using Expected = kanariv::utils::Expected<std::unique_ptr<AudioOutput>>;
    /** @brief Result of control operations that produce no value. */
    using ExpectedVoid = kanariv::utils::Expected<void>;

    /** @brief Default-constructs an uninitialized output; use create(). */
    AudioOutput();

    /** @brief Shuts down the device. */
    ~AudioOutput();

    /**
     * @brief Create and initialize an AudioOutput instance
     * @param cfg Configuration for the audio output
     * @return Expected containing AudioOutput on success, Error on failure
     *
     * Factory method that creates an AudioOutput and calls init() to initialize
     * the miniaudio device. Returns an error if device initialization fails.
     *
     * @retval StatusCode::Device miniaudio device init failed
     * @retval StatusCode::InvalidArg Invalid config (0 channels, 0 sample rate, null ring,
     *         already initialized)
     * @retval StatusCode::Unsupported Channel count above 32
     *
     * @par Thread safety
     * Thread-safe; can be called from any thread.
     */
    static Expected create(const AudioOutputConfig& cfg);

    /**
     * @brief Set playback volume
     * @param vol Volume level (0.0 = mute, 1.0 = full)
     *
     * Volume is clamped to [0.0, 1.0] and applied atomically.
     * Takes effect on the next audio callback.
     *
     * @par Thread safety
     * Thread-safe; stores the volume atomically.
     */
    void setVolume(float vol);

    /**
     * @brief Get current playback volume
     * @return Current volume level (0.0 to 1.0)
     *
     * @par Thread safety
     * Thread-safe; loads the volume atomically.
     */
    float volume() const noexcept;

    /// Set sleep timer fade-out gain multiplier (clamped to `[0.0f, 1.0f]`).
    void setSleepFadeGain(float gain) noexcept;
    /// Get current sleep timer fade-out gain multiplier (`[0.0f, 1.0f]`).
    [[nodiscard]] float sleepFadeGain() const noexcept;

    /**
     * @brief Set the per-track gain factor
     * @param g Gain multiplier (1.0 = neutral; any finite value >= 0)
     *
     * Applied multiplicatively with the volume in the audio callback. Invalid
     * values (NaN, infinity, negative) are ignored and the gain is reset to
     * 1.0 rather than muting or corrupting the stream.
     *
     * @par Thread safety
     * Thread-safe; stores the gain atomically.
     */
    void setGain(float g);

    /**
     * @brief Get the current gain factor
     * @return Current gain multiplier (1.0 = neutral)
     *
     * @par Thread safety
     * Thread-safe; loads the gain atomically.
     */
    float gain() const noexcept;

    /**
     * @brief Update inline EQ, soft limiter, stereo balance, and mono downmix settings.
     * @par Thread safety
     * Thread-safe and lock-free with respect to the audio callback. Changes apply
     * on the next audio callback without allocating on the audio thread.
     */
    void setDspSettings(const OutputDspSettings& settings) noexcept;

    /**
     * @brief Read the last configured inline DSP settings.
     */
    [[nodiscard]] OutputDspSettings dspSettings() const noexcept;

    /**
     * @brief Start audio playback
     * @return void on success, Error on failure
     *
     * Starts the miniaudio device. The backend is started first and the
     * internal running flag is committed only on success, so a failed start
     * never leaves the output looking active.
     *
     * @retval StatusCode::State Output is not initialized
     * @retval StatusCode::Device ma_device_start() failed
     *
     * @par Thread safety
     * Thread-safe; serialized against start()/stop()/shutdown() by an
     * internal mutex (never taken by the audio callback).
     * @par Blocking
     * May block while the backend starts the audio device.
     */
    ExpectedVoid start();

    /**
     * @brief Stop audio playback
     * @return void on success, Error on failure
     *
     * Stops the miniaudio device and clears the running flag even when the
     * backend reports an error, so callers never observe a stale "playing"
     * state.
     *
     * @retval StatusCode::Device ma_device_stop() failed
     *
     * @par Thread safety
     * Thread-safe; serialized against start()/stop()/shutdown() by an
     * internal mutex (never taken by the audio callback).
     */
    ExpectedVoid stop();

    /**
     * @brief Shutdown and release audio device resources
     *
     * Stops the device if running, then uninitializes the miniaudio device.
     * Safe to call multiple times. Called automatically by destructor.
     *
     * @par Thread safety
     * Thread-safe; idempotently exchanges the initialized flag.
     */
    void shutdown() noexcept;

    /**
     * @brief Initialize the miniaudio playback device
     * @param cfg Device configuration
     * @return void on success, Error on failure
     *
     * Validates the documented preconditions, then configures and initializes
     * the miniaudio device with float32 format. This is normally called by
     * create(); call it directly only on a default-constructed or shut-down
     * object (calling it twice is rejected instead of leaking the device).
     * Sets up the data callback for lock-free ring buffer consumption.
     * Device starts in stopped state; caller must call start() after preroll.
     *
     * The configured deviceId is resolved against the current enumeration
     * (then deviceName, then a legacy numeric index). A reference that does
     * not resolve is logged as a warning and the default device is opened.
     *
     * @pre cfg.ring != nullptr, cfg.sampleRate > 0, 1 <= cfg.channels <= 32,
     * object not already initialized, and the fixed f32 format (only supported
     * format).
     *
     * @retval StatusCode::InvalidArg Null ring, zero rate/channels, or already
     *         initialized.
     * @retval StatusCode::Unsupported Channel count above 32.
     * @retval StatusCode::Device miniaudio device initialization failed.
     *
     * @par Thread safety
     * Thread-safe during setup; callers should not reconfigure a running device.
     * miniaudio Integration:
     * - ma_device_config_init(ma_device_type_playback)
     * - Format: ma_format_f32 (float32)
     */
    ExpectedVoid init(const AudioOutputConfig& cfg);

    /**
     * @brief Copy the most recent mono-mixed PCM samples from the audio tap.
     * @param out Destination buffer (at most 2048 samples are filled).
     * @param sampleRateOut Receives the output sample rate in hertz when active.
     * @return True when playback is active and samples were copied; false otherwise.
     *
     * @par Thread safety
     * Lock-free and safe to call from any thread concurrently with the audio callback.
     */
    bool copyRecentPcm(std::span<float> out, std::uint32_t& sampleRateOut) const noexcept;

    /**
     * @brief Copies only new mono PCM samples written since @p cursor.
     * @details Updates @p cursor to the latest tap write position and sets
     * @p countOut to the number of samples written to @p out.
     */
    bool copyPcmSince(std::span<float> out, std::uint32_t& sampleRateOut, std::uint64_t& cursor,
                      std::size_t& countOut) const noexcept;

    /**
     * @brief Copies only new interleaved stereo (L, R) PCM frames written since @p cursor.
     * @details Updates @p cursor to the latest tap frame position and sets @p framesOut
     * to the number of stereo frames written (`2 * framesOut` floats in @p out).
     */
    bool copyStereoPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                            std::uint64_t& cursor, std::size_t& framesOut) const noexcept;

  private:
    /// Opaque audio backend (miniaudio device) and mutable state, defined in output.cpp.
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

} // namespace kanariv::player
