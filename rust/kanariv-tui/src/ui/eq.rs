//! Equalizer & inline DSP tab (10-band ISO graphic EQ, preamp, limiter, balance, mono, crossfeed).

use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::style::Style;
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, Paragraph};
use ratatui::Frame;

use crate::app::AppState;
use crate::theme::Theme;

const BAND_LABELS: [&str; 10] = [
    "31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k",
];

fn crossfeed_label(preset: i32) -> &'static str {
    match preset {
        1 => "default",
        2 => "cmoy",
        3 => "jmeier",
        _ => "off",
    }
}

/// Renders the `[6] EQ` tab into `area`.
pub fn render(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(
            " Equalizer & DSP [←/→:select  ↑/↓:adjust  p:presets  0:reset] ",
            theme.accent(),
        ));
    let inner = block.inner(area);
    frame.render_widget(block, area);
    if inner.width < 20 || inner.height < 8 {
        return;
    }

    let chunks = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Min(6), Constraint::Length(5)])
        .split(inner);

    render_bands(frame, chunks[0], state, theme);
    render_controls(frame, chunks[1], state, theme);
}

fn render_bands(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let d = &state.dsp;
    let buf = frame.buffer_mut();
    let cols = area.width as usize;
    let band_w = (cols / 10).max(4);
    let label_rows = 2u16; // dB value + frequency
    if area.height <= label_rows + 2 {
        return;
    }
    let slider_h = (area.height - label_rows) as usize;
    let mid_row = slider_h / 2;

    for (i, &freq) in BAND_LABELS.iter().enumerate() {
        let x0 = area.x + (i * band_w) as u16;
        if x0 + 3 >= area.x + area.width {
            break;
        }
        let selected = state.eq_selected == i;
        let gain = d.gains_db[i].clamp(-24.0, 24.0);
        let norm = (gain / 24.0) as f32; // -1..+1
        let target_row =
            ((1.0 - norm) * 0.5 * (slider_h.saturating_sub(1)) as f32).round() as usize;

        let cx = x0 + (band_w as u16) / 2;
        for r in 0..slider_h {
            let y = area.y + r as u16;
            let in_fill = (target_row <= mid_row && r >= target_row && r <= mid_row)
                || (target_row > mid_row && r >= mid_row && r <= target_row);
            let ch = if r == target_row {
                '●'
            } else if in_fill {
                '█'
            } else if r == mid_row {
                '─'
            } else {
                '│'
            };
            let st = if selected && (r == target_row || in_fill) {
                Style::default().fg(theme.accent)
            } else if in_fill {
                if d.eq_enabled {
                    theme.text()
                } else {
                    theme.muted()
                }
            } else {
                theme.muted()
            };
            buf[(cx, y)].set_char(ch).set_style(st);
        }

        let db_str = format!("{gain:+.0}");
        let st_lbl = if selected {
            Style::default().fg(theme.accent)
        } else {
            theme.muted()
        };
        buf.set_stringn(x0, area.y + slider_h as u16, &db_str, band_w.min(6), st_lbl);
        buf.set_stringn(
            x0,
            area.y + slider_h as u16 + 1,
            freq,
            band_w.min(6),
            st_lbl,
        );
    }
}

fn render_controls(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let d = &state.dsp;
    let items: [(&str, String); 8] = [
        (
            "EQ",
            if d.eq_enabled {
                "ON".to_string()
            } else {
                "OFF".to_string()
            },
        ),
        ("Preamp", format!("{:+.1} dB", d.preamp_db)),
        (
            "Limiter",
            if d.limiter_enabled {
                "ON".to_string()
            } else {
                "OFF".to_string()
            },
        ),
        ("Balance", format!("{:+.2}", d.balance)),
        (
            "Mono",
            if d.mono {
                "ON".to_string()
            } else {
                "OFF".to_string()
            },
        ),
        ("Crossfeed", crossfeed_label(d.crossfeed_preset).to_string()),
        ("Speed", format!("{:.2}x", d.speed)),
        (
            "Param",
            format!(
                "{}({})",
                if d.parametric_enabled { "ON" } else { "OFF" },
                d.parametric_bands.len()
            ),
        ),
    ];

    let mut spans = Vec::with_capacity(items.len() * 3);
    for (idx, (label, val)) in items.iter().enumerate() {
        let selected = state.eq_selected == 10 + idx;
        let text = format!(" {label}: {val} ");
        let st = if selected {
            Style::default()
                .fg(theme.selection_fg)
                .bg(theme.selection_bg)
        } else {
            theme.text()
        };
        spans.push(Span::styled(text, st));
        spans.push(Span::raw(" "));
    }

    let block = Block::default()
        .borders(Borders::TOP)
        .border_style(theme.border(false));
    let p = Paragraph::new(vec![Line::from(""), Line::from(spans)]).block(block);
    frame.render_widget(p, area);
}
