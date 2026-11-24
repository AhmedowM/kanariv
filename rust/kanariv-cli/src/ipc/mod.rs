//! Wire codec re-exports from the shared `kanariv-ipc` crate.

pub use kanariv_ipc::{
    encode, encode_request, parse_reply, Bookmark, Command, ConfigValue, Connection, DeviceInfo,
    HistoryEntry, LibraryStats, Lyrics, Payload, PlaybackState, Playlist, QueueEntry, RepeatMode,
    Reply, Status, TagBatchEditEntry, TopEntity, Track,
};
