#pragma once

/**
 * @file scan.hpp
 * @brief DB-coupled library scanning: discover files and upsert them.
 * @ingroup kanariv_library
 * @details Library scanning is split at the persistence seam:
 * - `kanariv::media` owns the pure, DB-free half: filesystem walk,
 *   extension filter, BLAKE3 fingerprinting and metadata extraction
 *   (`kanariv::media::scanTracks`, `kanariv::media::scanTracksToVector`).
 * - `kanariv::library` owns the orchestration: `Scanner` walks a configured
 *   library root and upserts the discovered tracks in bounded transactions.
 *   It is the only component that needs both the media stack and the store.
 */

#include <cstdint>
#include <expected>
#include <functional>
#include <kanariv/media/scan.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string_view>

namespace kanariv::library {

/**
 * @brief Scans library roots and persists the discovered tracks.
 * @ingroup kanariv_library
 * @details Implements `contracts::ILibraryScanner` over one open database.
 * The scanner keeps the database alive for as long as it lives; it holds the
 * store's write lock only per batch, so concurrent readers never observe a
 * half-applied scan.
 * @par Thread safety
 * Thread-safe: batches take the database lock internally. The caller must not
 * hold the database lock across `scanLibrary`.
 */
class KANARIV_API Scanner final {
  public:
    explicit Scanner(std::shared_ptr<kanariv::storage::Storage> storage);

    /// Scans the root directory of library @p libraryId, indexing new/updated tracks into storage.
    kanariv::utils::Expected<void>
    scanLibrary(int64_t libraryId,
                std::function<void(int64_t, int64_t, std::string_view)> progress = {},
                kanariv::media::ScanMode mode = kanariv::media::ScanMode::Sampled);

  private:
    std::shared_ptr<kanariv::storage::Storage> db_;
};

} // namespace kanariv::library
