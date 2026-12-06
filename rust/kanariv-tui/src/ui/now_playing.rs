//! Now Playing tab: Cover Art (or big-font logo), track metadata, Up Next queue, and visualizer.

use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::style::Modifier;
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, List, ListItem, ListState, Paragraph, Wrap};
use ratatui::Frame;

use crate::app::{AppState, PaneId};
use crate::config::CoverMode;
use crate::ports::cover::CoverRenderer;
use crate::theme::Theme;
use crate::ui::{format_duration, logo, visualizer};

/// Renders the Now Playing tab responsively.
pub fn render(
    frame: &mut Frame<'_>,
    area: Rect,
    state: &AppState,
    cover: &mut CoverRenderer,
    theme: Theme,
    hitboxes: &mut Vec<(PaneId, Rect)>,
) -> u16 {
    if state.visualizer_maximized && state.tui_config.visualizer_enabled {
        visualizer::render(frame, area, state, theme);
        return visualizer::bar_count_for_width(area.width);
    }

    if area.width < 72 {
        // Narrow terminal: focus on queue or cover/metadata without cramping.
        return render_right_column(frame, area, state, theme);
    }

    // Size left column using the terminal's actual cell pixel ratio (font_size)
    // so the cover box is square in pixels while leaving room for Up Next below.
    let min_queue_rows = (area.height / 4).clamp(6, 14);
    let raw_art_rows = area.height.saturating_sub(min_queue_rows).max(6);
    let (fw, fh) = cover.font_size();
    let fw = u32::from(fw.max(1));
    let fh = u32::from(fh.max(1));
    let inner_rows = u32::from(raw_art_rows.saturating_sub(2).max(1));
    let square_cols = u16::try_from((inner_rows * fh) / fw + 2).unwrap_or(40);
    let left_w = square_cols.clamp(24, (area.width * 48) / 100);
    let max_art_rows =
        u16::try_from((u32::from(left_w.saturating_sub(2).max(1)) * fw) / fh + 2).unwrap_or(24);
    let art_height = raw_art_rows.min(max_art_rows).max(6);

    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Length(left_w), Constraint::Min(30)])
        .split(area);

    render_left_column(frame, cols[0], art_height, state, cover, theme, hitboxes);
    render_right_column(frame, cols[1], state, theme)
}

fn render_left_column(
    frame: &mut Frame<'_>,
    area: Rect,
    art_height: u16,
    state: &AppState,
    cover: &mut CoverRenderer,
    theme: Theme,
    hitboxes: &mut Vec<(PaneId, Rect)>,
) {
    let show_cover = state.tui_config.cover_mode != CoverMode::Off && cover.has_cover();

    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(art_height), Constraint::Min(5)])
        .split(area);

    let art_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(false))
        .title(Span::styled(" Cover ", theme.muted()));
    let art_inner = art_block.inner(rows[0]);
    frame.render_widget(art_block, rows[0]);

    if show_cover && !state.resize_settling {
        cover.render(frame, art_inner, state.tui_config.cover_mode, theme);
    } else if show_cover {
        frame.render_widget(
            Paragraph::new(Span::styled("Resizing...", theme.muted())),
            art_inner,
        );
    } else {
        logo::render_full(frame, art_inner, theme, Some("local · gapless · headless"));
    }

    hitboxes.push((PaneId::Queue, rows[1]));
    render_queue(frame, rows[1], state, theme);
}

fn render_right_column(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) -> u16 {
    let show_vis = state.tui_config.visualizer_enabled && area.height >= 14;
    if !show_vis {
        render_track_info(frame, area, state, theme);
        return 32;
    }

    let info_height = if area.height >= 20 { 10 } else { 8 };
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(info_height), Constraint::Min(5)])
        .split(area);

    render_track_info(frame, rows[0], state, theme);
    visualizer::render(frame, rows[1], state, theme);
    visualizer::bar_count_for_width(rows[1].width)
}

