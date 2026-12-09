//! Library tab: live FTS5 `/` search bar and track browser.

use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, List, ListItem, ListState, Paragraph, Wrap};
use ratatui::Frame;

use crate::app::{AppState, PaneId};
use crate::theme::Theme;
use crate::ui::format_duration;

/// Renders the Library tab.
pub fn render(
    frame: &mut Frame<'_>,
    area: Rect,
    state: &AppState,
    theme: Theme,
    hitboxes: &mut Vec<(PaneId, Rect)>,
) {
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

    if area.width >= 72 {
        let cols = Layout::default()
            .direction(Direction::Horizontal)
            .constraints([Constraint::Percentage(40), Constraint::Percentage(60)])
            .split(rows[1]);
        hitboxes.push((PaneId::LibraryList, cols[0]));
        render_track_list(frame, cols[0], state, theme);
        render_track_details(frame, cols[1], state, theme);
    } else {
        let split = Layout::default()
            .direction(Direction::Vertical)
            .constraints([Constraint::Min(6), Constraint::Length(8)])
            .split(rows[1]);
        hitboxes.push((PaneId::LibraryList, split[0]));
        render_track_list(frame, split[0], state, theme);
        render_track_details(frame, split[1], state, theme);
    }
}

fn render_track_list(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let focused = !state.search_focused && state.focused_pane == PaneId::LibraryList;
    let list_title = format!(" Library ({} tracks) ", state.library_tracks.len());
    let list_block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(focused))
        .title(Span::styled(
            list_title,
            if focused {
                theme.accent()
            } else {
                theme.muted()
            },
        ));
    let inner = list_block.inner(area);
    frame.render_widget(list_block, area);

    if state.library_tracks.is_empty() {
        let msg = if state.search_query.is_empty() {
            "No tracks in library. Press 's' to scan a folder, or run `kanariv library scan --path <dir>`."
        } else {
            "No matching tracks found."
        };
        frame.render_widget(Paragraph::new(Span::styled(msg, theme.muted())), inner);
        return;
    }

    let total = state.library_tracks.len();
    let visible = usize::from(inner.height.max(1));
    let selected = state.library_selected.min(total.saturating_sub(1));
    let start = selected
        .saturating_sub(visible / 2)
        .min(total.saturating_sub(visible));
    let end = (start + visible).min(total);

    let items: Vec<ListItem<'_>> = state.library_tracks[start..end]
        .iter()
        .map(|track| {
            let title = if track.title.is_empty() {
                track.path.as_str()
            } else {
                track.title.as_str()
            };
            ListItem::new(Line::from(Span::styled(title, theme.text())))
        })
        .collect();

    let mut list_state = ListState::default().with_selected(Some(selected - start));
    let list = List::new(items).highlight_style(theme.selection());
    frame.render_stateful_widget(list, inner, &mut list_state);
}

fn render_track_details(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(false))
        .title(Span::styled(" Track Details ", theme.muted()));
    let inner = block.inner(area);
    frame.render_widget(block, area);

    let Some(track) = state.library_tracks.get(state.library_selected) else {
        frame.render_widget(
            Paragraph::new(Span::styled("No track selected.", theme.muted())),
            inner,
        );
        return;
    };

    let title = if track.title.is_empty() {
        "—"
    } else {
        track.title.as_str()
    };
    let artist = if track.artist.is_empty() {
        "Unknown Artist"
    } else {
        track.artist.as_str()
    };
    let album = if track.album.is_empty() {
        "—"
    } else {
        track.album.as_str()
    };
    let album_line = if track.year > 0 {
        format!("{album} ({})", track.year)
    } else {
        album.to_string()
    };
    let genre = if track.genre.is_empty() {
        "—"
    } else {
        track.genre.as_str()
    };
    let track_disc = match (track.track_num > 0, track.disc_num > 0) {
        (true, true) => format!(" · Track {} · Disc {}", track.track_num, track.disc_num),
        (true, false) => format!(" · Track {}", track.track_num),
        (false, true) => format!(" · Disc {}", track.disc_num),
        (false, false) => String::new(),
    };
    let audio = format_audio_summary(track);
    let plays = if track.rating > 0 {
        format!("{} plays · {}★", track.play_count, track.rating)
    } else {
        format!("{} plays", track.play_count)
    };

    let field = |label: &'static str, value: String, style: ratatui::style::Style| {
        Line::from(vec![
            Span::styled(format!("{label:<10} "), theme.muted()),
            Span::styled(value, style),
        ])
    };

    let lines = vec![
        field("Title:", title.to_string(), theme.accent()),
        field("Artist:", artist.to_string(), theme.text()),
        field("Album:", album_line, theme.text()),
        field("Genre:", format!("{genre}{track_disc}"), theme.muted()),
        field("Duration:", format_duration(track.duration), theme.text()),
        field("Audio:", audio, theme.muted()),
        field("Plays:", plays, theme.muted()),
        field("File:", track.path.clone(), theme.muted()),
    ];
    frame.render_widget(Paragraph::new(lines).wrap(Wrap { trim: true }), inner);
}

fn format_audio_summary(t: &kanariv_ipc::Track) -> String {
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
