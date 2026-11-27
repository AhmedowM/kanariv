#pragma once

/**
 * @file host.hpp
 * @brief C++ half of the control plane between the Rust daemon and the C++
 *        audio core (`.dev/rust.md` §15.1, Phase C8 spike).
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

/** @brief Builds a host on the calling thread, which becomes the control thread. */
[[nodiscard]] std::unique_ptr<CoreHost> create_host();

/**
 * @brief Owning handle on the C++ core, held by the Rust daemon as a UniquePtr.
 */
class CoreHost {
public:
    CoreHost(const CoreHost&) = delete;
    CoreHost& operator=(const CoreHost&) = delete;
    ~CoreHost() = default;

    /** @brief Snapshot of the core, in the shape the daemon polls. */
    [[nodiscard]] HostStatus status() const;

    /**
     * @brief Starts playback of a path.
     * @details Milestone 3 attaches the real engine; until then it answers the
     * wire `Unsupported` code so the daemon's reply stays honest.
     */
    [[nodiscard]] Outcome play(rust::Str path);

    /**
     * @brief Names the calling thread through kanariv::utils.
     * @details The link proof for the spike: the symbol is exported from the
     * CMake-built kanariv::utils module, so reaching it exercises the import,
     * the CRT pairing and the exported C++ ABI.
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

    mutable std::mutex mutex_;
    std::vector<std::uint64_t> realtime_;
};

} // namespace kanariv::core
