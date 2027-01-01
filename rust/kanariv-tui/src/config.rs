//! TUI configuration and runtime endpoint discovery.

use std::env;
use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use serde_json::Value;

/// How album cover art is rendered in the Now Playing view.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CoverMode {
    /// Probe Kitty / Sixel / iTerm2 and fall back to Unicode halfblocks.
    #[default]
    Auto,
    /// Force Kitty graphics protocol.
    Kitty,
    /// Force Sixel graphics protocol.
    Sixel,
    /// Force iTerm2 inline image protocol.
    Iterm2,
    /// Force Unicode halfblocks (`▀`/`▄`) with truecolor.
    Halfblocks,
    /// Render grayscale/colorized ASCII art.
    Ascii,
    /// Disable cover art rendering.
    Off,
}

impl CoverMode {
    /// Cycles to the next cover rendering mode.
    #[must_use]
    pub const fn next(self) -> Self {
        match self {
            Self::Auto | Self::Halfblocks => Self::Ascii,
            Self::Kitty => Self::Sixel,
            Self::Sixel => Self::Iterm2,
            Self::Iterm2 => Self::Halfblocks,
            Self::Ascii => Self::Off,
            Self::Off => Self::Auto,
        }
    }

    /// Human-readable label for status badges.
    #[must_use]
    pub const fn label(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::Kitty => "kitty",
            Self::Sixel => "sixel",
            Self::Iterm2 => "iterm2",
            Self::Halfblocks => "halfblock",
            Self::Ascii => "ascii",
            Self::Off => "off",
        }
    }
}

/// Audio visualizer data source.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum VisualizerBackend {
    /// Use built-in daemon FFT over IPC (or `cava` if configured).
    #[default]
    Auto,
    /// Built-in daemon FFT (`SpectrumReq` IPC).
    DaemonFft,
    /// Compiled-in `cavacore` analyzer running inside the daemon.
    Cava,
    /// Smart decomposed spectrum (HPSS + spectral-flux onset + role-aware envelopes).
    Smart,
}

impl VisualizerBackend {
    /// Human-readable label for status badges.
    #[must_use]
    pub const fn label(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::DaemonFft => "fft",
            Self::Cava => "cava",
            Self::Smart => "smart",
        }
    }
}

/// Raw-PCM reactivity curve preset for `VisualizerFrameReq`.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum VisualizerReactivity {
    /// Gentle breathing response for acoustic, classical, or ambient tracks.
    Calm,
    /// Balanced transient punch across mixed genres.
    #[default]
    Balanced,
    /// Aggressive Trap Nation / Phonk kick & drop punch.
    Punchy,
}

impl VisualizerReactivity {
    /// Cycles to the next reactivity preset.
    #[must_use]
    pub const fn next(self) -> Self {
        match self {
            Self::Calm => Self::Balanced,
            Self::Balanced => Self::Punchy,
            Self::Punchy => Self::Calm,
        }
    }

    /// Human-readable wire label.
    #[must_use]
    pub const fn label(self) -> &'static str {
        match self {
            Self::Calm => "calm",
            Self::Balanced => "balanced",
            Self::Punchy => "punchy",
        }
    }
}

/// Visual presentation style for the spectrum visualizer.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum VisualizerStyle {
    /// Classic vertical spectrum bars.
    #[default]
    Bars,
    /// Mirrored waveform / symmetric bars.
    Mirrored,
    /// High-resolution Braille dot curve.
    Braille,
}

impl VisualizerStyle {
    /// Cycles to the next visualizer style.
    #[must_use]
    pub const fn next(self) -> Self {
        match self {
            Self::Bars => Self::Mirrored,
            Self::Mirrored => Self::Braille,
            Self::Braille => Self::Bars,
        }
    }

    /// Human-readable label for status badges.
    #[must_use]
    pub const fn label(self) -> &'static str {
        match self {
            Self::Bars => "bars",
            Self::Mirrored => "mirror",
            Self::Braille => "braille",
        }
    }
}

/// Persistent TUI preferences (stored in `tui.json` beside `config.json`).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
#[allow(clippy::struct_excessive_bools)]
pub struct TuiConfig {
    pub cover_mode: CoverMode,
    pub visualizer_enabled: bool,
    pub visualizer_backend: VisualizerBackend,
    pub visualizer_reactivity: VisualizerReactivity,
    pub visualizer_style: VisualizerStyle,
    pub visualizer_fps: u8,
    pub mouse_enabled: bool,
    pub reduced_motion: bool,
}

impl Default for TuiConfig {
    fn default() -> Self {
        Self {
            cover_mode: CoverMode::Auto,
            visualizer_enabled: true,
            visualizer_backend: VisualizerBackend::Auto,
            visualizer_reactivity: VisualizerReactivity::Balanced,
            visualizer_style: VisualizerStyle::Bars,
            visualizer_fps: 60,
            mouse_enabled: true,
            reduced_motion: env_truthy("NO_MOTION")
                || env_truthy("REDUCED_MOTION")
                || env_truthy("KANARIV_REDUCED_MOTION"),
        }
    }
}

