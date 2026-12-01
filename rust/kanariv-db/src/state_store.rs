//! The playback-engine state sidecar: `<db path>.state.json`, the JSON adapter of
//! `contracts::IPlaybackStateStore` (`src/db/state_store.cpp`).
//!
//! This is a second wire format, and the strictest one in the port: the *running* C++
//! daemon reads and writes it, so during an A/B window a Rust daemon and a C++ daemon
//! alternate on one file. Every byte is therefore pinned to `toJson`'s output -- key
//! order, two-space indent, one trailing newline, and `volume` widened from `f32` to
//! `f64` so `0.4` prints as `0.4000000059604645`.
//!
//! Reading is deliberately forgiving in one direction only: a document whose `version`
//! is not `1`, or whose `shuffle`/`shuffle_perm` hold the wrong type, is *unusable*
//! rather than partially parsed, and the store falls back to the `.prev` generation and
//! then to defaults. Scalar fields that are merely out of range are clamped.

use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

use serde_json::{Map, Value};

use crate::{DbError, Result};

/// `stateVersion`; a file with any other version is ignored.
const STATE_VERSION: i64 = 1;

/// `types::EngineState`, with the C++'s member initializers as the defaults.
#[derive(Debug, Clone, PartialEq)]
pub struct EngineState {
    /// Active queue name (defaults to `"default"`).
    pub queue_name: String,
    /// Zero-based cursor index in the active queue.
    pub cursor_pos: i64,
    /// Path of the current track, if any.
    pub current_path: String,
    /// Database ID of the current track, if any.
    pub current_track_id: Option<i64>,
    /// Shuffle permutation of queue indices.
    pub shuffle_perm: Vec<i64>,
    /// The wire value of `types::RepeatMode`: `0` off, `1` all, `2` one.
    pub repeat_mode: i32,
    /// Whether shuffle mode is enabled.
    pub shuffle_enabled: bool,
    /// Output volume scalar (`0.0..=1.0+`).
    pub volume: f32,
    /// Volume level saved prior to muting.
    pub pre_mute_volume: f32,
    /// Saved playback position in milliseconds.
    pub position_ms: i64,
}

impl Default for EngineState {
    fn default() -> Self {
        Self {
            queue_name: "default".to_string(),
            cursor_pos: 0,
            current_path: String::new(),
            current_track_id: None,
            shuffle_perm: Vec::new(),
            repeat_mode: 0,
            shuffle_enabled: false,
            volume: 1.0,
            // The C++ starts the restore level at half scale, not at full.
            pre_mute_volume: 0.5,
            position_ms: 0,
        }
    }
}

#[must_use]
fn repeat_name(mode: i32) -> &'static str {
    match mode {
        2 => "one",
        1 => "all",
        _ => "off",
    }
}

#[must_use]
fn repeat_from_name(name: &str) -> i32 {
    match name {
        "one" => 2,
        "all" => 1,
        _ => 0,
    }
}

/// `toJson(const EngineState&)`, in insertion order.
#[must_use]
pub fn state_json(state: &EngineState) -> Value {
    let mut doc = Map::new();
    doc.insert("version".to_string(), Value::from(STATE_VERSION));
    doc.insert(
        "queue_name".to_string(),
        Value::String(if state.queue_name.is_empty() {
            "default".to_string()
        } else {
            state.queue_name.clone()
        }),
    );
    doc.insert("cursor".to_string(), Value::from(state.cursor_pos));
    doc.insert(
        "current_path".to_string(),
        Value::String(state.current_path.clone()),
    );
    if let Some(id) = state.current_track_id {
        doc.insert("current_track_id".to_string(), Value::from(id));
    }
    doc.insert("shuffle".to_string(), Value::from(state.shuffle_enabled));
    doc.insert(
        "repeat".to_string(),
        Value::String(repeat_name(state.repeat_mode).to_string()),
    );
    doc.insert(
        "shuffle_perm".to_string(),
        Value::Array(
            state
                .shuffle_perm
                .iter()
                .copied()
                .map(Value::from)
                .collect(),
        ),
    );
    doc.insert("volume".to_string(), Value::from(f64::from(state.volume)));
    doc.insert(
        "pre_mute_volume".to_string(),
        Value::from(f64::from(state.pre_mute_volume)),
    );
    doc.insert("position_ms".to_string(), Value::from(state.position_ms));
    Value::Object(doc)
}

/// `parseState`: `None` means the document is not this format, which sends the caller to
/// the previous generation rather than trusting half of a broken record.
#[must_use]
pub fn parse_state(doc: &Value) -> Option<EngineState> {
    let doc = doc.as_object()?;
    if doc.get("version").and_then(Value::as_i64) != Some(STATE_VERSION) {
        return None;
    }
    let mut state = EngineState::default();
    if let Some(name) = doc.get("queue_name").and_then(Value::as_str) {
        state.queue_name = name.to_string();
    }
    if state.queue_name.is_empty() {
        state.queue_name = "default".to_string();
    }
    if let Some(value) = doc.get("cursor") {
        if !value.is_number() {
            return None;
        }
        state.cursor_pos = value.as_i64()?.max(0);
    }
    if let Some(path) = doc.get("current_path").and_then(Value::as_str) {
        state.current_path = path.to_string();
    }
    if let Some(id) = doc.get("current_track_id") {
        if !id.is_number() {
            return None;
        }
        state.current_track_id = Some(id.as_i64()?);
    }
    if let Some(shuffle) = doc.get("shuffle") {
        if !shuffle.is_boolean() {
            return None;
        }
        state.shuffle_enabled = shuffle.as_bool()?;
    }
    if let Some(mode) = doc.get("repeat").and_then(Value::as_str) {
        state.repeat_mode = repeat_from_name(mode);
    }
    if let Some(perm) = doc.get("shuffle_perm") {
        if !perm.is_array() {
            return None;
        }
        for entry in perm.as_array()? {
            if !entry.is_i64() {
                return None;
            }
            state.shuffle_perm.push(entry.as_i64()?);
        }
    }
    if let Some(volume) = doc.get("volume") {
        if !volume.is_number() {
            return None;
        }
        state.volume = volume.as_f64()?.clamp(0.0, 1.0) as f32;
    }
    if let Some(pre_mute) = doc.get("pre_mute_volume") {
        if !pre_mute.is_number() {
            return None;
        }
        let pre_mute = pre_mute.as_f64()? as f32;
        // Outside (0,1] the stored value is meaningless, so the default survives.
        if pre_mute > 0.0 && pre_mute <= 1.0 {
            state.pre_mute_volume = pre_mute;
        }
    }
    if let Some(position) = doc.get("position_ms") {
        if !position.is_number() {
            return None;
        }
        state.position_ms = position.as_i64()?.max(0);
    }
    Some(state)
}

