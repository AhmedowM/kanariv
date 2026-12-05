//! Audio spectrum visualizer widget (bars, mirrored waveform, Braille curve).

use ratatui::layout::Rect;
use ratatui::style::Style;
use ratatui::text::{Line, Span};
use ratatui::widgets::canvas::{Canvas, Line as CanvasLine};
use ratatui::widgets::{Block, Borders, Paragraph};
use ratatui::Frame;

use crate::app::AppState;
use crate::config::VisualizerStyle;
use crate::theme::Theme;

const BAR_GLYPHS: [char; 8] = ['▁', '▂', '▃', '▄', '▅', '▆', '▇', '█'];

/// Renders the visualizer panel into `area`.
pub fn render(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    if area.width < 10 || area.height < 4 {
        return;
    }

    let title = format!(
        " Visualizer [{} · {}] ",
        state.tui_config.visualizer_style.label(),
        state.active_vis_backend
    );
    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(false))
        .title(Span::styled(title, theme.muted()));
    let inner = block.inner(area);
    frame.render_widget(block, area);

    if inner.width < 4 || inner.height < 2 {
        return;
    }

    match state.tui_config.visualizer_style {
        VisualizerStyle::Bars => render_bars(frame, inner, &state.spectrum_bands, theme),
        VisualizerStyle::Mirrored => render_mirrored(frame, inner, &state.spectrum_bands, theme),
        VisualizerStyle::Braille => render_braille(frame, inner, &state.spectrum_bands, theme),
    }
}

fn render_bars(frame: &mut Frame<'_>, area: Rect, bands: &[f32], theme: Theme) {
    let h = usize::from(area.height);
    let w = usize::from(area.width);
    let (bar_w, gap_w) = bar_geometry(w);
    let stride = bar_w + gap_w;
    let num_bars = (w + gap_w) / stride;
    let resampled = resample(bands, num_bars.max(1));

    let mut lines = Vec::with_capacity(h);
    for row in 0..h {
        let row_from_bottom = h - 1 - row;
        let mut spans = Vec::with_capacity(w);
        let style = if row_from_bottom * 3 >= h * 2 {
            Style::new().fg(theme.accent)
        } else {
            Style::new().fg(theme.accent_dim)
        };
        for (idx_bar, &val) in resampled.iter().enumerate() {
            let scaled = val.clamp(0.0, 1.0) * h as f32;
            let cell_fill = (scaled - row_from_bottom as f32).clamp(0.0, 1.0);
            let ch = if cell_fill <= 0.02 {
                ' '
            } else {
                let idx = ((cell_fill * 7.0).round() as usize).min(7);
                BAR_GLYPHS[idx]
            };
            let bar_str: String = std::iter::repeat_n(ch, bar_w).collect();
            spans.push(Span::styled(bar_str, style));
            if idx_bar + 1 < resampled.len() && gap_w > 0 {
                spans.push(Span::raw(" "));
            }
        }
        lines.push(Line::from(spans));
    }
    frame.render_widget(Paragraph::new(lines), area);
}

fn render_mirrored(frame: &mut Frame<'_>, area: Rect, bands: &[f32], theme: Theme) {
    let h = usize::from(area.height);
    let w = usize::from(area.width);
    let (bar_w, gap_w) = bar_geometry(w);
    let stride = bar_w + gap_w;
    let num_bars = (w + gap_w) / stride;
    let resampled = resample(bands, num_bars.max(1));
    let mid = h as f32 / 2.0;

    let mut lines = Vec::with_capacity(h);
    for row in 0..h {
        let dist = ((row as f32 + 0.5) - mid).abs() / mid.max(1.0);
        let style = if dist > 0.6 {
            Style::new().fg(theme.accent)
        } else {
            Style::new().fg(theme.accent_dim)
        };
        let mut spans = Vec::with_capacity(w);
        for (idx_bar, &val) in resampled.iter().enumerate() {
            let amp = val.clamp(0.0, 1.0);
            let ch = if amp >= dist {
                if amp - dist > 0.2 {
                    '█'
                } else {
                    '▒'
                }
            } else {
                ' '
            };
            let bar_str: String = std::iter::repeat_n(ch, bar_w).collect();
            spans.push(Span::styled(bar_str, style));
            if idx_bar + 1 < resampled.len() && gap_w > 0 {
                spans.push(Span::raw(" "));
            }
        }
        lines.push(Line::from(spans));
    }
    frame.render_widget(Paragraph::new(lines), area);
}

const fn bar_geometry(width: usize) -> (usize, usize) {
    if width >= 12 {
        (2, 1)
    } else if width >= 6 {
        (1, 1)
    } else {
        (1, 0)
    }
}

fn render_braille(frame: &mut Frame<'_>, area: Rect, bands: &[f32], theme: Theme) {
    let max_x = bands.len().saturating_sub(1).max(1) as f64;
    let canvas = Canvas::default()
        .marker(ratatui::symbols::Marker::Braille)
        .x_bounds([0.0, max_x])
        .y_bounds([0.0, 1.0])
        .paint(|ctx| {
            for pair in bands.windows(2).enumerate() {
                let (i, w) = pair;
                ctx.draw(&CanvasLine {
                    x1: i as f64,
                    y1: f64::from(w[0].clamp(0.0, 1.0)),
                    x2: (i + 1) as f64,
                    y2: f64::from(w[1].clamp(0.0, 1.0)),
                    color: theme.accent,
                });
            }
        });
    frame.render_widget(canvas, area);
}

fn resample(bands: &[f32], width: usize) -> Vec<f32> {
    if width == 0 {
        return Vec::new();
    }
    if bands.is_empty() {
        return vec![0.0; width];
    }
    (0..width)
        .map(|x| {
            let idx = (x * bands.len()) / width;
            bands[idx.min(bands.len() - 1)]
        })
        .collect()
}
