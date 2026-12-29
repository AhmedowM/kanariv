//! Audio spectrum visualizer widget (bars, mirrored waveform, Braille curve).

use ratatui::layout::Rect;
use ratatui::style::Style;
use ratatui::text::Span;
use ratatui::widgets::canvas::{Canvas, Line as CanvasLine};
use ratatui::widgets::{Block, Borders};
use ratatui::Frame;

use crate::app::AppState;
use crate::config::VisualizerStyle;
use crate::theme::Theme;

const BAR_GLYPHS: [char; 8] = ['▁', '▂', '▃', '▄', '▅', '▆', '▇', '█'];

/// Returns the exact number of visualizer bars that fit inside `area_width`.
#[must_use]
pub const fn bar_count_for_width(area_width: u16) -> u16 {
    let inner_w = area_width.saturating_sub(2) as usize;
    if inner_w < 4 {
        return 32;
    }
    let (bar_w, gap_w) = bar_geometry(inner_w);
    let stride = bar_w + gap_w;
    let count = (inner_w + gap_w) / stride;
    if count < 1 {
        1
    } else if count > 128 {
        128
    } else {
        count as u16
    }
}

/// Renders the visualizer panel into `area`.
pub fn render(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    if area.width < 10 || area.height < 4 {
        return;
    }

    let title = if state.visualizer_maximized {
        " Visualizer [f/Esc: exit] "
    } else {
        " Visualizer "
    };

    let border_style = if state.vis_bass_punch > 0.35 && !state.tui_config.reduced_motion {
        Style::new().fg(theme.accent)
    } else {
        theme.border(false)
    };
    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(border_style)
        .title(Span::styled(title, theme.muted()));
    let inner = block.inner(area);
    frame.render_widget(block, area);

    if inner.width < 4 || inner.height < 2 {
        return;
    }

    let (vis_area, meter_area) = if inner.height >= 4 {
        (
            Rect {
                height: inner.height - 1,
                ..inner
            },
            Some(Rect {
                y: inner.y + inner.height - 1,
                height: 1,
                ..inner
            }),
        )
    } else {
        (inner, None)
    };

    match state.tui_config.visualizer_style {
        VisualizerStyle::Bars => render_bars(frame, vis_area, &state.spectrum_bands, theme),
        VisualizerStyle::Mirrored => render_mirrored(frame, vis_area, &state.spectrum_bands, theme),
        VisualizerStyle::Braille => render_braille(frame, vis_area, &state.spectrum_bands, theme),
    }

    if let Some(meters) = meter_area {
        render_reactivity_strip(frame, meters, state, theme);
    }
}

fn render_reactivity_strip(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let meter = |val: f32| -> String {
        const CELLS: usize = 6;
        let filled = ((val.clamp(0.0, 1.0) * CELLS as f32).round() as usize).min(CELLS);
        let mut s = String::with_capacity(CELLS * 3);
        for i in 0..CELLS {
            s.push(if i < filled { '▮' } else { '▯' });
        }
        s
    };
    let preset = state.active_vis_reactivity;
    let line = format!(
        "BASS {}  MID {}  HIGH {}  ENG {}  [{}|{}]",
        meter(state.vis_bass_punch),
        meter(state.vis_mid_punch),
        meter(state.vis_high_energy),
        meter(state.vis_overall_energy),
        state.active_vis_backend,
        preset,
    );
    let max_w = usize::from(area.width);
    let clipped: String = line.chars().take(max_w).collect();
    let style = if state.vis_bass_punch > 0.45 && !state.tui_config.reduced_motion {
        Style::new().fg(theme.accent)
    } else {
        theme.muted()
    };
    let buf = frame.buffer_mut();
    for (i, ch) in clipped.chars().enumerate() {
        if let Some(cell) = buf.cell_mut((area.x + i as u16, area.y)) {
            cell.set_char(ch).set_style(style);
        }
    }
}

fn paint_bar_cells(
    frame: &mut Frame<'_>,
    area: Rect,
    row: usize,
    resampled: &[f32],
    (bar_w, stride): (usize, usize),
    style: Style,
    mut glyph_for: impl FnMut(f32) -> char,
) {
    let buf = frame.buffer_mut();
    let y = area.y + row as u16;
    for (idx_bar, &val) in resampled.iter().enumerate() {
        let ch = glyph_for(val);
        if ch == ' ' {
            continue;
        }
        let x_start = idx_bar * stride;
        for dx in 0..bar_w {
            let x = x_start + dx;
            if x >= usize::from(area.width) {
                break;
            }
            if let Some(cell) = buf.cell_mut((area.x + x as u16, y)) {
                cell.set_char(ch).set_style(style);
            }
        }
    }
}

fn render_bars(frame: &mut Frame<'_>, area: Rect, bands: &[f32], theme: Theme) {
    let h = usize::from(area.height);
    let w = usize::from(area.width);
    let (bar_w, gap_w) = bar_geometry(w);
    let stride = bar_w + gap_w;
    let num_bars = (w + gap_w) / stride;
    let resampled = resample(bands, num_bars.max(1));

    for row in 0..h {
        let row_from_bottom = h - 1 - row;
        let style = if row_from_bottom * 3 >= h * 2 {
            Style::new().fg(theme.accent)
        } else {
            Style::new().fg(theme.accent_dim)
        };
        paint_bar_cells(
            frame,
            area,
            row,
            &resampled,
            (bar_w, stride),
            style,
            |val| {
                let scaled = val.clamp(0.0, 1.0) * h as f32;
                let cell_fill = (scaled - row_from_bottom as f32).clamp(0.0, 1.0);
                if cell_fill <= 0.02 {
                    ' '
                } else {
                    let idx = ((cell_fill * 7.0).round() as usize).min(7);
                    BAR_GLYPHS[idx]
                }
            },
        );
    }
}

fn render_mirrored(frame: &mut Frame<'_>, area: Rect, bands: &[f32], theme: Theme) {
    let h = usize::from(area.height);
    let w = usize::from(area.width);
    let (bar_w, gap_w) = bar_geometry(w);
    let stride = bar_w + gap_w;
    let num_bars = (w + gap_w) / stride;
    let resampled = resample(bands, num_bars.max(1));
    let mid = h as f32 / 2.0;

    for row in 0..h {
        let dist = ((row as f32 + 0.5) - mid).abs() / mid.max(1.0);
        let style = if dist > 0.6 {
            Style::new().fg(theme.accent)
        } else {
            Style::new().fg(theme.accent_dim)
        };
        paint_bar_cells(
            frame,
            area,
            row,
            &resampled,
            (bar_w, stride),
            style,
            |val| {
                let amp = val.clamp(0.0, 1.0);
                if amp >= dist {
                    if amp - dist > 0.2 {
                        '█'
                    } else {
                        '▒'
                    }
                } else {
                    ' '
                }
            },
        );
    }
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
    if bands.len() == width {
        return bands.to_vec();
    }
    if bands.len() == 1 {
        return vec![bands[0]; width];
    }
    (0..width)
        .map(|x| {
            let pos = (x as f32) * ((bands.len() - 1) as f32) / ((width - 1).max(1) as f32);
            let lo = (pos.floor() as usize).min(bands.len() - 1);
            let hi = (lo + 1).min(bands.len() - 1);
            let frac = pos - lo as f32;
            bands[lo] + (bands[hi] - bands[lo]) * frac
        })
        .collect()
}
