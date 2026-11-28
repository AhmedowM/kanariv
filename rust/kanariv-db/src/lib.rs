//! Experimental Rust implementation of the kanariv persistence layer.
//!
//! Scope (phase 3 of `rust/README.md`):
//! - the exact schema from `src/db/core.cpp`, including FTS5 and triggers;
//! - track CRUD, three-stage search, queues, manual playlists, history,
//!   bookmarks, lyrics, libraries and aggregate statistics;
//! - the playback-engine state sidecar (`state_store`), which the C++ daemon also
//!   reads and writes.
//!
//! Not implemented here: smart-playlist evaluation, background write batching, and
//! the C ABI adapter that would implement `kanariv::contracts` persistence ports.
//!
//! `kanariv-service` hosts the daemon on top of this crate; the audio path is
//! untouched and stores rows and the sidecar only.

#![allow(clippy::missing_errors_doc, clippy::must_use_candidate)]

mod error;
mod maintenance;
mod model;
mod schema;
mod state_store;
mod store;

pub use error::{DbError, Result};
pub use maintenance::{classify_path, MaintenanceReport, PathState};
pub use model::{
    Bookmark, HistoryEntry, Library, LibraryReport, Lyrics, PlaybackStats, Playlist, Queue,
    QueueItem, ScanTotals, SourceKind, SourceRef, TopRow, TrackRow,
};
pub use schema::SCHEMA;
pub use state_store::{
    parse_state, parse_text, state_json, state_payload, EngineState, StateStore,
};
pub use store::{Store, TrackFilter};
