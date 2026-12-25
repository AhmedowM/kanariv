//! Cover art decoding, terminal image protocol detection, async encoding, and cached ASCII fallback.

use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::Arc;
use std::thread::JoinHandle;

use image::imageops::FilterType;
use image::{DynamicImage, GenericImageView};
use ratatui::buffer::CellDiffOption;
use ratatui::layout::{Rect, Size};
use ratatui::style::Color;
use ratatui::text::{Line, Span};
use ratatui::widgets::Paragraph;
use ratatui::Frame;
use ratatui_image::picker::{Picker, ProtocolType};
use ratatui_image::protocol::StatefulProtocol;
use ratatui_image::{Resize, ResizeEncodeRender, StatefulImage};

use crate::config::CoverMode;
use crate::theme::Theme;

const ASCII_RAMP: &[u8] = b" .:-=+*#%@";

struct AsciiCache {
    track_id: i64,
    width: u16,
    height: u16,
    use_color: bool,
    lines: Vec<Line<'static>>,
}

type EncodeJob = (u64, StatefulProtocol, Resize, Size);

struct EncodeWorker {
    tx: Sender<EncodeJob>,
    rx: Receiver<(u64, StatefulProtocol)>,
    _handle: JoinHandle<()>,
}

impl EncodeWorker {
    fn spawn() -> Self {
        let (tx, job_rx) = mpsc::channel::<EncodeJob>();
        let (done_tx, rx) = mpsc::channel::<(u64, StatefulProtocol)>();
        let handle = std::thread::Builder::new()
            .name("kanariv-tui-cover".to_string())
            .spawn(move || {
                while let Ok(mut job) = job_rx.recv() {
                    // Coalesce queued resize/track-switch jobs so stale encodes are skipped.
                    while let Ok(newer) = job_rx.try_recv() {
                        job = newer;
                    }
                    let (gen, mut proto, resize, size) = job;
                    proto.resize_encode(&resize, size);
                    if done_tx.send((gen, proto)).is_err() {
                        break;
                    }
                }
            })
            .expect("spawn cover encode thread");
        Self {
            tx,
            rx,
            _handle: handle,
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
struct PaintedCover {
    track_id: i64,
    mode: CoverMode,
    target: Rect,
    proto_gen: u64,
    use_color: bool,
}

/// Holds the terminal image protocol picker, cached ASCII lines, and async protocol encoder.
pub struct CoverRenderer {
    picker: Picker,
    image: Option<Arc<DynamicImage>>,
    protocol: Option<StatefulProtocol>,
    cached_track_id: i64,
    ascii_cache: Option<AsciiCache>,
    worker: Option<EncodeWorker>,
    proto_gen: u64,
    last_painted: Option<PaintedCover>,
}

impl CoverRenderer {
    /// Initializes protocol detection from environment hints (avoiding blocking
    /// stdio queries on headless PTYs that do not answer Kitty/DA1 probes).
    #[must_use]
    pub fn detect() -> Self {
        #[allow(deprecated)]
        let mut picker = Picker::from_fontsize((8, 16).into());
        let has_wt = std::env::var_os("WT_SESSION").is_some();
        let has_kitty = std::env::var_os("KITTY_WINDOW_ID").is_some();
        let has_term_prog = std::env::var("TERM_PROGRAM").is_ok_and(|prog| {
            let lower = prog.to_ascii_lowercase();
            lower.contains("iterm")
                || lower.contains("wezterm")
                || lower.contains("ghostty")
                || lower.contains("mintty")
                || lower.contains("vscode")
        });

        if has_kitty || has_wt || has_term_prog {
            picker = Picker::from_query_stdio().unwrap_or_else(|_| {
                #[allow(deprecated)]
                let mut fallback = Picker::from_fontsize((8, 16).into());
                if has_kitty {
                    fallback.set_protocol_type(ProtocolType::Kitty);
                } else if has_wt {
                    fallback.set_protocol_type(ProtocolType::Sixel);
                }
                fallback
            });
        }
        Self {
            picker,
            image: None,
            protocol: None,
            cached_track_id: 0,
            ascii_cache: None,
            worker: None,
            proto_gen: 0,
            last_painted: None,
        }
    }

    /// Initializes a non-probing renderer for headless/unit tests.
    #[must_use]
    pub fn for_tests() -> Self {
        Self {
            #[allow(deprecated)]
            picker: Picker::from_fontsize((8, 16).into()),
            image: None,
            protocol: None,
            cached_track_id: 0,
            ascii_cache: None,
            worker: None,
            proto_gen: 0,
            last_painted: None,
        }
    }

    /// Returns the detected terminal cell pixel dimensions `(width, height)`.
    #[must_use]
    pub fn font_size(&self) -> (u16, u16) {
        let fs = self.picker.font_size();
        (fs.width, fs.height)
    }

    /// Stores a pre-decoded cover image and prepares the protocol state for `mode`.
    pub fn set_cover(&mut self, track_id: i64, img: Arc<DynamicImage>, mode: CoverMode) {
        self.cached_track_id = track_id;
        self.image = Some(img);
        self.ascii_cache = None;
        self.last_painted = None;
        self.rebuild_protocol(mode);
    }

    /// Rebuilds the protocol state when [`CoverMode`] changes.
    pub fn rebuild_protocol(&mut self, mode: CoverMode) {
        self.proto_gen = self.proto_gen.wrapping_add(1);
        self.last_painted = None;
        let Some(img) = self.image.as_ref() else {
            self.protocol = None;
            return;
        };
        if matches!(mode, CoverMode::Off | CoverMode::Ascii) {
            self.protocol = None;
            return;
        }
        if self.worker.is_none() {
            self.worker = Some(EncodeWorker::spawn());
        }
        let mut picker = self.picker.clone();
        match mode {
            CoverMode::Auto => {}
            CoverMode::Kitty => picker.set_protocol_type(ProtocolType::Kitty),
            CoverMode::Sixel => picker.set_protocol_type(ProtocolType::Sixel),
            CoverMode::Iterm2 => picker.set_protocol_type(ProtocolType::Iterm2),
            CoverMode::Halfblocks => picker.set_protocol_type(ProtocolType::Halfblocks),
            CoverMode::Ascii | CoverMode::Off => unreachable!(),
        }
        self.protocol = Some(picker.new_resize_protocol(img.as_ref().clone()));
    }

    /// Clears the current cover art.
    pub fn clear(&mut self) {
        self.proto_gen = self.proto_gen.wrapping_add(1);
        self.image = None;
        self.protocol = None;
        self.cached_track_id = 0;
        self.ascii_cache = None;
        self.last_painted = None;
    }

    /// Marks the rendered cover dirty so the next frame repaints it.
    pub fn invalidate_paint(&mut self) {
        self.last_painted = None;
    }

    /// Returns true if a decoded cover image is currently loaded.
    #[must_use]
    pub const fn has_cover(&self) -> bool {
        self.image.is_some()
    }

    /// Polls the background cover-encoding worker and installs finished protocol state.
    pub fn poll_encoded(&mut self) -> bool {
        let Some(worker) = self.worker.as_ref() else {
            return false;
        };
        let mut updated = false;
        while let Ok((gen, proto)) = worker.rx.try_recv() {
            if gen == self.proto_gen {
                self.protocol = Some(proto);
                updated = true;
            }
        }
        updated
    }

    /// Renders the cover art into `area`, scaled to fill and centered.
    pub fn render(&mut self, frame: &mut Frame<'_>, area: Rect, mode: CoverMode, theme: Theme) {
        if area.width < 4 || area.height < 2 || mode == CoverMode::Off {
            return;
        }
        let fs = self.picker.font_size();
        let target = centered_image_rect(area, self.image.as_deref(), (fs.width, fs.height));
        if mode == CoverMode::Ascii {
            let Some(img) = self.image.as_ref() else {
                return;
            };
            let use_color = !matches!(theme.support, crate::theme::ColorSupport::Mono);
            let paint_key = PaintedCover {
                track_id: self.cached_track_id,
                mode,
                target,
                proto_gen: self.proto_gen,
                use_color,
            };
            if self.last_painted == Some(paint_key) {
                skip_rect(frame, target);
                return;
            }
            let cache_hit = self.ascii_cache.as_ref().is_some_and(|c| {
                c.track_id == self.cached_track_id
                    && c.width == target.width
                    && c.height == target.height
                    && c.use_color == use_color
            });
            if !cache_hit {
                let lines = build_ascii_lines(target, img.as_ref(), use_color);
                self.ascii_cache = Some(AsciiCache {
                    track_id: self.cached_track_id,
                    width: target.width,
                    height: target.height,
                    use_color,
                    lines,
                });
            }
            if let Some(cache) = self.ascii_cache.as_ref() {
                frame.render_widget(Paragraph::new(cache.lines.clone()), target);
                self.last_painted = Some(paint_key);
            }
            return;
        }

        if self.poll_encoded() {
            self.last_painted = None;
        }
        let resize = Resize::Scale(Some(FilterType::Triangle));
        if let Some(mut proto) = self.protocol.take() {
            if let Some(req_size) = proto.needs_resize(&resize, target.into()) {
                self.last_painted = None;
                if let Some(worker) = self.worker.as_ref() {
                    let _ = worker.tx.send((self.proto_gen, proto, resize, req_size));
                    return;
                }
            }
            let paint_key = PaintedCover {
                track_id: self.cached_track_id,
                mode,
                target,
                proto_gen: self.proto_gen,
                use_color: false,
            };
            if self.last_painted == Some(paint_key) {
                skip_rect(frame, target);
                self.protocol = Some(proto);
                return;
            }
            let widget = StatefulImage::default().resize(resize);
            frame.render_stateful_widget(widget, target, &mut proto);
            self.last_painted = Some(paint_key);
            self.protocol = Some(proto);
        }
    }
}

fn centered_image_rect(area: Rect, image: Option<&DynamicImage>, font_size: (u16, u16)) -> Rect {
    let (img_w, img_h) = image.map_or((1, 1), |img| {
        let (w, h) = img.dimensions();
        (w.max(1), h.max(1))
    });
    let fw = u32::from(font_size.0.max(1));
    let fh = u32::from(font_size.1.max(1));
    let box_px_w = u32::from(area.width) * fw;
    let box_px_h = u32::from(area.height) * fh;

    let (fit_w, fit_h) = if box_px_w * img_h >= box_px_h * img_w {
        let ideal_w = ((box_px_h * img_w) / (img_h * fw)).max(1);
        let w = u16::try_from(ideal_w).unwrap_or(area.width).min(area.width);
        (w, area.height)
    } else {
        let ideal_h = ((box_px_w * img_h) / (img_w * fh)).max(1);
        let h = u16::try_from(ideal_h)
            .unwrap_or(area.height)
            .min(area.height);
        (area.width, h)
    };

    let x = area.x + (area.width.saturating_sub(fit_w)) / 2;
    let y = area.y + (area.height.saturating_sub(fit_h)) / 2;
    Rect::new(x, y, fit_w, fit_h)
}

fn build_ascii_lines(area: Rect, img: &DynamicImage, use_color: bool) -> Vec<Line<'static>> {
    let area_w = u32::from(area.width);
    let area_h = u32::from(area.height);
    // Terminal cells are roughly 1:2 width:height, so double the width for square aspect.
    let target_w = area_w.min(area_h.saturating_mul(2)).max(1);
    let target_h = (target_w / 2).max(1).min(area_h);
    let resized = img.resize_exact(target_w, target_h, FilterType::Triangle);

    let mut lines = Vec::with_capacity(target_h as usize);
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
    lines
}

fn skip_rect(frame: &mut Frame<'_>, target: Rect) {
    let clipped = target.intersection(frame.area());
    let buf = frame.buffer_mut();
    for y in clipped.y..clipped.y.saturating_add(clipped.height) {
        for x in clipped.x..clipped.x.saturating_add(clipped.width) {
            if let Some(cell) = buf.cell_mut((x, y)) {
                cell.set_diff_option(CellDiffOption::Skip);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::theme::{ColorSupport, Theme};
    use ratatui::backend::TestBackend;
    use ratatui::Terminal;

    #[test]
    fn unchanged_cover_skips_redraw_until_invalidated() {
        let mut cover = CoverRenderer::for_tests();
        let img = Arc::new(DynamicImage::new_rgba8(16, 16));
        cover.set_cover(42, img, CoverMode::Ascii);

        let theme = Theme::for_support(ColorSupport::TrueColor);
        let mut terminal = Terminal::new(TestBackend::new(20, 10)).expect("test backend");

        terminal
            .draw(|f| {
                cover.render(f, Rect::new(0, 0, 20, 10), CoverMode::Ascii, theme);
                assert_ne!(f.buffer_mut()[(10, 5)].diff_option, CellDiffOption::Skip);
            })
            .expect("first draw");

        terminal
            .draw(|f| {
                cover.render(f, Rect::new(0, 0, 20, 10), CoverMode::Ascii, theme);
                assert_eq!(f.buffer_mut()[(10, 5)].diff_option, CellDiffOption::Skip);
            })
            .expect("second draw");

        cover.invalidate_paint();
        terminal
            .draw(|f| {
                cover.render(f, Rect::new(0, 0, 20, 10), CoverMode::Ascii, theme);
                assert_ne!(f.buffer_mut()[(10, 5)].diff_option, CellDiffOption::Skip);
            })
            .expect("third draw");
    }
}
