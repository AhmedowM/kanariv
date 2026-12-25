//! Modal overlays: Help/About (with big-font logo), Quit confirmation, and Error log.

use ratatui::layout::{Alignment, Constraint, Direction, Layout, Rect};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, Clear, List, ListItem, ListState, Paragraph, Wrap};
use ratatui::Frame;

use crate::app::{AppState, Modal};
use crate::theme::Theme;
use crate::ui::logo;

/// Renders the active modal overlay, if any.
pub fn render_modal(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    match state.modal {
        Modal::None => {}
        Modal::Help => render_help(frame, area, state, theme),
        Modal::ConfirmQuitDaemon => render_confirm_quit(frame, area, theme),
        Modal::ErrorLog => render_error_log(frame, area, state, theme),
        Modal::SwitchQueue => render_switch_queue(frame, area, state, theme),
        Modal::ScanLibrary => render_scan_library(frame, area, state, theme),
        Modal::Lyrics => render_lyrics(frame, area, state, theme),
        Modal::Bookmarks => render_bookmarks(frame, area, state, theme),
        Modal::EqPresets => render_eq_presets(frame, area, state, theme),
    }
}

fn render_help(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let popup = fixed_or_pct_rect(area, 82, 29, 78, 92);
    frame.render_widget(Clear, popup);

    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(
            " kanariv TUI — Help & Shortcuts (Esc to close) ",
            theme.accent(),
        ));
    let inner = block.inner(popup);
    frame.render_widget(block, popup);

    let chunks = Layout::default()
        .direction(Direction::Vertical)
        .constraints([Constraint::Length(8), Constraint::Min(6)])
        .split(inner);

    let subtitle = format!(
        "v{} · headless local audio · C++23 & Rust",
        state.build_info.short
    );
    logo::render_full(frame, chunks[0], theme, Some(&subtitle));

    let help_lines = vec![
        Line::from(Span::styled("Navigation", theme.accent())),
        Line::from(
            "  1..5           Switch tabs (Now Playing / Library / Playlists / Stats / Settings)",
        ),
        Line::from("  Up / Down      Move selection (PgUp/PgDn, Home/End)"),
        Line::from("  Tab / Enter    Switch pane focus / Play or load selected item"),
        Line::from("  /              Search library (FTS5); Esc finishes typing"),
        Line::from("  s              Scan directory (Library tab) / Toggle shuffle"),
        Line::from("  u / l / b      Switch queue / Lyrics / Bookmarks (Now Playing)"),
        Line::from("  Shift+Up/Down  Reorder queue or playlist track"),
        Line::from("  a / Del / C    Enqueue / Remove selected / Clear queue"),
        Line::from("  A / Alt+0..5   Analyze ReplayGain (Library) / Rate track 0..5"),
        Line::default(),
        Line::from(Span::styled("Playback", theme.accent())),
        Line::from("  Space          Play / Pause"),
        Line::from("  n / p          Next / Previous track"),
        Line::from("  Left / Right   Seek -5s / +5s"),
        Line::from("  + / - / m      Volume +5% / -5% / Mute"),
        Line::from("  s / r          Toggle shuffle / Cycle repeat (Off -> All -> One)"),
        Line::default(),
        Line::from(Span::styled("Display & Session", theme.accent())),
        Line::from("  v / V / f      Toggle visualizer / Cycle style / Maximize (Now Playing)"),
        Line::from("  c / M / !      Cycle cover mode / Toggle mouse / View error log"),
        Line::from("  q / Q          Quit TUI (keep daemon) / Quit TUI & stop daemon"),
    ];
    frame.render_widget(
        Paragraph::new(help_lines).wrap(Wrap { trim: false }),
        chunks[1],
    );
}

