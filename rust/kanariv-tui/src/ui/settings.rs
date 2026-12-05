//! Settings tab: category sidebar (Interface, Audio Devices, Engine Config, Shortcuts).

use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, List, ListItem, ListState, Paragraph};
use ratatui::Frame;

use crate::app::{current_settings_category, AppState, PaneId, SettingsCategory, SHORTCUT_ENTRIES};
use crate::theme::Theme;

/// Renders the Settings tab (Option A: category sidebar + settings list).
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
            [Constraint::Percentage(36), Constraint::Percentage(64)]
        } else {
            [Constraint::Percentage(28), Constraint::Percentage(72)]
        })
        .split(area);

    hitboxes.push((PaneId::SettingsCategories, cols[0]));
    hitboxes.push((PaneId::SettingsItems, cols[1]));

    render_categories(frame, cols[0], state, theme);
    render_items(frame, cols[1], state, theme);
}

fn render_categories(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let focused = state.focused_pane == PaneId::SettingsCategories;
    let block = Block::default()
        .borders(Borders::ALL)
        .border_style(theme.border(focused))
        .title(Span::styled(
            " Categories ",
            if focused {
                theme.accent()
            } else {
                theme.muted()
            },
        ));
    let inner = block.inner(area);
    frame.render_widget(block, area);

    let items: Vec<ListItem<'_>> = SettingsCategory::ALL
        .iter()
        .map(|cat| ListItem::new(Line::from(Span::styled(cat.title(), theme.text()))))
        .collect();
    let mut ls = ListState::default().with_selected(Some(state.settings_category));
    frame.render_stateful_widget(
        List::new(items).highlight_style(theme.selection()),
        inner,
        &mut ls,
    );
}

fn render_items(frame: &mut Frame<'_>, area: Rect, state: &AppState, theme: Theme) {
    let cat = current_settings_category(state);
    let focused = state.focused_pane == PaneId::SettingsItems;
    let title = format!(" {} ", cat.title());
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

    let items: Vec<ListItem<'_>> = match cat {
        SettingsCategory::Interface => interface_rows(state, theme),
        SettingsCategory::AudioDevices => device_rows(state, theme),
        SettingsCategory::EngineConfig => config_rows(state, theme),
        SettingsCategory::Shortcuts => shortcut_rows(theme),
        SettingsCategory::About => about_rows(state, theme),
    };

    if items.is_empty() {
        let msg = match cat {
            SettingsCategory::AudioDevices => "No audio output devices reported.",
            SettingsCategory::EngineConfig => "Loading daemon configuration...",
            _ => "No items.",
        };
        frame.render_widget(Paragraph::new(Span::styled(msg, theme.muted())), inner);
        return;
    }

    let mut ls = ListState::default().with_selected(Some(state.settings_item_selected));
    frame.render_stateful_widget(
        List::new(items).highlight_style(theme.selection()),
        inner,
        &mut ls,
    );
}

fn interface_rows(state: &AppState, theme: Theme) -> Vec<ListItem<'static>> {
    let on_off = |b: bool| if b { "On" } else { "Off" };
    let cfg = state.tui_config;
    let rows = [
        ("Cover Art Mode", cfg.cover_mode.label().to_string()),
        (
            "Visualizer Enabled",
            on_off(cfg.visualizer_enabled).to_string(),
        ),
        ("Visualizer Style", cfg.visualizer_style.label().to_string()),
        (
            "Visualizer Backend",
            cfg.visualizer_backend.label().to_string(),
        ),
        ("Visualizer FPS", format!("{} fps", cfg.visualizer_fps)),
        ("Mouse Support", on_off(cfg.mouse_enabled).to_string()),
        ("Startup Splash", on_off(cfg.show_splash).to_string()),
        ("Reduced Motion", on_off(cfg.reduced_motion).to_string()),
    ];
    rows.into_iter()
        .map(|(k, v)| {
            ListItem::new(Line::from(vec![
                Span::styled(format!("{k:<22} "), theme.muted()),
                Span::styled(v, theme.accent()),
            ]))
        })
        .collect()
}

fn device_rows(state: &AppState, theme: Theme) -> Vec<ListItem<'static>> {
    state
        .devices
        .iter()
        .map(|d| {
            let tag = if d.is_default { " [default]" } else { "" };
            ListItem::new(Line::from(vec![
                Span::styled(d.name.clone(), theme.text()),
                Span::styled(tag, theme.accent()),
            ]))
        })
        .collect()
}

fn config_rows(state: &AppState, theme: Theme) -> Vec<ListItem<'static>> {
    state
        .daemon_config
        .iter()
        .map(|c| {
            ListItem::new(Line::from(vec![
                Span::styled(format!("{:<26} ", c.key), theme.muted()),
                Span::styled(c.value.clone(), theme.text()),
            ]))
        })
        .collect()
}

fn shortcut_rows(theme: Theme) -> Vec<ListItem<'static>> {
    SHORTCUT_ENTRIES
        .iter()
        .map(|(scope, key, desc)| {
            ListItem::new(Line::from(vec![
                Span::styled(format!("[{scope:<11}] "), theme.muted()),
                Span::styled(format!("{key:<20} "), theme.accent()),
                Span::styled(*desc, theme.text()),
            ]))
        })
        .collect()
}

fn about_rows(state: &AppState, theme: Theme) -> Vec<ListItem<'static>> {
    let b = &state.build_info;
    let rows = [
        ("Version", b.version.clone()),
        ("Commit", b.commit.clone()),
        ("Compiler", b.compiler.clone()),
        ("C++ Standard", b.std.clone()),
        ("C++ Runtime", b.runtime.clone()),
        ("Backend", b.backend.clone()),
        ("Linkage", b.linkage.clone()),
        ("Build Profile", b.build.clone()),
        ("Platform", format!("{} / {}", b.os, b.arch)),
        ("GitHub", "https://github.com/AhmedowM/kanariv".to_string()),
        ("Website", "https://ahmedowm.github.io/kanariv".to_string()),
    ];
    rows.into_iter()
        .map(|(k, v)| {
            ListItem::new(Line::from(vec![
                Span::styled(format!("{k:<16} "), theme.muted()),
                Span::styled(v, theme.text()),
            ]))
        })
        .collect()
}