impl TuiConfig {
    /// Loads `tui.json` beside `config_path` if it exists; falls back to defaults.
    #[must_use]
    pub fn load_near(config_path: &Path) -> Self {
        let tui_path = tui_config_path(config_path);
        let Ok(raw) = fs::read_to_string(tui_path) else {
            return Self::default();
        };
        let mut cfg: Self = serde_json::from_str(&raw).unwrap_or_default();
        if env_truthy("NO_MOTION")
            || env_truthy("REDUCED_MOTION")
            || env_truthy("KANARIV_REDUCED_MOTION")
        {
            cfg.reduced_motion = true;
        }
        cfg.visualizer_fps = cfg.visualizer_fps.clamp(5, 60);
        cfg
    }

    /// Saves `tui.json` beside `config_path` (best effort).
    pub fn save_near(&self, config_path: &Path) {
        let tui_path = tui_config_path(config_path);
        if let Some(parent) = tui_path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        if let Ok(json) = serde_json::to_string_pretty(self) {
            let _ = fs::write(tui_path, json);
        }
    }
}

fn tui_config_path(config_path: &Path) -> PathBuf {
    config_path
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .map_or_else(|| PathBuf::from("tui.json"), |p| p.join("tui.json"))
}

fn env_truthy(name: &str) -> bool {
    env::var(name).is_ok_and(|v| !v.is_empty() && v != "0" && !v.eq_ignore_ascii_case("false"))
}

/// Resolved daemon connection target.
#[derive(Clone, Debug)]
pub struct RuntimeTarget {
    pub config_path: PathBuf,
    pub db_path: PathBuf,
    pub socket_path: String,
    pub daemon_bin: Option<PathBuf>,
}

impl RuntimeTarget {
    /// Resolves config, DB, and IPC socket paths matching `kanariv::config`.
    #[must_use]
    pub fn resolve(
        config_override: Option<PathBuf>,
        socket_override: Option<String>,
        daemon_bin: Option<PathBuf>,
    ) -> Self {
        let config_path = config_override.unwrap_or_else(default_config_path);
        let mut db_path = default_db_path();
        let mut socket_path = String::new();

        if let Ok(raw) = fs::read_to_string(&config_path) {
            if let Ok(json) = serde_json::from_str::<Value>(&raw) {
                if let Some(s) = json.get("dbPath").and_then(Value::as_str) {
                    if !s.is_empty() {
                        db_path = PathBuf::from(s);
                    }
                }
                if let Some(s) = json.get("socketPath").and_then(Value::as_str) {
                    if !s.is_empty() {
                        socket_path = s.to_string();
                    }
                }
            }
        }

        if let Some(sock) = socket_override.filter(|s| !s.is_empty()) {
            socket_path = sock;
        }
        if socket_path.is_empty() {
            socket_path = default_socket_path(&db_path);
        }

        Self {
            config_path,
            db_path,
            socket_path,
            daemon_bin,
        }
    }
}

fn default_config_path() -> PathBuf {
    #[cfg(windows)]
    if let Some(appdata) = env::var_os("APPDATA").filter(|v| !v.is_empty()) {
        return PathBuf::from(appdata).join("kanariv").join("config.json");
    }
    if let Some(xdg) = env::var_os("XDG_CONFIG_HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(xdg).join("kanariv").join("config.json");
    }
    if let Some(home) = env::var_os("HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(home)
            .join(".config")
            .join("kanariv")
            .join("config.json");
    }
    PathBuf::from("kanariv.json")
}

fn default_db_path() -> PathBuf {
    #[cfg(windows)]
    if let Some(local_app) = env::var_os("LOCALAPPDATA").filter(|v| !v.is_empty()) {
        return PathBuf::from(local_app).join("kanariv").join("library.db");
    }
    if let Some(xdg) = env::var_os("XDG_DATA_HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(xdg).join("kanariv").join("library.db");
    }
    if let Some(home) = env::var_os("HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(home)
            .join(".local")
            .join("share")
            .join("kanariv")
            .join("library.db");
    }
    PathBuf::from("library.db")
}

fn default_socket_path(db_path: &Path) -> String {
    let generic = db_path.to_string_lossy().replace('\\', "/");
    let id = endpoint_id_for_db(&generic);
    #[cfg(windows)]
    {
        format!(r"\\.\pipe\kanariv-{id}")
    }
    #[cfg(not(windows))]
    {
        if let Some(runtime_dir) = env::var_os("XDG_RUNTIME_DIR").filter(|v| !v.is_empty()) {
            return PathBuf::from(runtime_dir)
                .join(format!("kanariv-{id}.sock"))
                .to_string_lossy()
                .into_owned();
        }
        env::temp_dir()
            .join(format!("kanariv-{id}.sock"))
            .to_string_lossy()
            .into_owned()
    }
}

fn endpoint_id_for_db(db_path_generic: &str) -> String {
    const FNV_OFFSET: u64 = 0xcbf2_9ce4_8422_2325;
    const FNV_PRIME: u64 = 0x0000_0100_0000_01b3;
    let mut hash = FNV_OFFSET;
    for &byte in db_path_generic.as_bytes() {
        hash ^= u64::from(byte);
        hash = hash.wrapping_mul(FNV_PRIME);
    }
    format!("{hash:016x}")
}