/// The exact file body: `dump(2)` plus one trailing newline. `to_string_pretty` is the
/// two-space form nlohmann writes, so an empty array stays on one line; the key order
/// comes from `state_json`.
#[must_use]
pub fn state_payload(state: &EngineState) -> String {
    let mut text =
        serde_json::to_string_pretty(&state_json(state)).unwrap_or_else(|_| String::new());
    text.push('\n');
    text
}

fn with_suffix(path: &Path, suffix: &str) -> PathBuf {
    let mut name = path
        .file_name()
        .map_or_else(String::new, |n| n.to_string_lossy().into_owned());
    name.push_str(suffix);
    path.with_file_name(name)
}

/// `ioError`: the C++ message is `"<what> '<generic path>'"`.
fn io_error(what: &str, path: &Path, err: &std::io::Error) -> DbError {
    DbError::io(format!(
        "{what} '{}' ({err})",
        path.to_string_lossy().replace('\\', "/")
    ))
}

fn read_if_exists(path: &Path) -> Option<String> {
    fs::read(path)
        .ok()
        .map(|bytes| String::from_utf8_lossy(&bytes).into_owned())
}

/// Parses a JSON state sidecar string into an [`EngineState`], returning `None` if malformed or unsupported.
pub fn parse_text(text: &str) -> Option<EngineState> {
    serde_json::from_str(text)
        .ok()
        .and_then(|doc| parse_state(&doc))
}

/// `JsonPlaybackStateStore`: the file-backed store, or the in-memory one the C++ uses
/// when the database has no path.
#[derive(Debug, Default)]
pub struct StateStore {
    path: Option<PathBuf>,
    memory: std::sync::Mutex<Option<EngineState>>,
}

impl StateStore {
    /// `makePlaybackStateStore`: the sidecar sits next to the database file.
    #[must_use]
    pub fn for_db(db_path: &Path) -> Self {
        if db_path.as_os_str().is_empty() {
            return Self::default();
        }
        Self {
            path: Some(with_suffix(db_path, ".state.json")),
            memory: std::sync::Mutex::new(None),
        }
    }

    /// Returns the path to the `.state.json` sidecar file, or `None` for an in-memory store.
    #[must_use]
    pub fn path(&self) -> Option<&Path> {
        self.path.as_deref()
    }

    /// The `.prev` generation's name, for the recovery tests and the parity harness.
    #[must_use]
    pub fn previous_path(&self) -> Option<PathBuf> {
        self.path.as_deref().map(|p| with_suffix(p, ".prev"))
    }

    /// `load`: a corrupt or absent file is a default snapshot, never an error. The
    /// primary generation wins whenever it parses; only an unusable one falls through.
    #[must_use]
    pub fn load(&self) -> EngineState {
        let Some(path) = self.path.as_deref() else {
            let guard = self
                .memory
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            return guard.clone().unwrap_or_default();
        };
        if let Some(text) = read_if_exists(path) {
            if let Some(state) = parse_text(&text) {
                return state;
            }
        }
        if let Some(previous) = self.previous_path() {
            if let Some(text) = read_if_exists(&previous) {
                if let Some(state) = parse_text(&text) {
                    return state;
                }
            }
        }
        EngineState::default()
    }

    /// `save`: `dump(2)` plus a newline, written to a flushed temp file and renamed over
    /// the target after rotating exactly one `.prev` generation.
    ///
    /// # Errors
    /// `Io` when the state directory, the temp file or the final rename fails. A failed
    /// rotation is not an error: the backup is best effort and must not block the write.
    pub fn save(&self, state: &EngineState) -> Result<()> {
        let Some(path) = self.path.as_deref() else {
            *self
                .memory
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner) = Some(state.clone());
            return Ok(());
        };
        let dir = path.parent().unwrap_or_else(|| Path::new(""));
        if !dir.as_os_str().is_empty() {
            fs::create_dir_all(dir)
                .map_err(|err| io_error("cannot create engine state directory", dir, &err))?;
        }
        let payload = state_payload(state);
        let tmp = with_suffix(path, ".tmp");
        write_flushed(&tmp, payload.as_bytes())
            .map_err(|err| io_error("cannot write engine state", &tmp, &err))?;
        let _ = fs::rename(path, with_suffix(path, ".prev"));
        if let Err(err) = fs::rename(&tmp, path) {
            let _ = fs::remove_file(&tmp);
            return Err(io_error("cannot replace engine state", path, &err));
        }
        Ok(())
    }
}

/// `fwrite` + `fflush` + `_commit`: the payload must be on disk before the rename.
fn write_flushed(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    let mut file = fs::File::create(path)?;
    file.write_all(bytes)?;
    file.flush()?;
    file.sync_all()
}
