//! Playlists tab: master-detail split between playlists and their tracks.

use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, List, ListItem, ListState, Paragraph};
use ratatui::Frame;

use crate::app::{AppState, PaneId};
use crate::theme::Theme;
use crate::ui::format_duration;

/// Renders the Playlists tab.
pub fn render(
    frame: &mut Frame<'_>,
    area: Rect,
    state: &AppState,
    theme: Theme,
    hitboxes: &mut Vec<(PaneId, Rect)>,
) {
    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints(if area.width < 72 {
            [Constraint::Percentage(45), Constraint::Percentage(55)]
        } else {
            [Constraint::Percentage(34), Constraint::Percentage(66)]
        })
        .split(area);

    hitboxes.push((PaneId::Playlists, cols[0]));
    hitboxes.push((PaneId::PlaylistTracks, cols[1]));

    let left_focused = state.focused_pane == PaneId::Playlists;
    let left_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(left_focused))
        .title(Span::styled(
            format!(" Playlists ({}) ", state.playlists.len()),
            if left_focused {
                theme.accent()
            } else {
                theme.muted()
            },
        ));
    let left_inner = left_block.inner(cols[0]);
    frame.render_widget(left_block, cols[0]);

    if state.playlists.is_empty() {
        frame.render_widget(
            Paragraph::new(Span::styled("No playlists yet.", theme.muted())),
            left_inner,
        );
    } else {
        let items: Vec<ListItem<'_>> = state
            .playlists
            .iter()
            .map(|pl| {
                let tag = if pl.kind == 1 { " [smart]" } else { "" };
                ListItem::new(Line::from(vec![
                    Span::styled(pl.name.as_str(), theme.text()),
                    Span::styled(tag, theme.muted()),
                ]))
            })
            .collect();
        let mut ls = ListState::default().with_selected(Some(state.playlist_selected));
        frame.render_stateful_widget(
            List::new(items).highlight_style(theme.selection()),
            left_inner,
            &mut ls,
        );
    }

    let right_focused = state.focused_pane == PaneId::PlaylistTracks;
    let right_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(right_focused))
        .title(Span::styled(
            format!(" Tracks ({}) ", state.playlist_tracks.len()),
            if right_focused {
                theme.accent()
            } else {
                theme.muted()
            },
        ));
    let right_inner = right_block.inner(cols[1]);
    frame.render_widget(right_block, cols[1]);

    if state.playlist_tracks.is_empty() {
        frame.render_widget(
            Paragraph::new(Span::styled(
                "Select a playlist to inspect tracks.",
                theme.muted(),
            )),
            right_inner,
        );
    } else {
        let items: Vec<ListItem<'_>> = state
            .playlist_tracks
            .iter()
            .map(|t| {
                let title = if t.title.is_empty() {
                    t.path.as_str()
                } else {
                    t.title.as_str()
                };
                let artist = if t.artist.is_empty() {
                    "Unknown Artist"
                } else {
                    t.artist.as_str()
                };
                let dur = format_duration(t.duration);
                ListItem::new(Line::from(vec![
                    Span::styled(format!("{title} — {artist}"), theme.text()),
                    Span::styled(format!("  [{dur}]"), theme.muted()),
                ]))
            })
            .collect();
        let mut ls = ListState::default().with_selected(Some(state.playlist_track_selected));
        frame.render_stateful_widget(
            List::new(items).highlight_style(theme.selection()),
            right_inner,
            &mut ls,
        );
    }
}
