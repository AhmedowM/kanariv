module;
#include <kanariv/types/result.hpp>

export module kanariv.types:result;

export namespace kanariv::ipc {
using ::kanariv::ipc::AnalyzeReport;
using ::kanariv::ipc::AudioFeatures;
using ::kanariv::ipc::Bookmarks;
using ::kanariv::ipc::BuildInfo;
using ::kanariv::ipc::ConfigValue;
using ::kanariv::ipc::ConfigValues;
using ::kanariv::ipc::Devices;
using ::kanariv::ipc::DspSettings;
using ::kanariv::ipc::Empty;
using ::kanariv::ipc::EqPresetItem;
using ::kanariv::ipc::EqPresets;
using ::kanariv::ipc::ExpectedReply;
using ::kanariv::ipc::History;
using ::kanariv::ipc::LibraryMaintenanceReport;
using ::kanariv::ipc::Lyrics;
using ::kanariv::ipc::ParametricBandResult;
using ::kanariv::ipc::PlaylistCreated;
using ::kanariv::ipc::PlaylistData;
using ::kanariv::ipc::PlaylistImportReport;
using ::kanariv::ipc::PlaylistLoaded;
using ::kanariv::ipc::Playlists;
using ::kanariv::ipc::QueueAddItem;
using ::kanariv::ipc::QueueAddReport;
using ::kanariv::ipc::QueueCreated;
using ::kanariv::ipc::QueueEntry;
using ::kanariv::ipc::QueueRemoveItem;
using ::kanariv::ipc::QueueRemoveReport;
using ::kanariv::ipc::Queues;
using ::kanariv::ipc::QueueTracks;
using ::kanariv::ipc::Result;
using ::kanariv::ipc::ScanReport;
using ::kanariv::ipc::SearchResults;
using ::kanariv::ipc::SingleTrack;
using ::kanariv::ipc::Spectrum;
using ::kanariv::ipc::Status;
using ::kanariv::ipc::TagBatchEditResult;
using ::kanariv::ipc::TrackInfo;
using ::kanariv::ipc::Tracks;
using ::kanariv::ipc::DeviceProfilesResult;
using ::kanariv::ipc::DuplicatesResult;
using ::kanariv::ipc::FolderPrefsResult;
using ::kanariv::ipc::FolderTreeResult;
using ::kanariv::ipc::ListeningRecapResult;
using ::kanariv::ipc::PatternBatchItem;
using ::kanariv::ipc::PatternBatchResult;
using ::kanariv::ipc::VolumeInfo;
using ::kanariv::ipc::WaveformData;
} // namespace kanariv::ipc
