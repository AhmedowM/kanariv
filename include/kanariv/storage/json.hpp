#pragma once

/**
 * @file json.hpp
 * @brief JSON import/export for tracks.
 * @ingroup kanariv_db
 * @details Implements `exportJson` and `importJson` for JSON serialization of
 * TrackRow rows. The TrackRow codec itself lives in `kanariv::utils`
 * (`utils/record_json.hpp`). Uses ordered JSON (keys in insertion order) to
 * preserve field order across export/import.
 */

#include <expected>
#include <filesystem>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/record_json.hpp>

namespace kanariv::storage {

/**
 * @brief Exports all tracks to a JSON file.
 * @ingroup kanariv_storage
 * @param storage Storage to export from.
 * @param outPath Destination file path.
 * @return Success, or `Error` with `StatusCode::Internal`/`Io` on DB or file failure.
 */
KANARIV_API kanariv::utils::Expected<void> exportJson(Storage& storage,
                                                      const std::filesystem::path& outPath);

/**
 * @brief Imports tracks from a JSON file (transactional upsert).
 * @ingroup kanariv_storage
 * @param storage Storage to import into.
 * @param inPath Source file path.
 */
KANARIV_API kanariv::utils::Expected<void> importJson(Storage& storage,
                                                      const std::filesystem::path& inPath);

} // namespace kanariv::storage
