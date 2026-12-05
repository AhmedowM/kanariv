//! Stats & History tab: library summary metrics and recent playback history.

use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, List, ListItem, ListState, Paragraph};
use ratatui::Frame;

use crate::app::{AppState, PaneId};
use crate::theme::Theme;
use crate::ui::format_duration;

/// Renders the Stats & History tab.
pub fn render(
    frame: &mut Frame<'_>,
    area: Rect,
    state: &AppState,
    theme: Theme,
    hitboxes: &mut Vec<(PaneId, Rect)>,
) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(5), Constraint::Min(6)])
        .split(area);

    render_summary(frame, rows[0], state, theme);

    if area.width >= 72 {
        let cols = Layout::default()
            .direction(Direction::Horizontal)
            .constraints([Constraint::Percentage(67), Constraint::Percentage(33)])
            .split(rows[1]);
        render_top_grid(frame, cols[0], state, theme, hitboxes);
        hitboxes.push((PaneId::StatsHistory, cols[1]));
        render_history(frame, cols[1], state, theme);
    } else {
        hitboxes.push((PaneId::StatsHistory, rows[1]));
        render_history(frame, rows[1], state, theme);
    }
}

fn render_summary(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let summary_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(false))
        .title(Span::styled(" Library Overview ", theme.accent()));
    let summary_inner = summary_block.inner(area);
    frame.render_widget(summary_block, area);

    let summary_lines = if let Some(stats) = &state.stats {
        let total_hrs = stats.total_duration_ms as f64 / 3_600_000.0;
        let play_hrs = stats.total_play_time_ms as f64 / 3_600_000.0;
        vec![
            Line::from(vec![
                Span::styled("Tracks: ", theme.muted()),
                Span::styled(stats.tracks.to_string(), theme.accent()),
                Span::styled("   Playlists: ", theme.muted()),
                Span::styled(stats.playlists.to_string(), theme.text()),
                Span::styled("   Queues: ", theme.muted()),
                Span::styled(stats.queues.to_string(), theme.text()),
            ]),
            Line::from(vec![
                Span::styled("Library Duration: ", theme.muted()),
                Span::styled(format!("{total_hrs:.1} h"), theme.text()),
                Span::styled("   Total Play Time: ", theme.muted()),
                Span::styled(format!("{play_hrs:.1} h"), theme.text()),
            ]),
        ]
    } else {
        vec![Line::from(Span::styled(
            "Loading library statistics...",
            theme.muted(),
        ))]
    };
    frame.render_widget(Paragraph::new(summary_lines), summary_inner);
}

fn render_top_grid(
    frame: &mut Frame<'_>,
    area: Rect,
    state: &AppState,
    theme: Theme,
    hitboxes: &mut Vec<(PaneId, Rect)>,
) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Percentage(50), Constraint::Percentage(50)])
        .split(area);
    let top_cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Percentage(50), Constraint::Percentage(50)])
        .split(rows[0]);
    let bot_cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Percentage(50), Constraint::Percentage(50)])
        .split(rows[1]);

    let lib_stats = state.stats.as_ref();
    let tracks_rows: Vec<(String, String)> = lib_stats
        .and_then(|s| s.top_tracks.as_ref())
        .map(|list| {
            list.iter()
                .map(|t| {
                    let title = if t.title.is_empty() {
                        t.path.as_str()
                    } else {
                        t.title.as_str()
                    };
                    let label = if t.artist.is_empty() {
                        title.to_string()
                    } else {
                        format!("{title} — {}", t.artist)
                    };
                    (label, format!("{} plays", t.play_count))
                })
                .collect()
        })
        .unwrap_or_default();

    hitboxes.push((PaneId::StatsTopTracks, top_cols[0]));
    render_top_panel(
        frame,
        top_cols[0],
        " Top Tracks ",
        &tracks_rows,
        state.focused_pane == PaneId::StatsTopTracks,
        state.stats_top_tracks_selected,
        theme,
    );
    hitboxes.push((PaneId::StatsTopArtists, top_cols[1]));
    render_top_panel(
        frame,
        top_cols[1],
        " Top Artists ",
        &entity_rows(lib_stats.and_then(|s| s.top_artists.as_deref())),
        state.focused_pane == PaneId::StatsTopArtists,
        state.stats_top_artists_selected,
        theme,
    );
    hitboxes.push((PaneId::StatsTopAlbums, bot_cols[0]));
    render_top_panel(
        frame,
        bot_cols[0],
        " Top Albums ",
        &entity_rows(lib_stats.and_then(|s| s.top_albums.as_deref())),
        state.focused_pane == PaneId::StatsTopAlbums,
        state.stats_top_albums_selected,
        theme,
    );
    hitboxes.push((PaneId::StatsTopGenres, bot_cols[1]));
    render_top_panel(
        frame,
        bot_cols[1],
        " Top Genres ",
        &entity_rows(lib_stats.and_then(|s| s.top_genres.as_deref())),
        state.focused_pane == PaneId::StatsTopGenres,
        state.stats_top_genres_selected,
        theme,
    );
}

