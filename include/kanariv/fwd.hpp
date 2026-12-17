#pragma once

/**
 * @file fwd.hpp
 * @brief Shared forward declarations and the canonical `Expected<T>` alias.
 * @ingroup kanariv
 * @details Centralizes forward declarations so that multiple public headers
 * do not repeat the same `struct sqlite3;` / `class Logger;` / `class Database;`
 * blocks. Include this instead of re-declaring in each header. Also defines the
 * single canonical `kanariv::utils::Expected<T>` alias so public headers can name
 * fallible return types without pulling the heavier `utils/error.hpp` (which
 * drags `<format>`, `<string>` and the `Error` formatter).
 * @note This header is fully inline; no .cpp is required.
 */

#include <cstdint>
#include <expected>
#include <kanariv/types/status.hpp>
#include <type_traits>

#if defined(_WIN32)
#if defined(KANARIV_BUILDING_DLL)
#define KANARIV_API __declspec(dllexport)
#elif defined(KANARIV_USING_DLL)
// Consumers of the shared libraries: exported INTERFACE compile definition on
// every *_shared / shared-only component target (never on static or object
// targets). Without it MSVC compiles against undecorated declarations, loses
// the import thunk, cannot diagnose declaration mismatches, and cannot
// correctly address exported static data members.
#define KANARIV_API __declspec(dllimport)
#else
#define KANARIV_API
#endif
#elif defined(__GNUC__) || defined(__clang__)
#define KANARIV_API __attribute__((visibility("default")))
#else
#define KANARIV_API
#endif

/** @brief Opaque SQLite database handle (defined by SQLite). */
struct sqlite3;
/** @brief Opaque SQLite prepared-statement handle (defined by SQLite). */
struct sqlite3_stmt;

namespace kanariv::config {
/** @brief Persisted application configuration. */
struct Config;
} // namespace kanariv::config

namespace kanariv::storage {
/** @brief SQLite storage facade. */
class Storage;
class TrackStore;
class PlaylistStore;
class QueueStore;
class LibraryStore;
class HistoryStore;
class BookmarkStore;
class LyricsStore;
/** @brief SQLite statement wrapper. */
class SqliteStatement;
} // namespace kanariv::storage

namespace kanariv::contracts {
/** @brief Health and diagnostics shared by the persistence ports. */
class IStore;
/** @brief TrackRow rows and their per-track annotations. */
class ITrackStore;
/** @brief Playlist containers and membership. */
class IPlaylistStore;
/** @brief Queues and their ordered items. */
class IQueueStore;
/** @brief Libraries, catalogue queries and statistics. */
class ILibraryStore;
/** @brief Opt-in playback history. */
class IHistoryStore;
/** @brief Durable playback-engine state. */
class IPlaybackStateStore;
/** @brief Aggregate of the persistence ports handed to consumers. */
struct Storage;
} // namespace kanariv::contracts

namespace kanariv::engine {
/** @brief Playback engine. */
class Engine;
class QueueManager;
class CurrentTrackView;
class EngineEventBus;
/** @brief Engine event category. */
enum class EngineEventType : std::uint8_t;
/** @brief Engine event payload. */
struct EngineEvent;
/** @brief Engine callback collection. */
struct EngineCallbacks;
/** @brief Engine construction options. */
struct EngineConfig;
} // namespace kanariv::engine

namespace kanariv::media {
/** @brief Seekable or streaming media reader. */
class Reader;
/** @brief Audio decoder. */
class Decoder;
} // namespace kanariv::media

namespace kanariv::player {
/** @brief Audio-device output sink. */
class AudioOutput;
} // namespace kanariv::player

namespace kanariv::service {
// IpcServer is internal (src/service/ipc_server.hpp); the public
// `kanariv/service/service.hpp` only names it in Service's private members,
// so the forward declaration stays here.
/** @brief Host adapter for running a service in a platform process. */
class Host;
/** @brief IPC server implementation used by the service. */
class IpcServer;
/** @brief Long-running daemon service. */
class Service;
} // namespace kanariv::service

namespace kanariv::ipc {
/** @brief Playback status snapshot returned by Status commands. */
struct Status;
} // namespace kanariv::ipc

namespace kanariv::types {
/** @brief Queue repeat policy. */
enum class RepeatMode : std::uint8_t;
/** @brief Playback state-machine value. */
enum class PlaybackState : std::uint8_t;
/** @brief Persisted audio track record. */
struct TrackRow;
/** @brief Persisted playlist record. */
struct Playlist;
/** @brief Queue entry record. */
struct QueueItem;
/** @brief Playback history record. */
struct HistoryEntry;
/** @brief Bookmark record. */
struct Bookmark;
/** @brief Queue record. */
struct Queue;
/** @brief Library summary record. */
struct Library;
/** @brief TrackRow search query. */
struct TrackQuery;
/** @brief History search query. */
struct HistoryQuery;
/** @brief Engine state snapshot. */
struct EngineState;
/** @brief ReplayGain normalization mode. */
enum class ReplayGainMode : std::uint8_t;
} // namespace kanariv::types

namespace kanariv::utils {
template <typename T>
    requires std::is_trivially_copyable_v<T>
class SpscRing;
template <typename T>
class Generator;
class Logger;
class Json;
class JsonRef;
struct Error;

/**
 * @brief Canonical alias for `std::expected<T, Error>`.
 * @ingroup kanariv
 * @tparam T Value type on success.
 * @details One name for every fallible return type: the alias binds the
 * project's `Error`, so signatures stay short and the error type changes in
 * one place. This is the only spelling for `Error`; a different error type is
 * still written out as `std::expected<T, OtherError>`. `Error` is forward
 * declared here, so a declaration-only header needs nothing heavier than this
 * header; definitions still include `utils/error.hpp` whole.
 */
template <typename T>
using Expected = std::expected<T, Error>;
} // namespace kanariv::utils