fn render_track_info(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(false))
        .title(Span::styled(" Track Info ", theme.muted()));
    let inner = block.inner(area);
    frame.render_widget(block, area);

    let current = state
        .queue
        .iter()
        .find(|t| state.status.track_id > 0 && t.id == state.status.track_id);

    let title = if state.status.title.is_empty() {
        "No track loaded"
    } else {
        state.status.title.as_str()
    };
    let artist = if state.status.artist.is_empty() {
        "—"
    } else {
        state.status.artist.as_str()
    };
    let album = current.map_or("—", |t| {
        if t.album.is_empty() {
            "—"
        } else {
            t.album.as_str()
        }
    });
    let year_suffix = current
        .filter(|t| t.year > 0)
        .map_or_else(String::new, |t| format!(" ({})", t.year));
    let genre = current.map_or("—", |t| {
        if t.genre.is_empty() {
            "—"
        } else {
            t.genre.as_str()
        }
    });
    let track_disc = current.map_or_else(
        || "—".to_string(),
        |t| match (t.track_num > 0, t.disc_num > 0) {
            (true, true) => format!("Track {} · Disc {}", t.track_num, t.disc_num),
            (true, false) => format!("Track {}", t.track_num),
            (false, true) => format!("Disc {}", t.disc_num),
            (false, false) => "—".to_string(),
        },
    );
    let format_str = current.map_or_else(|| "—".to_string(), format_audio_info);
    let rep_label = match state.status.repeat {
        kanariv_ipc::RepeatMode::Off | kanariv_ipc::RepeatMode::Unknown => "off",
        kanariv_ipc::RepeatMode::All => "all",
        kanariv_ipc::RepeatMode::One => "one",
    };
    let queue_pos = if state.status.q_size > 0 {
        format!(
            "{}/{} · Shuf:{} · Rep:{}",
            state.status.q_idx + 1,
            state.status.q_size,
            if state.status.shuffle { "on" } else { "off" },
            rep_label,
        )
    } else {
        "Queue empty".to_string()
    };
    let path = if state.status.path.is_empty() {
        "—"
    } else {
        state.status.path.as_str()
    };

    let field = |label: &'static str, value: String, val_style: ratatui::style::Style| {
        Line::from(vec![
            Span::styled(format!("{label:<8} "), theme.muted()),
            Span::styled(value, val_style),
        ])
    };

    let lines = vec![
        field("Title:", title.to_string(), theme.accent()),
        field("Artist:", artist.to_string(), theme.text()),
        field("Album:", format!("{album}{year_suffix}"), theme.text()),
        field("Genre:", format!("{genre}  [{track_disc}]"), theme.muted()),
        field("Audio:", format_str, theme.muted()),
        field("Queue:", queue_pos, theme.muted()),
        field("File:", path.to_string(), theme.muted()),
    ];
    frame.render_widget(Paragraph::new(lines).wrap(Wrap { trim: true }), inner);
}

fn format_audio_info(t: &kanariv_ipc::Track) -> String {
    let mut parts = Vec::new();
    if t.sample_rate > 0 {
        parts.push(format!("{:.1} kHz", f64::from(t.sample_rate) / 1000.0));
    }
    if t.channels > 0 {
        parts.push(format!("{} ch", t.channels));
    }
    if t.bitrate > 0 {
        parts.push(format!("{} kbps", t.bitrate));
    }
    if parts.is_empty() {
        "—".to_string()
    } else {
        parts.join(" · ")
    }
}

fn render_queue(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let focused = state.focused_pane == PaneId::Queue;
    let title = format!(" Up Next ({}) ", state.queue.len());
    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(focused))
        .title(Span::styled(
            title,
            if focused {
                theme.accent()
            } else {
                theme.muted()
            },
        ));
    let inner = block.inner(area);
    frame.render_widget(block, area);

    if state.queue.is_empty() {
        let empty = Paragraph::new(vec![
            Line::default(),
            Line::from(Span::styled(
                "Queue is empty. Press [2] Library to browse and add tracks.",
                theme.muted(),
            )),
        ]);
        frame.render_widget(empty, inner);
        return;
    }

    let items: Vec<ListItem<'_>> = state
        .queue
        .iter()
        .enumerate()
        .map(|(idx, track)| {
            let is_playing = state.queue_cursor == Some(idx)
                || (state.status.track_id > 0 && track.id == state.status.track_id);
            let marker = if is_playing { "▶ " } else { "  " };
            let title = if track.title.is_empty() {
                track.path.as_str()
            } else {
                track.title.as_str()
            };
            let artist = if track.artist.is_empty() {
                "Unknown Artist"
            } else {
                track.artist.as_str()
            };
            let dur = format_duration(track.duration);
            let style = if is_playing {
                theme.text().add_modifier(Modifier::BOLD)
            } else {
                theme.text()
            };
            ListItem::new(Line::from(vec![
                Span::styled(
                    marker,
                    if is_playing {
                        theme.accent()
                    } else {
                        theme.muted()
                    },
                ),
                Span::styled(format!("{title} — {artist}"), style),
                Span::styled(format!("  [{dur}]"), theme.muted()),
            ]))
        })
        .collect();

    let mut list_state = ListState::default().with_selected(Some(state.queue_selected));
    let list = List::new(items).highlight_style(theme.selection());
    frame.render_stateful_widget(list, inner, &mut list_state);
}
