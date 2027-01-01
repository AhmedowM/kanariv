#pragma once

/**
 * @file library_store.hpp
 * @brief SQLite-backed library catalogue, query, stats, and maintenance store.
 * @ingroup kanariv_storage
 */

#include <cstdint>
#include <filesystem>
#include <kanariv/fwd.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <optional>
#include <string_view>
#include <vector>

namespace kanariv::storage {

struct SqliteConnection;

/**
 * @brief Library catalogue persistence over a shared SqliteConnection.
 * @ingroup kanariv_storage
 */
class KANARIV_API LibraryStore final {
  public:
    explicit LibraryStore(std::shared_ptr<SqliteConnection> conn);
    ~LibraryStore();
    LibraryStore(const LibraryStore&) = delete;
    LibraryStore& operator=(const LibraryStore&) = delete;

    /// Returns true if the underlying SQLite connection is open.
    bool isOpen() const noexcept;

    /// Lists all registered music library roots.
    kanariv::utils::Expected<std::vector<kanariv::types::Library>> listLibraries();
    /// Registers a new library root directory and returns its assigned library ID.
    kanariv::utils::Expected<int64_t> libraryAdd(std::string_view path, std::string_view name = {});
    /// Updates metadata (name, path, scan timestamps) for an existing library record.
    kanariv::utils::Expected<void> updateLibrary(const kanariv::types::Library& l);
    /// Removes library @p id and its associated catalog entries.
    kanariv::utils::Expected<void> deleteLibrary(int64_t id);
    /// Computes aggregate library statistics and optional top-N entity breakdowns.
    /// When @p sinceMs is set (> 0), top-N breakdowns and total_play_time_ms aggregate
    /// from `history` rows with `started_at >= *sinceMs`.
    kanariv::utils::Expected<kanariv::types::LibraryStats> libraryStats(
        std::optional<int> topTracks = std::nullopt, std::optional<int> topAlbums = std::nullopt,
        std::optional<int> topGenres = std::nullopt, std::optional<int> topArtists = std::nullopt,
        std::optional<int64_t> sinceMs = std::nullopt);
    /// Lists tracks matching the optional filter/sort query @p q.
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    listTracks(std::optional<kanariv::types::TrackQuery> q = std::nullopt);
    /// Performs an FTS5 full-text search across indexed track metadata up to @p limit results.
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    searchTracks(std::string_view query, int limit = 50);
    /// Inspects library @p libraryId for missing files or orphaned rows without modifying storage.
    kanariv::utils::Expected<kanariv::types::LibraryMaintenanceReport>
    generateMaintenanceReport(int64_t libraryId);
    /// Applies the selected cleanup/reconciliation actions in @p options to library @p libraryId.
    kanariv::utils::Expected<kanariv::types::LibraryMaintenanceReport>
    libraryApplyMaintenance(int64_t libraryId,
                            const kanariv::types::LibraryMaintenanceOptions& options);
    /// Exports the full library catalog (libraries, tracks, playlists) to a JSON file.
    kanariv::utils::Expected<void> exportLibraryJson(const std::filesystem::path& outPath);
    /// Imports library catalog data from a JSON export file.
    kanariv::utils::Expected<void> importLibraryJson(const std::filesystem::path& inPath);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