fn render_scan_library(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let popup = fixed_or_pct_rect(area, 68, 9, 66, 40);
    frame.render_widget(Clear, popup);

    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(
            " Scan Directory into Library ",
            theme.accent(),
        ));
    let inner = block.inner(popup);
    frame.render_widget(block, popup);

    let input_line = if state.scan_path_input.is_empty() {
        Line::from(vec![
            Span::styled("Path: ", theme.muted()),
            Span::styled("▏ ", theme.text()),
            Span::styled("(empty = configured roots)", theme.muted()),
        ])
    } else {
        Line::from(vec![
            Span::styled("Path: ", theme.muted()),
            Span::styled(format!("{}▏", state.scan_path_input), theme.text()),
        ])
    };
    let lines = vec![
        Line::default(),
        input_line,
        Line::default(),
        Line::from(vec![
            Span::styled("[Enter]", theme.accent()),
            Span::raw(" Scan    "),
            Span::styled("[Ctrl+U]", theme.accent()),
            Span::raw(" Clear    "),
            Span::styled("[Esc]", theme.accent()),
            Span::raw(" Cancel"),
        ]),
    ];
    frame.render_widget(Paragraph::new(lines).wrap(Wrap { trim: false }), inner);
}

fn render_confirm_quit(frame: &mut Frame<'_>, area: Rect, theme: Theme) {
    let popup = fixed_or_pct_rect(area, 62, 9, 60, 40);
    frame.render_widget(Clear, popup);

    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(" Stop Daemon & Quit? ", theme.accent()));
    let inner = block.inner(popup);
    frame.render_widget(block, popup);

    let lines = vec![
        Line::default(),
        Line::from("Stop the background kanariv daemon and exit the TUI?"),
        Line::from(Span::styled(
            "(Press 'q' normally to leave music playing in the background.)",
            theme.muted(),
        )),
        Line::default(),
        Line::from(vec![
            Span::styled("[Enter / y]", theme.accent()),
            Span::raw(" Stop daemon & quit    "),
            Span::styled("[Esc / n]", theme.accent()),
            Span::raw(" Cancel"),
        ]),
    ];
    frame.render_widget(
        Paragraph::new(lines)
            .alignment(Alignment::Center)
            .wrap(Wrap { trim: true }),
        inner,
    );
}

fn render_error_log(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let popup = centered_rect(area, 72, 65);
    frame.render_widget(Clear, popup);

    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(
            format!(" Error Log ({}) — Esc to close ", state.errors.len()),
            theme.accent(),
        ));
    let inner = block.inner(popup);
    frame.render_widget(block, popup);

    let lines: Vec<Line<'_>> = if state.errors.is_empty() {
        vec![Line::from(Span::styled(
            "No errors recorded.",
            theme.muted(),
        ))]
    } else {
        state
            .errors
            .iter()
            .rev()
            .map(|e| Line::from(Span::styled(format!("• {e}"), theme.text())))
            .collect()
    };
    frame.render_widget(Paragraph::new(lines).wrap(Wrap { trim: true }), inner);
}

fn render_switch_queue(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let popup = fixed_or_pct_rect(area, 60, 14, 65, 50);
    frame.render_widget(Clear, popup);

    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(
            " Switch Queue (Enter to switch · Esc to close) ",
            theme.accent(),
        ));
    let inner = block.inner(popup);
    frame.render_widget(block, popup);

    if state.queues.is_empty() {
        frame.render_widget(
            Paragraph::new(Span::styled("Loading queues...", theme.muted())),
            inner,
        );
        return;
    }

    let items: Vec<ListItem<'_>> = state
        .queues
        .iter()
        .map(|q| {
            let marker = if q.active { "* " } else { "  " };
            let temp_tag = if q.temp { " [temp]" } else { "" };
            ListItem::new(Line::from(vec![
                Span::styled(
                    marker,
                    if q.active {
                        theme.accent()
                    } else {
                        theme.muted()
                    },
                ),
                Span::styled(
                    format!("{} ({} tracks){temp_tag}", q.name, q.tracks),
                    theme.text(),
                ),
            ]))
        })
        .collect();
    let mut ls = ListState::default().with_selected(Some(state.queue_modal_selected));
    frame.render_stateful_widget(
        List::new(items).highlight_style(theme.selection()),
        inner,
        &mut ls,
    );
}

