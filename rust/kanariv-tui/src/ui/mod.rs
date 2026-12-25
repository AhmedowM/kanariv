//! Top-level responsive UI layout and shared formatting helpers.

pub mod eq;
pub mod help;
pub mod library;
pub mod logo;
pub mod now_playing;
pub mod playlists;
pub mod settings;
pub mod stats;
pub mod visualizer;

use std::time::Instant;

use kanariv_ipc::model::{PlaybackState, RepeatMode};
use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::style::{Color, Style};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, Paragraph};
use ratatui::Frame;

use crate::app::{AppState, Modal, PaneId, Tab};
use crate::ports::cover::CoverRenderer;
use crate::theme::Theme;

/// Layout metadata returned by [`render`].
pub struct RenderInfo {
    pub hitboxes: Vec<(PaneId, Rect)>,
    pub visualizer_bars: u16,
}

/// Renders the complete TUI frame from an immutable [`AppState`] snapshot
/// and returns scrollable pane hitboxes and the active visualizer bar count.
pub fn render(
    frame: &mut Frame<'_>,
    state: &AppState,
    cover: &mut CoverRenderer,
    theme: Theme,
    now: Instant,
) -> RenderInfo {
    let area = frame.area();
    let mut hitboxes = Vec::new();
    let mut visualizer_bars = 32;
    if area.width == 0 || area.height == 0 {
        return RenderInfo {
            hitboxes,
            visualizer_bars,
        };
    }

    let root = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Length(3),
            Constraint::Min(6),
            Constraint::Length(4),
        ])
        .split(area);

    render_header(frame, root[0], state, theme);

    match state.tab {
        Tab::NowPlaying => {
            if state.visualizer_maximized || state.modal != Modal::None || state.resize_settling {
                cover.invalidate_paint();
            }
            visualizer_bars =
                now_playing::render(frame, root[1], state, cover, theme, &mut hitboxes);
        }
        Tab::Library => {
            cover.invalidate_paint();
            library::render(frame, root[1], state, theme, &mut hitboxes);
        }
        Tab::Playlists => {
            cover.invalidate_paint();
            playlists::render(frame, root[1], state, theme, &mut hitboxes);
        }
        Tab::Stats => {
            cover.invalidate_paint();
            stats::render(frame, root[1], state, theme, &mut hitboxes);
        }
        Tab::Settings => {
            cover.invalidate_paint();
            settings::render(frame, root[1], state, theme, &mut hitboxes);
        }
        Tab::Eq => {
            cover.invalidate_paint();
            eq::render(frame, root[1], state, theme);
        }
    }

    render_footer(frame, root[2], state, theme, now);
    help::render_modal(frame, area, state, theme);
    RenderInfo {
        hitboxes,
        visualizer_bars,
    }
}

fn render_header(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let block = Block::default()
        .borders(Borders::BOTTOM)
        .border_style(theme.border(false));
    let inner = block.inner(area);
    frame.render_widget(block, area);

    let mut spans = logo::header_spans(theme);
    spans.push(Span::styled("│ ", theme.muted()));

    let compact_tabs = area.width < 88;
    for (idx, tab) in Tab::ALL.iter().enumerate() {
        let active = state.tab == *tab;
        let name = if compact_tabs {
            match tab {
                Tab::NowPlaying => "Play",
                Tab::Library => "Lib",
                Tab::Playlists => "List",
                Tab::Stats => "Stats",
                Tab::Settings => "Set",
                Tab::Eq => "EQ",
            }
        } else {
            tab.title()
        };
        let label = format!("[{}] {}", idx + 1, name);
        spans.push(Span::styled(
            label,
            if active {
                theme.accent()
            } else {
                theme.muted()
            },
        ));
        spans.push(Span::raw(if compact_tabs { " " } else { "  " }));
    }

    let right_badge = if state.daemon_connected {
        let state_label = match state.status.state {
            PlaybackState::Playing => "▶ Playing",
            PlaybackState::Paused => "⏸ Paused",
            PlaybackState::Stopped | PlaybackState::Ready => "■ Stopped",
            PlaybackState::Error => "! Error",
            PlaybackState::Unknown => "? Unknown",
        };
        Span::styled(
            state_label,
            match state.status.state {
                PlaybackState::Playing => Style::new().fg(theme.playing),
                PlaybackState::Paused => Style::new().fg(theme.paused),
                PlaybackState::Error => Style::new().fg(theme.error),
                _ => theme.muted(),
            },
        )
    } else {
        Span::styled("○ Disconnected", Style::new().fg(theme.warning))
    };

    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Min(20), Constraint::Length(16)])
        .split(inner);

    frame.render_widget(Paragraph::new(Line::from(spans)), cols[0]);
    frame.render_widget(
        Paragraph::new(Line::from(right_badge)).alignment(ratatui::layout::Alignment::Right),
        cols[1],
    );
}

