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

#include <kanariv/db/database.hpp>
#include <kanariv/engine/engine.hpp>

#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <thread>
#include <vector>

namespace kanariv::core {

// The bridge owns these two structs: cxx declares them in the generated header,
// which pulls this file in first. Declaring them here is what breaks the cycle,
// and a value return type may stay incomplete across a declaration.
struct Outcome;
struct HostStatus;

/**
 * @brief Hashed identity of the calling thread, the only shape that crosses.
 * @details Zero arguments on purpose: cxx binds a function pointer, so a
 * defaulted parameter would not match the signature it generates.
 */
[[nodiscard]] std::uint64_t thread_id();

class CoreHost;

/** @brief Builds an empty host; the calling thread becomes the control thread. */
[[nodiscard]] std::unique_ptr<CoreHost> create_host();

/**
 * @brief Owning handle on the C++ core, held by the Rust daemon as a UniquePtr.
 */
class CoreHost {
public:
    CoreHost(const CoreHost&) = delete;
    CoreHost& operator=(const CoreHost&) = delete;
    ~CoreHost() = default;

    /**
     * @brief Opens the database and attaches an engine to it.
     * @param db_path The daemon's SQLite file, which the Rust store also writes.
     * @param simulated Timer-only playback, for hosts with no audio device.
     */
    [[nodiscard]] Outcome attach(rust::Str db_path, bool simulated);

    /** @brief Tears the engine down; the host stays usable and can re-attach. */
    void shutdown();

    /** @brief Snapshot of the core, in the shape the daemon polls. */
    [[nodiscard]] HostStatus status() const;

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

    /**
     * @brief Names the calling thread through kanariv::utils.
     * @details The link proof for the spike: the symbol is exported from the
     * CMake-built kanariv::utils archive, so reaching it exercises the static
     * link, the CRT pairing and the exported C++ ABI.
     */
    [[nodiscard]] Outcome name_control_thread(rust::Str name);

    /**
     * @brief Marks the calling thread realtime.
     * @details Spike stand-in for the ids the engine records for its audio,
     * decode and monitor threads; the refusal it enables is the shipped one.
     */
    void forbid_current_thread();

private:
    friend std::unique_ptr<CoreHost> create_host();

    CoreHost() = default;

    /// Returns the refusal message when the caller is a realtime thread.
    [[nodiscard]] std::optional<std::string> violation(const char* entry) const;

    /// The engine, or the reason every control call is refused.
    [[nodiscard]] std::optional<std::string> require_engine() const;

    std::shared_ptr<kanariv::db::Database> database_;
    std::unique_ptr<kanariv::engine::Engine> engine_;
    mutable std::mutex mutex_;
    std::vector<std::uint64_t> realtime_;
};

} // namespace kanariv::core
