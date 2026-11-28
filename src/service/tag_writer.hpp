/**
 * @file tag_writer.hpp
 * @brief Audio file tag writing via TagLib (service-local).
 * @details Full-state writer: persists all eight editable tag fields of a
 * track row into the audio file. The service merges the edited field into
 * the row first, writes the file, then re-registers (rescan) so the DB row
 * always mirrors file bytes. Formats outside the writable set report
 * InvalidArg and leave both file and DB untouched.
 */
#pragma once

#include <filesystem>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>

namespace kanariv::contracts {
// Reference params need only the declaration: the definition is the track port.
class ITrackStore;
} // namespace kanariv::contracts

namespace kanariv::service::detail {

/**
 * @brief Reports whether TagLib can write tags for a path.
 * @param p Audio file path (extension check, case-insensitive).
 */
bool canWriteFileTags(const std::filesystem::path& p);

/**
 * @brief Writes a track row's tag fields into its audio file.
 * @param p Audio file path.
 * @param t TrackRow row carrying the desired tag state (id/path ignored).
 * @return Success or Error (InvalidArg for unsupported formats, Io for
 * TagLib open/save failures).
 */
kanariv::utils::Expected<void> writeFileTags(const std::filesystem::path& p,
                                             const kanariv::types::TrackRow& t);

/**
 * @brief Re-registers a track row after its file was tag-edited.
 * @param tracks TrackRow store.
 * @param t Row carrying the merged tag fields, path, and id.
 * @return Updated row or Error.
 * @details Tag fields stay as merged (what was written); fingerprint, size,
 * mtime, and audio technicals refresh from the new bytes. The id is stable:
 * lookup is path-keyed, never fingerprint-keyed (the fingerprint changed).
 */
kanariv::utils::Expected<kanariv::types::TrackRow>
reregisterTrackRow(kanariv::contracts::ITrackStore& tracks, kanariv::types::TrackRow t);

/**
 * @brief The measurement half of `reregisterTrackRow`, with no store involved.
 * @param t Row carrying the merged tag fields, path, and id.
 * @return Refreshed row or Error (the fingerprint is the only failure).
 * @details Split out for the Rust daemon's bridge: there the store is Rust's own,
 * so the C++ side measures the rewritten file and the caller persists the row.
 */
kanariv::utils::Expected<kanariv::types::TrackRow>
refreshRowFromDisk(kanariv::types::TrackRow t);

} // namespace kanariv::service::detail
