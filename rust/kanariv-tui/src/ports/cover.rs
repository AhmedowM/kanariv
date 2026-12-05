//! Cover art decoding, terminal image protocol detection, and ASCII fallback.

use image::imageops::FilterType;
use image::{DynamicImage, GenericImageView};
use ratatui::layout::Rect;
use ratatui::style::Color;
use ratatui::text::{Line, Span};
use ratatui::widgets::Paragraph;
use ratatui::Frame;
use ratatui_image::picker::{Picker, ProtocolType};
use ratatui_image::protocol::StatefulProtocol;
use ratatui_image::StatefulImage;

use crate::config::CoverMode;
use crate::theme::Theme;

const ASCII_RAMP: &[u8] = b" .:-=+*#%@";

/// Holds the terminal image protocol picker and the currently decoded cover art.
pub struct CoverRenderer {
    picker: Picker,
    image: Option<DynamicImage>,
    protocol: Option<StatefulProtocol>,
    cached_track_id: i64,
}

impl CoverRenderer {
    /// Initializes protocol detection from environment hints (avoiding blocking
    /// stdio queries on terminals/PTYs that do not answer Kitty/DA1 probes).
    #[must_use]
    pub fn detect() -> Self {
        let mut picker = Picker::from_fontsize((8, 16));
        if std::env::var_os("KITTY_WINDOW_ID").is_some() {
            picker.set_protocol_type(ProtocolType::Kitty);
        } else if let Ok(prog) = std::env::var("TERM_PROGRAM") {
            let lower = prog.to_ascii_lowercase();
            if lower.contains("iterm") || lower.contains("wezterm") || lower.contains("ghostty") {
                picker = Picker::from_query_stdio().unwrap_or(picker);
            }
        }
        Self {
            picker,
            image: None,
            protocol: None,
            cached_track_id: 0,
        }
    }

    /// Initializes a non-probing renderer for headless/unit tests.
    #[must_use]
    pub fn for_tests() -> Self {
        Self {
            picker: Picker::from_fontsize((8, 16)),
            image: None,
            protocol: None,
            cached_track_id: 0,
        }
    }

    /// Decodes raw image bytes and prepares the protocol state for `mode`.
    pub fn set_cover(&mut self, track_id: i64, bytes: &[u8], mode: CoverMode) {
        let Ok(img) = image::load_from_memory(bytes) else {
            self.clear();
            return;
        };
        self.cached_track_id = track_id;
        self.image = Some(img);
        self.rebuild_protocol(mode);
    }

    /// Rebuilds the protocol state when [`CoverMode`] changes.
    pub fn rebuild_protocol(&mut self, mode: CoverMode) {
        let Some(img) = self.image.as_ref() else {
            self.protocol = None;
            return;
        };
        if matches!(mode, CoverMode::Off | CoverMode::Ascii) {
            self.protocol = None;
            return;
        }
        let mut picker = self.picker;
        match mode {
            CoverMode::Auto => {}
            CoverMode::Kitty => picker.set_protocol_type(ProtocolType::Kitty),
            CoverMode::Sixel => picker.set_protocol_type(ProtocolType::Sixel),
            CoverMode::Iterm2 => picker.set_protocol_type(ProtocolType::Iterm2),
            CoverMode::Halfblocks => picker.set_protocol_type(ProtocolType::Halfblocks),
            CoverMode::Ascii | CoverMode::Off => unreachable!(),
        }
        self.protocol = Some(picker.new_resize_protocol(img.clone()));
    }

    /// Clears the current cover art.
    pub fn clear(&mut self) {
        self.image = None;
        self.protocol = None;
        self.cached_track_id = 0;
    }

    /// Returns true if a decoded cover image is currently loaded.
    #[must_use]
    pub const fn has_cover(&self) -> bool {
        self.image.is_some()
    }

    /// Renders the cover art into `area`, using ASCII art or protocol rendering.
    pub fn render(&mut self, frame: &mut Frame<'_>, area: Rect, mode: CoverMode, theme: Theme) {
        if area.width < 4 || area.height < 2 || mode == CoverMode::Off {
            return;
        }
        if mode == CoverMode::Ascii {
            if let Some(img) = self.image.as_ref() {
                render_ascii(frame, area, img, theme);
            }
            return;
        }
        if let Some(proto) = self.protocol.as_mut() {
            let widget = StatefulImage::default();
            frame.render_stateful_widget(widget, area, proto);
        }
    }
}

fn render_ascii(frame: &mut Frame<'_>, area: Rect, img: &DynamicImage, theme: Theme) {
    let area_w = u32::from(area.width);
    let area_h = u32::from(area.height);
    // Terminal cells are roughly 1:2 width:height, so double the width for square aspect.
    let target_w = area_w.min(area_h.saturating_mul(2)).max(1);
    let target_h = (target_w / 2).max(1).min(area_h);
    let resized = img.resize_exact(target_w, target_h, FilterType::Triangle);

    let mut lines = Vec::with_capacity(target_h as usize);
    let use_color = !matches!(theme.support, crate::theme::ColorSupport::Mono);

    for py in 0..target_h {
        let mut spans = Vec::with_capacity(target_w as usize);
        for px in 0..target_w {
            let pixel = resized.get_pixel(px, py);
            let [red, green, blue, _] = pixel.0;
            let luma = (u16::from(red) * 30 + u16::from(green) * 59 + u16::from(blue) * 11) / 100;
            let idx = (usize::from(luma) * (ASCII_RAMP.len() - 1)) / 255;
            let ch = char::from(ASCII_RAMP[idx]);
            if use_color {
                spans.push(Span::styled(
                    ch.to_string(),
                    ratatui::style::Style::new().fg(Color::Rgb(red, green, blue)),
                ));
            } else {
                spans.push(Span::raw(ch.to_string()));
            }
        }
        lines.push(Line::from(spans));
    }

    frame.render_widget(Paragraph::new(lines), area);
}
