#pragma once

/**
 * @file host.hpp
 * @brief C++ half of the control plane between the Rust daemon and the C++
 *        audio core (`.dev/rust.md` §15.1).
 * @details The bridge is the only cross-language surface in the product: Rust
 * owns everything up to this class and the C++ core owns everything behind it.
 * §15.1's thread contract is enforced here rather than trusted — every entry
 * point compares the calling thread against the ids the host has marked
 * realtime, so an accidental call from the audio callback fails loudly instead
 * of corrupting playback.
 *
 * Failures travel in the returned struct's `code`, never as a C++ exception:
 * cxx's `Exception` carries a message only, so the wire `StatusCode` would be
 * lost on the throw path (§15.1 "enum error codes mapped to StatusCode").
 */

#include <rust/cxx.h> // cxx's own header; the generated one comes from the .cpp

#include <cstddef>
#include <cstdint>
#include <kanariv/contracts/storage.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/player/player.hpp>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace kanariv::dsp::cava {
class CavaAnalyzer;
}

namespace kanariv::core {

// The bridge owns these two structs: cxx declares them in the generated header,
// which pulls this file in first. Declaring them here is what breaks the cycle,
// and a value return type may stay incomplete across a declaration.
struct Outcome;
struct HostStatus;
struct SpectrumSnapshot;
struct RowMeasure;
struct Reregistered;
struct SuspendPoint;
struct Device;
struct DeviceList;
struct LoudnessMeasurement;
struct RustStorage;

/**
 * @brief Hashed identity of the calling thread, the only shape that crosses.
 * @details Zero arguments on purpose: cxx binds a function pointer, so a
 * defaulted parameter would not match the signature it generates.
 */
[[nodiscard]] std::uint64_t thread_id();

class CoreHost;

/** @brief Builds an empty host; the calling thread becomes the control thread. */
[[nodiscard]] std::unique_ptr<CoreHost> create_host();

/** @brief Re-entrant per-file loudness measurement (`kanariv::media::analyzeLoudness`). */
[[nodiscard]] LoudnessMeasurement analyze_loudness_file(rust::Str path);

/**
 * @brief Owning handle on the C++ core, held by the Rust daemon as a UniquePtr.
 */
class CoreHost {
  public:
    CoreHost(const CoreHost&) = delete;
    CoreHost& operator=(const CoreHost&) = delete;
    ~CoreHost();

    /**
     * @brief Attaches an engine backed by Rust-owned persistence (`kanariv-db`).
     * @param storage Boxed `RustStorage` handle owning `kanariv_db::Store` and `StateStore`.
     */
    [[nodiscard]] Outcome attach(rust::Box<RustStorage> storage);

    /** @brief Tears the engine down; the host stays usable and can re-attach. */
    void shutdown();

    /** @brief Snapshot of the core, in the shape the daemon polls. */
    [[nodiscard]] HostStatus status() const;

    /** @brief Real-time spectrum snapshot from the active audio tap (`cava`, `auto`, or `fft`). */
    [[nodiscard]] SpectrumSnapshot spectrum_bands(std::uint16_t bands, rust::Str backend) const;

    [[nodiscard]] Outcome play(std::int64_t queue_id);

    /** @brief Plays one track by id, the `bookmark goto` entry point. */
    [[nodiscard]] Outcome play_track(std::int64_t track_id);
    [[nodiscard]] Outcome pause();
    [[nodiscard]] Outcome resume();
    [[nodiscard]] Outcome stop();
    [[nodiscard]] Outcome next();
    [[nodiscard]] Outcome prev();
    [[nodiscard]] Outcome seek(double seconds);
    [[nodiscard]] Outcome set_volume(float gain);

    /**
     * @brief Extends the engine's shuffle permutation after the daemon appended rows.
     * @details `EngineAccess::noteEnqueued`. The permutation holds queue positions, so
     * an append is engine state and not only a storage edit; the C++ service makes the
     * same call from every enqueue path.
     */
    void note_enqueued(std::int64_t queue_id, std::size_t count);

    /** @brief Remaps that permutation after one queue position moved (`noteQueueMoved`). */
    void note_queue_moved(std::int64_t queue_id, std::size_t from, std::size_t to);

    /**
     * @brief The engine's permutation for a queue, empty when shuffle does not apply.
     * @details `EngineAccess::shufflePermFor`, which is what `queue list --order
     * playback` orders by in the C++ service.
     */
    [[nodiscard]] rust::Vec<std::int64_t> shuffle_perm(std::int64_t queue_id);

    /** @brief The unmute restore level, which the engine persists with the rest. */
    [[nodiscard]] Outcome set_pre_mute_volume(float gain);

    /**
     * @brief The engine's queue settings, which the service delegates rather than mirrors.
     * @details `Engine::setShuffle` / `toggleShuffle` / `setRepeat` / `switchQueue`: the
     * mode is engine state and each of them persists the engine record on its own, so a
     * daemon that only changed its own copy would disagree with what plays next.
     */
    [[nodiscard]] Outcome set_shuffle(bool on);
    [[nodiscard]] Outcome toggle_shuffle();
    [[nodiscard]] Outcome set_repeat(std::int32_t mode);
    [[nodiscard]] Outcome switch_queue(std::int64_t queue_id);
    [[nodiscard]] Outcome tick();
    [[nodiscard]] Outcome register_memory_source(rust::Str key,
                                                 rust::Slice<const std::uint8_t> bytes);
    void unregister_memory_source(rust::Str key);