fn entity_rows(entities: Option<&[kanariv_ipc::TopEntity]>) -> Vec<(String, String)> {
    entities
        .unwrap_or(&[])
        .iter()
        .map(|e| {
            let name = if e.name.is_empty() {
                "Unknown".to_string()
            } else {
                e.name.clone()
            };
            (name, format!("{} plays ({})", e.total_plays, e.track_count))
        })
        .collect()
}

fn render_top_panel(
    frame: &mut Frame<'_>,
    area: Rect,
    title: &'static str,
    rows: &[(String, String)],
    focused: bool,
    selected: usize,
    theme: Theme,
) {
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

    if rows.is_empty() {
        frame.render_widget(
            Paragraph::new(Span::styled("No play data yet.", theme.muted())),
            inner,
        );
        return;
    }

    let items: Vec<ListItem<'_>> = rows
        .iter()
        .enumerate()
        .map(|(idx, (name, metric))| {
            ListItem::new(Line::from(vec![
                Span::styled(format!("{}. ", idx + 1), theme.muted()),
                Span::styled(name.as_str(), theme.text()),
                Span::styled(format!("  [{metric}]"), theme.muted()),
            ]))
        })
        .collect();
    if focused {
        let mut ls = ListState::default().with_selected(Some(selected));
        frame.render_stateful_widget(
            List::new(items).highlight_style(theme.selection()),
            inner,
            &mut ls,
        );
    } else {
        frame.render_widget(List::new(items), inner);
    }
}

fn render_history(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let focused = state.focused_pane == PaneId::StatsHistory || state.viewport_width < 72;
    let hist_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(focused))
        .title(Span::styled(
            format!(" Recent History ({}) ", state.history.len()),
            if focused {
                theme.accent()
            } else {
                theme.muted()
            },
        ));
    let hist_inner = hist_block.inner(area);
    frame.render_widget(hist_block, area);

    if state.history.is_empty() {
        frame.render_widget(
            Paragraph::new(Span::styled(
                "No playback history recorded yet.",
                theme.muted(),
            )),
            hist_inner,
        );
    } else {
        let items: Vec<ListItem<'_>> = state
            .history
            .iter()
            .map(|h| {
                let title = if h.title.is_empty() {
                    h.path.as_str()
                } else {
                    h.title.as_str()
                };
                let artist = if h.artist.is_empty() {
                    "Unknown Artist"
                } else {
                    h.artist.as_str()
                };
                let dur = format_duration(h.duration);
                ListItem::new(Line::from(vec![
                    Span::styled(format!("{title} — {artist}"), theme.text()),
                    Span::styled(
                        format!("  [{dur} · {:.0}%]", h.completion_pct.clamp(0.0, 100.0)),
                        theme.muted(),
                    ),
                ]))
            })
            .collect();
        let mut ls = ListState::default().with_selected(Some(state.history_selected));
        frame.render_stateful_widget(
            List::new(items).highlight_style(theme.selection()),
            hist_inner,
            &mut ls,
        );
    }
}
