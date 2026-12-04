//! Library tab: live FTS5 `/` search bar and track browser.

use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, List, ListItem, ListState, Paragraph};
use ratatui::Frame;

use crate::app::AppState;
use crate::theme::Theme;
use crate::ui::format_duration;

/// Renders the Library tab.
pub fn render(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let rows = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(3), Constraint::Min(5)])
        .split(area);

    // Search input bar
    let search_title = if state.search_focused {
        " Search (typing — Esc to finish) "
    } else {
        " Search (press / to filter) "
    };
    let search_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(state.search_focused))
        .title(Span::styled(
            search_title,
            if state.search_focused {
                theme.accent()
            } else {
                theme.muted()
            },
        ));
    let search_text = if state.search_query.is_empty() && !state.search_focused {
        Span::styled(
            "Type to search title, artist, album, or genre...",
            theme.muted(),
        )
    } else if state.search_focused {
        Span::styled(format!("{}▏", state.search_query), theme.text())
    } else {
        Span::styled(state.search_query.as_str(), theme.text())
    };
    frame.render_widget(Paragraph::new(search_text).block(search_block), rows[0]);

    // Track list
    let list_title = format!(" Library ({} tracks) ", state.library_tracks.len());
    let list_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(!state.search_focused))
        .title(Span::styled(list_title, theme.accent()));
    let inner = list_block.inner(rows[1]);
    frame.render_widget(list_block, rows[1]);

    if state.library_tracks.is_empty() {
        let msg = if state.search_query.is_empty() {
            "No tracks in library. Run `kanariv library scan --path <dir>`."
        } else {
            "No matching tracks found."
        };
        frame.render_widget(Paragraph::new(Span::styled(msg, theme.muted())), inner);
        return;
    }

    let items: Vec<ListItem<'_>> = state
        .library_tracks
        .iter()
        .map(|track| {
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
            let album = if track.album.is_empty() {
                ""
            } else {
                track.album.as_str()
            };
            let dur = format_duration(track.duration);
            let meta = if album.is_empty() {
                format!("{artist}  [{dur}]")
            } else {
                format!("{artist} · {album}  [{dur}]")
            };
            ListItem::new(Line::from(vec![
                Span::styled(format!("{title} — "), theme.text()),
                Span::styled(meta, theme.muted()),
            ]))
        })
        .collect();

    let mut list_state = ListState::default().with_selected(Some(state.library_selected));
    let list = List::new(items).highlight_style(theme.selection());
    frame.render_stateful_widget(list, inner, &mut list_state);
}
