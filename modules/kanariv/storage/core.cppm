module;
#include <kanariv/storage/bookmark_store.hpp>
#include <kanariv/storage/eq_preset_store.hpp>
#include <kanariv/storage/history_store.hpp>
#include <kanariv/storage/json_state_store.hpp>
#include <kanariv/storage/library_store.hpp>
#include <kanariv/storage/lyrics_store.hpp>
#include <kanariv/storage/playlist_store.hpp>
#include <kanariv/storage/queue_store.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/storage/track_store.hpp>

export module kanariv.storage:core;

export namespace kanariv::storage {
using ::kanariv::storage::BookmarkStore;
using ::kanariv::storage::EqPreset;
using ::kanariv::storage::EqPresetStore;
using ::kanariv::storage::HistoryStore;
using ::kanariv::storage::JsonPlaybackStateStore;
using ::kanariv::storage::LibraryStore;
using ::kanariv::storage::LyricsStore;
using ::kanariv::storage::makePlaybackStateStore;
using ::kanariv::storage::makeStorage;
using ::kanariv::storage::PlaylistStore;
using ::kanariv::storage::QueueStore;
using ::kanariv::storage::Storage;
using ::kanariv::storage::StorageOptions;
using ::kanariv::storage::TrackStore;
} // namespace kanariv::storage
