#pragma once

/**
 * @file record_json.hpp
 * @brief JSON serialization for shared record types.
 * @ingroup kanariv_utils
 * @details Single definition of the `TrackRow` <-> `Json` mapping used by the db
 * export/import path and the IPC wire codec. It lives in `utils` (below both
 * `db` and `ipc`) so neither component has to link the other. Keys keep
 * insertion order; deserialization tolerates missing keys and normalizes
 * `library_id == 0` to 1. `dirty` is read as a boolean with a legacy integer
 * (0/1) fallback. A missing or invalid `fingerprint` hex falls back to a
 * deterministic path-derived digest.
 */

#include <expected>
#include <kanariv/fwd.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/json.hpp>
#include <span>
#include <string>
#include <string_view>

namespace kanariv::utils {

/**
 * @brief Serializes a TrackRow to JSON.
 * @ingroup kanariv_utils
 * @param t TrackRow to serialize.
 * @return JSON object with all TrackRow fields; fingerprint is hex-encoded.
 * Keys keep insertion order (ordered backend behind `kanariv::utils::Json`).
 * @par Thread safety
 * Pure function, thread-safe.
 */
KANARIV_API Json trackToJson(const kanariv::types::TrackRow& t);

/**
 * @brief Deserializes a TrackRow from ordered JSON.
 * @ingroup kanariv_utils
 * @param j JSON object (as produced by `trackToJson`).
 * @return TrackRow on success, or `Error` with `StatusCode::Corrupt` if parsing fails.
 * @details Missing keys use defaults; `library_id == 0` is normalized to 1.
 * If `fingerprint` is missing or not valid hex, a fallback fingerprint
 * derived from `path` is used.
 * @par Thread safety
 * Pure function, thread-safe.
 * @see trackToJson
 */
KANARIV_API kanariv::utils::Expected<kanariv::types::TrackRow> trackFromJson(const Json& j);

/**
 * @brief Appends a JSON-escaped string literal (`"..."`) to @p out without DOM allocation.
 * @ingroup kanariv_utils
 */
KANARIV_API void appendJsonString(std::string& out, std::string_view text);

/**
 * @brief Appends a JSON array of TrackRow objects (`[...]`) to @p out without DOM allocation.
 * @ingroup kanariv_utils
 */
KANARIV_API void appendTracksJsonArray(std::string& out,
                                       std::span<const kanariv::types::TrackRow> tracks);

} // namespace kanariv::utils
