//! Stats & History tab: library summary metrics and recent playback history.

use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, List, ListItem, ListState, Paragraph};
use ratatui::Frame;

use crate::app::AppState;
use crate::theme::Theme;
use crate::ui::format_duration;

/// Renders the Stats & History tab.
pub fn render(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(7), Constraint::Min(6)])
        .split(area);

    render_summary(frame, rows[0], state, theme);
    render_history(frame, rows[1], state, theme);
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
        let top_artist = stats
            .top_artists
            .as_ref()
            .and_then(|v| v.first())
            .map_or("—", |a| a.name.as_str());
        let top_album = stats
            .top_albums
            .as_ref()
            .and_then(|v| v.first())
            .map_or("—", |a| a.name.as_str());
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
            Line::from(vec![
                Span::styled("Top Artist: ", theme.muted()),
                Span::styled(top_artist, theme.text()),
                Span::styled("   Top Album: ", theme.muted()),
                Span::styled(top_album, theme.text()),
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

fn render_history(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let hist_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(
            format!(" Recent History ({}) ", state.history.len()),
            theme.accent(),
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