fn render_lyrics(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let popup = fixed_or_pct_rect(area, 72, 22, 76, 80);
    frame.render_widget(Clear, popup);

    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(
            " Lyrics (Up/Down scroll · l/Esc close) ",
            theme.accent(),
        ));
    let inner = block.inner(popup);
    frame.render_widget(block, popup);

    let lines: Vec<Line<'_>> = match &state.lyrics {
        Some(l) if !l.lrc_text.trim().is_empty() => l
            .lrc_text
            .lines()
            .skip(state.lyrics_scroll)
            .map(|line| Line::from(Span::styled(line, theme.text())))
            .collect(),
        _ => vec![Line::from(Span::styled(
            "No lyrics found for current track.",
            theme.muted(),
        ))],
    };
    frame.render_widget(Paragraph::new(lines).wrap(Wrap { trim: false }), inner);
}

fn render_bookmarks(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let popup = fixed_or_pct_rect(area, 64, 16, 68, 70);
    frame.render_widget(Clear, popup);

    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(
            " Bookmarks (Enter jump · a add · Del remove · Esc close) ",
            theme.accent(),
        ));
    let inner = block.inner(popup);
    frame.render_widget(block, popup);

    if state.bookmarks.is_empty() {
        frame.render_widget(
            Paragraph::new("No bookmarks yet. Press 'a' to bookmark current position.")
                .style(theme.muted()),
            inner,
        );
        return;
    }

    let items: Vec<ListItem<'_>> = state
        .bookmarks
        .iter()
        .map(|bm| {
            let secs = bm.position_ms / 1000;
            let mins = secs / 60;
            let rem = secs % 60;
            let label = if bm.note.is_empty() {
                format!("[{mins:02}:{rem:02}] track #{}", bm.track_id)
            } else {
                format!("[{mins:02}:{rem:02}] {} (track #{})", bm.note, bm.track_id)
            };
            ListItem::new(Line::from(Span::styled(label, theme.text())))
        })
        .collect();
    let mut ls = ListState::default().with_selected(Some(state.bookmark_selected));
    frame.render_stateful_widget(
        List::new(items).highlight_style(theme.selection()),
        inner,
        &mut ls,
    );
}

fn render_eq_presets(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let popup = fixed_or_pct_rect(area, 64, 16, 68, 70);
    frame.render_widget(Clear, popup);

    let title = if state.eq_preset_saving {
        " Save EQ Preset (Enter save · Esc cancel) "
    } else {
        " EQ Presets (Enter load · s save · Del remove · Esc close) "
    };
    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(true))
        .title(Span::styled(title, theme.accent()));
    let inner = block.inner(popup);
    frame.render_widget(block, popup);

    if state.eq_preset_saving {
        let prompt = Line::from(vec![
            Span::styled("Name: ", theme.accent()),
            Span::styled(format!("{}_", state.eq_preset_name_input), theme.text()),
        ]);
        frame.render_widget(Paragraph::new(prompt), inner);
        return;
    }

    if state.eq_presets.is_empty() {
        frame.render_widget(
            Paragraph::new("No EQ presets saved yet. Press 's' to save current settings.")
                .style(theme.muted()),
            inner,
        );
        return;
    }

    let items: Vec<ListItem<'_>> = state
        .eq_presets
        .iter()
        .map(|preset| ListItem::new(Line::from(Span::styled(&preset.name, theme.text()))))
        .collect();
    let mut ls = ListState::default().with_selected(Some(state.eq_preset_selected));
    frame.render_stateful_widget(
        List::new(items).highlight_style(theme.selection()),
        inner,
        &mut ls,
    );
}

fn centered_rect(area: Rect, pct_x: u16, pct_y: u16) -> Rect {
    let v = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Percentage((100 - pct_y) / 2),
            Constraint::Percentage(pct_y),
            Constraint::Percentage((100 - pct_y) / 2),
        ])
        .split(area);
    Layout::default()
        .direction(Direction::Horizontal)
        .constraints([
            Constraint::Percentage((100 - pct_x) / 2),
            Constraint::Percentage(pct_x),
            Constraint::Percentage((100 - pct_x) / 2),
        ])
        .split(v[1])[1]
}

fn fixed_or_pct_rect(area: Rect, target_w: u16, target_h: u16, pct_x: u16, pct_y: u16) -> Rect {
    if area.width >= target_w + 4 && area.height >= target_h + 2 {
        let h_margin = (area.width - target_w) / 2;
        let v_margin = (area.height - target_h) / 2;
        return Rect::new(area.x + h_margin, area.y + v_margin, target_w, target_h);
    }
    centered_rect(area, pct_x, pct_y)
}
