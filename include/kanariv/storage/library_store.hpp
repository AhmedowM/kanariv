#pragma once

/**
 * @file library_store.hpp
 * @brief SQLite-backed library catalogue, query, stats, and maintenance store.
 * @ingroup kanariv_storage
 */

#include <cstdint>
#include <filesystem>
#include <kanariv/contracts/library_store.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/db.hpp>
#include <kanariv/types/record.hpp>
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
class KANARIV_API LibraryStore final : public kanariv::contracts::ILibraryStore {
  public:
    explicit LibraryStore(std::shared_ptr<SqliteConnection> conn);
    ~LibraryStore() override;
    LibraryStore(const LibraryStore&) = delete;
    LibraryStore& operator=(const LibraryStore&) = delete;

    bool isOpen() const noexcept override;

    kanariv::utils::Expected<std::vector<kanariv::types::Library>> listLibraries() override;
    kanariv::utils::Expected<int64_t> libraryAdd(std::string_view path,
                                                 std::string_view name = {}) override;
    kanariv::utils::Expected<void> libraryUpdate(const kanariv::types::Library& l) override;
    kanariv::utils::Expected<void> libraryDelete(int64_t id) override;
    kanariv::utils::Expected<kanariv::types::LibraryStats>
    libraryStats(std::optional<int> topTracks = std::nullopt,
                 std::optional<int> topAlbums = std::nullopt,
                 std::optional<int> topGenres = std::nullopt,
                 std::optional<int> topArtists = std::nullopt) override;
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    listTracks(std::optional<kanariv::types::TrackQuery> q = std::nullopt) override;
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    searchTracks(std::string_view query, int limit = 50) override;
    kanariv::utils::Expected<kanariv::types::LibraryMaintenanceReport>
    libraryReport(int64_t libraryId) override;
    kanariv::utils::Expected<kanariv::types::LibraryMaintenanceReport>
    libraryApplyMaintenance(int64_t libraryId,
                            const kanariv::types::LibraryMaintenanceOptions& options) override;
    kanariv::utils::Expected<void> exportJson(const std::filesystem::path& outPath) override;
    kanariv::utils::Expected<void> importJson(const std::filesystem::path& inPath) override;

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
