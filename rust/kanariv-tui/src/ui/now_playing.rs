//! Now Playing tab: Cover Art (or big-font logo), track metadata, Up Next queue, and visualizer.

use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::style::Modifier;
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, List, ListItem, ListState, Paragraph, Wrap};
use ratatui::Frame;

use crate::app::{AppState, FocusPane};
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
) {
    if area.width < 72 {
        // Narrow terminal: focus on queue or cover/metadata without cramping.
        render_right_column(frame, area, state, theme);
        return;
    }

    // Size left column to match the square cover aspect ratio (2 cols per row + 2 border cols)
    // so there is no awkward horizontal gap beside the cover art.
    let art_rows = if area.height >= 16 {
        area.height.saturating_sub(7)
    } else {
        area.height / 2
    };
    let left_w =
        (art_rows.saturating_sub(2).saturating_mul(2) + 2).clamp(24, (area.width * 45) / 100);

    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Length(left_w), Constraint::Min(30)])
        .split(area);

    render_left_column(frame, cols[0], state, cover, theme);
    render_right_column(frame, cols[1], state, theme);
}

fn render_left_column(
    frame: &mut Frame<'_>,
    area: Rect,
    state: &AppState,
    cover: &mut CoverRenderer,
    theme: Theme,
) {
    let show_cover = state.tui_config.cover_mode != CoverMode::Off && cover.has_cover();
    let art_height = if area.height >= 16 {
        area.height.saturating_sub(7)
    } else {
        area.height / 2
    };

    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(art_height), Constraint::Min(5)])
        .split(area);

    let art_title = format!(" Cover [{}] ", state.tui_config.cover_mode.label());
    let art_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(false))
        .title(Span::styled(art_title, theme.muted()));
    let art_inner = art_block.inner(rows[0]);
    frame.render_widget(art_block, rows[0]);

    if show_cover {
        cover.render(frame, art_inner, state.tui_config.cover_mode, theme);
    } else {
        logo::render_full(frame, art_inner, theme, Some("local · gapless · headless"));
    }

    // Track metadata box
    let meta_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(false))
        .title(Span::styled(" Track ", theme.muted()));
    let meta_inner = meta_block.inner(rows[1]);
    frame.render_widget(meta_block, rows[1]);

    let title = if state.status.title.is_empty() {
        "No track loaded".to_string()
    } else {
        state.status.title.clone()
    };
    let artist = if state.status.artist.is_empty() {
        "—".to_string()
    } else {
        state.status.artist.clone()
    };
    let queue_pos = if state.status.q_size > 0 {
        format!("Queue {}/{}", state.status.q_idx + 1, state.status.q_size)
    } else {
        "Queue empty".to_string()
    };

    let lines = vec![
        Line::from(Span::styled(title, theme.accent())),
        Line::from(Span::styled(artist, theme.text())),
        Line::from(Span::styled(queue_pos, theme.muted())),
    ];
    frame.render_widget(Paragraph::new(lines).wrap(Wrap { trim: true }), meta_inner);
}

fn render_right_column(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let show_vis = state.tui_config.visualizer_enabled && area.height >= 14;
    let vis_height = if show_vis {
        (area.height / 3).clamp(5, 10)
    } else {
        0
    };

    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints(if show_vis {
            vec![Constraint::Min(6), Constraint::Length(vis_height)]
        } else {
            vec![Constraint::Min(6)]
        })
        .split(area);

    render_queue(frame, rows[0], state, theme);
    if show_vis {
        visualizer::render(frame, rows[1], state, theme);
    }
}

fn render_queue(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let focused = state.focus == FocusPane::Primary;
    let title = format!(" Up Next ({}) · [u] Switch Queue ", state.queue.len());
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
