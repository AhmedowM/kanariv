#pragma once

/**
 * @file types.hpp
 * @brief Main header for kanariv.types -- dependency-free shared value types.
 * @ingroup kanariv_types
 * @details Bottom layer of the component graph. Provides the wire enums
 * (RepeatMode, PlaybackState) and the plain-data records (TrackRow, Playlist,
 * QueueItem, HistoryEntry, Bookmark) shared by engine, ipc, storage and
 * service, so no component has to include another just to name them. The wire
 * enums and their inverse parsers (`types/format.hpp`) live here
 * too. No dependencies.
 */

#include <kanariv/types/command.hpp>
#include <kanariv/types/engine.hpp>
#include <kanariv/types/format.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/types/status.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/types/wire.hpp>