    /**
     * @brief Names the calling thread through kanariv::utils.
     * @details The link proof for the spike: the symbol is exported from the
     * CMake-built kanariv::utils archive, so reaching it exercises the static
     * link, the CRT pairing and the exported C++ ABI.
     */
    [[nodiscard]] Outcome name_control_thread(rust::Str name);

    /**
     * @brief Re-measures a file the daemon just rewrote: fingerprint, size, mtime, and the
     *        container's audio properties (`media::internal::computeFingerprint` plus
     *        `media::extractMetadata`).
     * @param measure The path and the values a field the probe cannot read keeps as it was.
     * @details This is the audio side of a tag write, and it stays C++ for the same reason the
     *          decoder does: the measurement is an FFmpeg probe and a BLAKE3 pass over the bytes.
     *          The tag write itself is Rust (`kanariv-tag` over `lofty`), which is why the bridge
     *          has no writer entry: the daemon writes the file, then asks here what it became.
     *          A field the probe cannot read returns what it was given, as `reregisterTrackRow`
     *          does in the service. `metadata_ok` distinguishes that best-effort probe failure
     *          from a successful extraction, which configured scans use to clear stale tags.
     */
    [[nodiscard]] Reregistered probe_row(RowMeasure measure) const;

    /**
     * @brief Releases the decoder's hold on the loaded track so its file can be rewritten
     *        (`EngineAccess::suspendCurrentTrack`), and reports where it was.
     */
    [[nodiscard]] SuspendPoint suspend_current_track();

    /**
     * @brief Reopens a track after its file was rewritten
     *        (`EngineAccess::resumeAfterTagWrite`), from the row the daemon now holds.
     * @details The row is read back through the host's own database, so it carries the
     *          re-measured values the daemon just wrote there.
     */
    [[nodiscard]] Outcome resume_after_tag_write(std::int64_t track_id, double position,
                                                 bool was_paused);

    /**
     * @brief Marks the calling thread realtime.
     * @details Spike stand-in for the ids the engine records for its audio,
     * decode and monitor threads; the refusal it enables is the shipped one.
     */
    void forbid_current_thread();

    /** @brief Enumerates playback devices without requiring an attached engine. */
    [[nodiscard]] DeviceList list_devices() const;

    /** @brief The C++ legacy-index rule; -1 means the text is not an index. */
    [[nodiscard]] std::int64_t legacy_device_index(rust::Str key) const;

    /** @brief Checks an output, optionally playing one second of 440 Hz stereo audio.
     * @details The ring, tone synthesis and drain wait stay in this one control call; no
     *          per-frame data crosses the bridge.
     */
    [[nodiscard]] Outcome test_device(rust::Str id, bool tone) const;

    /**
     * @brief Checks the realtime-thread guard without holding `mutex_` across later work.
     */
    [[nodiscard]] Outcome check_realtime(rust::Str entry) const;

    /**
     * @brief Decodes one file and measures its ReplayGain 2.0 loudness.
     * @details Acquires `mutex_` only for the realtime-thread guard at entry and releases
     *          it before decoding so status and transport calls never block behind FFmpeg.
     */
    [[nodiscard]] LoudnessMeasurement analyze_loudness(rust::Str path) const;

  private:
    friend std::unique_ptr<CoreHost> create_host();

    CoreHost() = default;

    /// Returns the refusal message when the caller is a realtime thread.
    [[nodiscard]] std::optional<std::string> violation(const char* entry) const;

    /// The engine, or the reason every control call is refused.
    [[nodiscard]] std::optional<std::string> require_engine() const;

    // Mutexes and state outlive `engine_` so teardown/SourceResolver never
    // locks a destroyed mutex when `CoreHost` is dropped without `shutdown()`.
    mutable std::mutex mutex_;
    std::vector<std::uint64_t> realtime_;
    mutable std::mutex mem_mutex_;
    std::unordered_map<std::string, std::shared_ptr<std::vector<std::byte>>> mem_sources_;
    std::shared_ptr<rust::Box<RustStorage>> rust_storage_;
    kanariv::contracts::Storage storage_;
    std::unique_ptr<kanariv::engine::Engine> engine_;
    mutable std::uint64_t cava_cursor_{0};
    mutable std::unique_ptr<kanariv::dsp::cava::CavaAnalyzer> cava_;
};

class PreviewHost;

/** @brief Builds a standalone ephemeral preview player (not tied to CoreHost). */
[[nodiscard]] std::unique_ptr<PreviewHost> create_preview();

/**
 * @brief Standalone `kanariv::player::Player` handle for `kanariv preview`.
 */
class PreviewHost {
  public:
    PreviewHost(const PreviewHost&) = delete;
    PreviewHost& operator=(const PreviewHost&) = delete;
    ~PreviewHost() = default;

    [[nodiscard]] Outcome open_and_play(rust::Str path);
    [[nodiscard]] bool is_playing() const;
    void stop();

  private:
    friend std::unique_ptr<PreviewHost> create_preview();

    PreviewHost() = default;

    std::unique_ptr<kanariv::player::Player> player_;
};

} // namespace kanariv::core
