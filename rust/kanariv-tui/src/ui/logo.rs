//! Big-font `kanariv` block-art logo and compact header wordmark.
//!
//! Mirrors the brand mark in `docs/assets/logo-dark.svg`: a 4-bar waveform
//! emblem in amber (`#e59a3c`) paired with bold lowercase `kanariv` and an
//! amber dot above the `i`.

use ratatui::layout::{Alignment, Constraint, Direction, Layout, Rect};
use ratatui::style::Modifier;
use ratatui::text::{Line, Span};
use ratatui::widgets::Paragraph;
use ratatui::Frame;

use crate::theme::Theme;

/// Full Unicode half-block logo lines: `(emblem_part, word_part, dot_part)`.
const UNICODE_LOGO: &[(&str, &str, &str)] = &[
    (" ╭──────╮  ", " ██                        ", "██     "),
    (
        " │ █  ▄ │  ",
        " ██  ▄█▀  ▄████▄  ████▄  ▄████▄ ████▄ ▄▄ ",
        "  ▄▄  ▄▄ ",
    ),
    (
        " │ █▄ █ │  ",
        " ████▀   ██   ██ ██  ██ ██   ██ ██ ▀▀ ██ ",
        "  ██  ██ ",
    ),
    (
        " │ █ ██ │  ",
        " ██ ▀█▄  ██▄▄▄██ ██  ██ ██▄▄▄██ ██    ██ ",
        "  ▀████▀ ",
    ),
    (
        " ╰──────╯  ",
        " ██   ▀█▄ ▀███▀█ ██  ██  ▀███▀█ ██    ██ ",
        "   ▀██▀  ",
    ),
];

/// Pure-ASCII fallback logo for non-Unicode or narrow environments.
const ASCII_LOGO: &[(&str, &str, &str)] = &[
    (" .------.  ", " |                   ", "*      "),
    (" | |  | |  ", " | /  __   _   __  _ |  ", "| |  | "),
    (" | || | |  ", " |/  /  | | | /  | |/   ", "| |  | "),
    (" | | || |  ", " |\\  \\_/| | | \\_/| |    ", "|  \\/  "),
    (" '------'  ", " | \\    | | |    | |    ", "|  /   "),
];

/// Minimum width and height to render the full big-font logo.
pub const FULL_LOGO_MIN_WIDTH: u16 = 64;
pub const FULL_LOGO_HEIGHT: u16 = 5;

/// Renders the centered big-font `kanariv` logo with an optional subtitle.
pub fn render_full(frame: &mut Frame<'_>, area: Rect, theme: Theme, subtitle: Option<&str>) {
    if area.width < FULL_LOGO_MIN_WIDTH || area.height < FULL_LOGO_HEIGHT {
        render_compact_centered(frame, area, theme, subtitle);
        return;
    }

    let rows = if subtitle.is_some() {
        FULL_LOGO_HEIGHT + 2
    } else {
        FULL_LOGO_HEIGHT
    };
    let v = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Fill(1),
            Constraint::Length(rows),
            Constraint::Fill(1),
        ])
        .split(area);

    let mut lines: Vec<Line<'static>> = UNICODE_LOGO
        .iter()
        .enumerate()
        .map(|(idx, (emblem, word, tail))| {
            let tail_style = if idx == 0 {
                theme.accent()
            } else {
                theme.text().add_modifier(Modifier::BOLD)
            };
            Line::from(vec![
                Span::styled(*emblem, theme.accent()),
                Span::styled(*word, theme.text().add_modifier(Modifier::BOLD)),
                Span::styled(*tail, tail_style),
            ])
        })
        .collect();

    if let Some(sub) = subtitle {
        lines.push(Line::default());
        lines.push(Line::from(Span::styled(sub.to_string(), theme.muted())));
    }

    let para = Paragraph::new(lines).alignment(Alignment::Center);
    frame.render_widget(para, v[1]);
}

/// Renders an ASCII-only fallback version of the big-font logo.
#[allow(dead_code)]
pub fn render_ascii_only(frame: &mut Frame<'_>, area: Rect, theme: Theme, subtitle: Option<&str>) {
    let mut lines: Vec<Line<'static>> = ASCII_LOGO
        .iter()
        .enumerate()
        .map(|(idx, (emblem, word, tail))| {
            let tail_style = if idx == 0 {
                theme.accent()
            } else {
                theme.text().add_modifier(Modifier::BOLD)
            };
            Line::from(vec![
                Span::styled(*emblem, theme.accent()),
                Span::styled(*word, theme.text().add_modifier(Modifier::BOLD)),
                Span::styled(*tail, tail_style),
            ])
        })
        .collect();
    if let Some(sub) = subtitle {
        lines.push(Line::default());
        lines.push(Line::from(Span::styled(sub.to_string(), theme.muted())));
    }
    let para = Paragraph::new(lines).alignment(Alignment::Center);
    frame.render_widget(para, area);
}

fn render_compact_centered(
    frame: &mut Frame<'_>,
    area: Rect,
    theme: Theme,
    subtitle: Option<&str>,
) {
    let v = Layout::default()
        .direction(Direction::Vertical)
        .constraints([
            Constraint::Fill(1),
            Constraint::Length(3),
            Constraint::Fill(1),
        ])
        .split(area);
    let mut lines = vec![Line::from(vec![
        Span::styled("▮▯▮ ", theme.accent()),
        Span::styled("kanariv", theme.text().add_modifier(Modifier::BOLD)),
    ])];
    if let Some(sub) = subtitle {
        lines.push(Line::from(Span::styled(sub.to_string(), theme.muted())));
    }
    frame.render_widget(Paragraph::new(lines).alignment(Alignment::Center), v[1]);
}

/// Compact 1-line brand spans for the persistent top header bar.
#[must_use]
pub fn header_spans(theme: Theme) -> Vec<Span<'static>> {
    vec![
        Span::styled(" ▮▯▮ ", theme.accent()),
        Span::styled("kanar", theme.text().add_modifier(Modifier::BOLD)),
        Span::styled("i", theme.accent()),
        Span::styled("v ", theme.text().add_modifier(Modifier::BOLD)),
    ]
}