fn render_footer(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme, now: Instant) {
    let block = Block::default()
        .borders(Borders::TOP)
        .border_style(theme.border(false));
    let inner = block.inner(area);
    frame.render_widget(block, area);

    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Length(1),
            Constraint::Length(1),
            Constraint::Length(1),
        ])
        .split(inner);

    let pos = state.interpolated_position(now);
    let dur = state.status.dur.max(0.0);
    let ratio = if dur > 0.0 {
        (pos / dur).clamp(0.0, 1.0)
    } else {
        0.0
    };

    let track_summary = if state.status.title.is_empty() {
        "No track playing".to_string()
    } else if state.status.artist.is_empty() {
        state.status.title.clone()
    } else {
        format!("{} — {}", state.status.title, state.status.artist)
    };

    let vol_pct = (state.status.vol * 100.0).round() as i32;
    let vol_str = if state.status.muted {
        format!("Vol: {vol_pct}% (muted)")
    } else {
        format!("Vol: {vol_pct}%")
    };
    let shuf_str = if state.status.shuffle {
        "Shuf:ON"
    } else {
        "Shuf:off"
    };
    let rep_str = match state.status.repeat {
        RepeatMode::Off | RepeatMode::Unknown => "Rep:off",
        RepeatMode::All => "Rep:all",
        RepeatMode::One => "Rep:one",
    };

    let top_cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Min(20), Constraint::Length(34)])
        .split(rows[0]);

    frame.render_widget(
        Paragraph::new(Span::styled(track_summary, theme.text())),
        top_cols[0],
    );
    frame.render_widget(
        Paragraph::new(Span::styled(
            format!("{vol_str} · {shuf_str} · {rep_str}"),
            theme.muted(),
        ))
        .alignment(ratatui::layout::Alignment::Right),
        top_cols[1],
    );

    let label = format!("{} / {}", format_duration(pos), format_duration(dur));
    let peaks = (state.waveform_track_id == state.status.track_id
        && !state.waveform_peaks.is_empty())
    .then_some(state.waveform_peaks.as_slice());
    render_progress_bar(frame, rows[1], ratio, &label, peaks, theme);

    let hint_line = if let Some((msg, _)) = &state.status_banner {
        Line::from(Span::styled(
            format!("! {msg}  (press ! for log)"),
            Style::new().fg(theme.error),
        ))
    } else {
        Line::from(Span::styled(
            "[1-6] Tabs  ↑/↓:Scroll  Enter:Select  Space:Play/Pause  ?:Help  q:Quit",
            theme.muted(),
        ))
    };
    frame.render_widget(Paragraph::new(hint_line), rows[2]);
}

fn render_progress_bar(
    frame: &mut Frame<'_>,
    area: Rect,
    ratio: f64,
    label: &str,
    peaks: Option<&[u8]>,
    theme: Theme,
) {
    const WAVE_BLOCKS: [char; 8] = ['▁', '▂', '▃', '▄', '▅', '▆', '▇', '█'];
    if area.width == 0 || area.height == 0 {
        return;
    }
    let filled_cols =
        ((ratio.clamp(0.0, 1.0) * f64::from(area.width)).round() as u16).min(area.width);
    let chars: Vec<char> = label.chars().collect();
    let label_len = u16::try_from(chars.len()).unwrap_or(area.width);
    let label_start = area.width.saturating_sub(label_len) / 2;
    let filled_fg = match theme.support {
        crate::theme::ColorSupport::TrueColor => Color::Rgb(16, 16, 16),
        _ => Color::Black,
    };
    let unfilled_fg = theme.text().fg.unwrap_or(Color::White);
    let buf = frame.buffer_mut();

    for col in 0..area.width {
        let x = area.x + col;
        let is_filled = col < filled_cols;
        let ch = if col >= label_start && col < label_start + label_len {
            chars[usize::from(col - label_start)]
        } else if let Some(pk) = peaks {
            let idx = (usize::from(col) * pk.len()) / usize::from(area.width.max(1));
            let level = (usize::from(pk[idx.min(pk.len() - 1)]) * 7) / 255;
            WAVE_BLOCKS[level.min(7)]
        } else {
            ' '
        };
        let cell = &mut buf[(x, area.y)];
        cell.set_char(ch);
        if is_filled {
            cell.set_bg(theme.accent);
            cell.set_fg(filled_fg);
        } else {
            cell.set_bg(Color::Reset);
            cell.set_fg(unfilled_fg);
        }
    }
}

/// Formats seconds as `MM:SS` or `H:MM:SS`.
#[must_use]
pub fn format_duration(seconds: f64) -> String {
    if !seconds.is_finite() || seconds <= 0.0 {
        return "00:00".to_string();
    }
    let total = seconds.round() as u64;
    let hrs = total / 3600;
    let mins = (total % 3600) / 60;
    let secs = total % 60;
    if hrs > 0 {
        format!("{hrs}:{mins:02}:{secs:02}")
    } else {
        format!("{mins:02}:{secs:02}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::TuiConfig;
    use crate::theme::{ColorSupport, Theme};
    use ratatui::backend::TestBackend;
    use ratatui::Terminal;

    fn render_size(width: u16, height: u16, tab: Tab) -> String {
        let now = Instant::now();
        let cfg = TuiConfig::default();
        let mut state = AppState::new(cfg, now);
        state.tab = tab;
        state.daemon_connected = true;
        state.status.title = "Blue in Green".to_string();
        state.status.artist = "Miles Davis".to_string();
        state.status.dur = 337.0;
        state.status.pos = 42.0;

        let mut cover = CoverRenderer::for_tests();
        let theme = Theme::for_support(ColorSupport::TrueColor);
        let backend = TestBackend::new(width, height);
        let mut terminal = Terminal::new(backend).expect("test backend");
        let _ = terminal
            .draw(|f| {
                let _ = render(f, &state, &mut cover, theme, now);
            })
            .expect("draw");
        let buf = terminal.backend().buffer();
        let mut out = String::new();
        for y in 0..buf.area.height {
            for x in 0..buf.area.width {
                out.push_str(buf[(x, y)].symbol());
            }
            out.push('\n');
        }
        out
    }

    #[test]
    fn renders_narrow_standard_and_wide_without_panic() {
        let narrow = render_size(40, 15, Tab::NowPlaying);
        assert!(narrow.contains("kanar"));
        let standard = render_size(80, 24, Tab::NowPlaying);
        assert!(standard.contains("Blue in Green"));
        let wide = render_size(140, 40, Tab::Library);
        assert!(wide.contains("Library"));
    }
}
