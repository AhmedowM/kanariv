//! Semantic terminal color palette and capability detection.
//!
//! Honors `NO_COLOR` before color capability detection, keeps the terminal
//! background transparent (`Color::Reset`), and pairs status colors with text
//! or shape indicators so monochrome mode stays legible.

use std::env;

use ratatui::style::{Color, Modifier, Style};

/// Detected or configured terminal color capability.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ColorSupport {
    TrueColor,
    Color256,
    Ansi16,
    Mono,
}

impl ColorSupport {
    /// Detects color capability from environment, checking `NO_COLOR` first.
    #[must_use]
    pub fn detect() -> Self {
        if env::var_os("NO_COLOR").is_some_and(|v| !v.is_empty()) {
            return Self::Mono;
        }
        if let Ok(ct) = env::var("COLORTERM") {
            let lower = ct.to_ascii_lowercase();
            if lower.contains("truecolor") || lower.contains("24bit") {
                return Self::TrueColor;
            }
        }
        if let Ok(term) = env::var("TERM") {
            let lower = term.to_ascii_lowercase();
            if lower == "dumb" {
                return Self::Mono;
            }
            if lower.contains("256color") {
                return Self::Color256;
            }
            return Self::Ansi16;
        }
        #[cfg(windows)]
        {
            // Modern Windows Terminal / ConPTY supports 24-bit color.
            if env::var_os("WT_SESSION").is_some()
                || env::var_os("TERM_PROGRAM").is_some()
                || env::var_os("ConEmuPID").is_some()
            {
                return Self::TrueColor;
            }
            Self::Ansi16
        }
        #[cfg(not(windows))]
        {
            Self::Ansi16
        }
    }
}

/// Semantic theme tokens derived from `docs/assets/logo-dark.svg` (`#e59a3c`).
#[derive(Clone, Copy, Debug)]
pub struct Theme {
    pub support: ColorSupport,
    pub accent: Color,
    pub accent_dim: Color,
    pub fg: Color,
    pub muted: Color,
    pub border: Color,
    pub border_focus: Color,
    pub selection_bg: Color,
    pub selection_fg: Color,
    pub playing: Color,
    pub paused: Color,
    pub warning: Color,
    pub error: Color,
}

impl Theme {
    /// Builds a theme for the detected terminal color support.
    #[must_use]
    pub fn detect() -> Self {
        Self::for_support(ColorSupport::detect())
    }

    /// Builds a theme for an explicit [`ColorSupport`] tier.
    #[must_use]
    pub const fn for_support(support: ColorSupport) -> Self {
        match support {
            ColorSupport::TrueColor => Self {
                support,
                accent: Color::Rgb(0xe5, 0x9a, 0x3c),
                accent_dim: Color::Rgb(0x9e, 0x6b, 0x2a),
                fg: Color::Reset,
                muted: Color::Rgb(0x8e, 0x8d, 0x8a),
                border: Color::Rgb(0x46, 0x45, 0x42),
                border_focus: Color::Rgb(0xe5, 0x9a, 0x3c),
                selection_bg: Color::Rgb(0xe5, 0x9a, 0x3c),
                selection_fg: Color::Rgb(0x16, 0x15, 0x13),
                playing: Color::Rgb(0x6b, 0xcb, 0x77),
                paused: Color::Rgb(0xe5, 0x9a, 0x3c),
                warning: Color::Rgb(0xe5, 0xb8, 0x3c),
                error: Color::Rgb(0xe0, 0x5d, 0x5d),
            },
            ColorSupport::Color256 => Self {
                support,
                accent: Color::Indexed(179),
                accent_dim: Color::Indexed(137),
                fg: Color::Reset,
                muted: Color::Indexed(245),
                border: Color::Indexed(239),
                border_focus: Color::Indexed(179),
                selection_bg: Color::Indexed(179),
                selection_fg: Color::Indexed(16),
                playing: Color::Indexed(114),
                paused: Color::Indexed(179),
                warning: Color::Indexed(221),
                error: Color::Indexed(167),
            },
            ColorSupport::Ansi16 => Self {
                support,
                accent: Color::Yellow,
                accent_dim: Color::DarkGray,
                fg: Color::Reset,
                muted: Color::DarkGray,
                border: Color::DarkGray,
                border_focus: Color::Yellow,
                selection_bg: Color::Yellow,
                selection_fg: Color::Black,
                playing: Color::Green,
                paused: Color::Yellow,
                warning: Color::Yellow,
                error: Color::Red,
            },
            ColorSupport::Mono => Self {
                support,
                accent: Color::Reset,
                accent_dim: Color::Reset,
                fg: Color::Reset,
                muted: Color::Reset,
                border: Color::Reset,
                border_focus: Color::Reset,
                selection_bg: Color::Reset,
                selection_fg: Color::Reset,
                playing: Color::Reset,
                paused: Color::Reset,
                warning: Color::Reset,
                error: Color::Reset,
            },
        }
    }

    /// Style for normal foreground text.
    #[must_use]
    pub const fn text(self) -> Style {
        Style::new().fg(self.fg)
    }

    /// Style for secondary/muted labels.
    #[must_use]
    pub const fn muted(self) -> Style {
        if matches!(self.support, ColorSupport::Mono) {
            Style::new().add_modifier(Modifier::DIM)
        } else {
            Style::new().fg(self.muted)
        }
    }

    /// Style for accented headings and active indicators.
    #[must_use]
    pub const fn accent(self) -> Style {
        Style::new().fg(self.accent).add_modifier(Modifier::BOLD)
    }

    /// Style for selected rows (survives monochrome via `REVERSED`).
    #[must_use]
    pub fn selection(self) -> Style {
        if matches!(self.support, ColorSupport::Mono) {
            Style::new().add_modifier(Modifier::REVERSED | Modifier::BOLD)
        } else {
            Style::new()
                .bg(self.selection_bg)
                .fg(self.selection_fg)
                .add_modifier(Modifier::BOLD)
        }
    }

    /// Style for panel borders based on focus state.
    #[must_use]
    pub const fn border(self, focused: bool) -> Style {
        if focused {
            Style::new()
                .fg(self.border_focus)
                .add_modifier(Modifier::BOLD)
        } else {
            Style::new().fg(self.border)
        }
    }
}
