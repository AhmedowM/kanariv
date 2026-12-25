//! Focus-aware keyboard and mouse input mapping (arrow-first, no vim bindings).

use crossterm::event::{
    Event, KeyCode, KeyEvent, KeyEventKind, KeyModifiers, MouseButton, MouseEvent, MouseEventKind,
};

use crate::app::{Action, AppState, Modal, PaneId, Tab};

/// Maps a terminal [`Event`] to an [`Action`], respecting modals and text focus.
#[must_use]
pub fn map_event(event: &Event, state: &AppState) -> Option<Action> {
    match *event {
        Event::Resize(w, h) => Some(Action::Resize(w, h)),
        Event::Key(key) => {
            if key.kind == KeyEventKind::Release {
                return None;
            }
            map_key(key, state)
        }
        Event::Mouse(mouse) => map_mouse(mouse, state),
        Event::FocusGained | Event::FocusLost | Event::Paste(_) => None,
    }
}

fn map_key(key: KeyEvent, state: &AppState) -> Option<Action> {
    // Ctrl+C always exits cleanly.
    if key.code == KeyCode::Char('c') && key.modifiers.contains(KeyModifiers::CONTROL) {
        return Some(Action::RequestQuit);
    }

    // Modal dialogs capture all input until dismissed.
    if state.modal != Modal::None {
        if state.modal == Modal::ScanLibrary {
            return match key.code {
                KeyCode::Esc => Some(Action::CloseModal),
                KeyCode::Enter => Some(Action::ConfirmModal),
                KeyCode::Backspace => Some(Action::ScanBackspace),
                KeyCode::Char('u') if key.modifiers.contains(KeyModifiers::CONTROL) => {
                    Some(Action::ScanClear)
                }
                KeyCode::Char(c) if !key.modifiers.contains(KeyModifiers::CONTROL) => {
                    Some(Action::ScanInput(c))
                }
                _ => None,
            };
        }
        if state.modal == Modal::EqPresets && state.eq_preset_saving {
            return match key.code {
                KeyCode::Esc => Some(Action::EqPresetCancelSave),
                KeyCode::Enter => Some(Action::ConfirmModal),
                KeyCode::Backspace => Some(Action::EqPresetSaveBackspace),
                KeyCode::Char(c) if !key.modifiers.contains(KeyModifiers::CONTROL) => {
                    Some(Action::EqPresetSaveInput(c))
                }
                _ => None,
            };
        }
        return match key.code {
            KeyCode::Char('?') if state.modal == Modal::Help => Some(Action::CloseModal),
            KeyCode::Char('!') if state.modal == Modal::ErrorLog => Some(Action::CloseModal),
            KeyCode::Char('u') if state.modal == Modal::SwitchQueue => Some(Action::CloseModal),
            KeyCode::Char('l') if state.modal == Modal::Lyrics => Some(Action::CloseModal),
            KeyCode::Char('b') if state.modal == Modal::Bookmarks => Some(Action::CloseModal),
            KeyCode::Char('p') if state.modal == Modal::EqPresets => Some(Action::CloseModal),
            KeyCode::Char('a') if state.modal == Modal::Bookmarks => Some(Action::AddBookmark),
            KeyCode::Char('s') if state.modal == Modal::EqPresets => {
                Some(Action::EqPresetStartSave)
            }
            KeyCode::Delete | KeyCode::Backspace if state.modal == Modal::Bookmarks => {
                Some(Action::DeleteBookmark)
            }
            KeyCode::Delete | KeyCode::Backspace if state.modal == Modal::EqPresets => {
                Some(Action::EqPresetDelete)
            }
            KeyCode::Up
                if matches!(
                    state.modal,
                    Modal::SwitchQueue | Modal::Bookmarks | Modal::Lyrics | Modal::EqPresets
                ) =>
            {
                Some(Action::MoveUp)
            }
            KeyCode::Down
                if matches!(
                    state.modal,
                    Modal::SwitchQueue | Modal::Bookmarks | Modal::Lyrics | Modal::EqPresets
                ) =>
            {
                Some(Action::MoveDown)
            }
            KeyCode::Enter => Some(Action::ConfirmModal),
            KeyCode::Char('y' | 'Y') if state.modal != Modal::SwitchQueue => {
                Some(Action::ConfirmModal)
            }
            KeyCode::Esc | KeyCode::Char('q' | 'n' | 'N') => Some(Action::CloseModal),
            _ => None,
        };
    }

    // Focused search bar consumes printable keys so global shortcuts never hijack typing.
    if state.search_focused && state.tab == Tab::Library {
        return match key.code {
            KeyCode::Esc | KeyCode::Enter => Some(Action::ExitSearch),
            KeyCode::Backspace => Some(Action::SearchBackspace),
            KeyCode::Up => Some(Action::MoveUp),
            KeyCode::Down => Some(Action::MoveDown),
            KeyCode::Char('u') if key.modifiers.contains(KeyModifiers::CONTROL) => {
                Some(Action::SearchClear)
            }
            KeyCode::Char(c) if !key.modifiers.contains(KeyModifiers::CONTROL) => {
                Some(Action::SearchInput(c))
            }
            _ => None,
        };
    }

    map_tab_key(key, state).or_else(|| map_global_key(key))
}

fn map_tab_key(key: KeyEvent, state: &AppState) -> Option<Action> {
    match state.tab {
        Tab::NowPlaying => match key.code {
            KeyCode::Up if key.modifiers.contains(KeyModifiers::SHIFT) => {
                Some(Action::MoveSelectedEntry(-1))
            }
            KeyCode::Down if key.modifiers.contains(KeyModifiers::SHIFT) => {
                Some(Action::MoveSelectedEntry(1))
            }
            KeyCode::Char('u') => Some(Action::OpenQueueSwitcher),
            KeyCode::Char('l') => Some(Action::OpenLyricsModal),
            KeyCode::Char('b') => Some(Action::OpenBookmarksModal),
            KeyCode::Char('C') => Some(Action::ClearQueue),
            KeyCode::Delete | KeyCode::Backspace => Some(Action::DeleteSelected),
            KeyCode::Char('v') => Some(Action::ToggleVisualizer),
            KeyCode::Char('f') => Some(Action::ToggleVisualizerMaximize),
            KeyCode::Esc if state.visualizer_maximized => Some(Action::ToggleVisualizerMaximize),
            KeyCode::Char('V') => Some(Action::CycleVisualizerStyle),
            KeyCode::Char('c') => Some(Action::CycleCoverMode),
            _ => None,
        },
        Tab::Library => match key.code {
            KeyCode::Char('/' | 'f') if key.modifiers.contains(KeyModifiers::CONTROL) => {
                Some(Action::EnterSearch)
            }
            KeyCode::Char('/') => Some(Action::EnterSearch),
            KeyCode::Esc if !state.search_query.is_empty() => Some(Action::SearchClear),
            KeyCode::Char('a') => Some(Action::EnqueueSelected),
            KeyCode::Char('A') => Some(Action::AnalyzeLibrary),
            KeyCode::Char('s') => Some(Action::OpenScanModal),
            KeyCode::Delete | KeyCode::Backspace => Some(Action::DeleteSelected),
            _ => None,
        },
        Tab::Playlists => match key.code {
            KeyCode::Up
                if key.modifiers.contains(KeyModifiers::SHIFT)
                    && state.focused_pane == PaneId::PlaylistTracks =>
            {
                Some(Action::MoveSelectedEntry(-1))
            }
            KeyCode::Down
                if key.modifiers.contains(KeyModifiers::SHIFT)
                    && state.focused_pane == PaneId::PlaylistTracks =>
            {
                Some(Action::MoveSelectedEntry(1))
            }
            KeyCode::Char('a') if state.focused_pane == PaneId::PlaylistTracks => {
                Some(Action::EnqueueSelected)
            }
            KeyCode::Delete | KeyCode::Backspace => Some(Action::DeleteSelected),
            _ => None,
        },
        Tab::Settings if state.focused_pane == PaneId::SettingsItems => match key.code {
            KeyCode::Left => Some(Action::AdjustSetting(-1)),
            KeyCode::Right => Some(Action::AdjustSetting(1)),
            KeyCode::Char('t') => Some(Action::TestSelectedDevice),
            _ => None,
        },
        Tab::Eq => match key.code {
            KeyCode::Left => Some(Action::EqSelectDelta(-1)),
            KeyCode::Right => Some(Action::EqSelectDelta(1)),
            KeyCode::Up => Some(Action::EqAdjust(1)),
            KeyCode::Down => Some(Action::EqAdjust(-1)),
            KeyCode::Char('0') => Some(Action::EqResetAll),
            KeyCode::Char('p') => Some(Action::OpenEqPresetsModal),
            _ => None,
        },
        Tab::Stats | Tab::Settings => None,
    }
}

fn map_global_key(key: KeyEvent) -> Option<Action> {
    match key.code {
        // Quit
        KeyCode::Char('q') => Some(Action::RequestQuit),
        KeyCode::Char('Q') => Some(Action::RequestQuitWithDaemon),

        // Help & error log
        KeyCode::Char('?') | KeyCode::F(1) => Some(Action::ToggleHelp),
        KeyCode::Char('!') => Some(Action::ToggleErrorLog),

        // Track rating (Alt+0..5)
        KeyCode::Char(d @ '0'..='5') if key.modifiers.contains(KeyModifiers::ALT) => {
            Some(Action::RateSelectedTrack(i32::from(d as u8 - b'0')))
        }

        // Tabs & focus
        KeyCode::Char('1') => Some(Action::SelectTab(Tab::NowPlaying)),
        KeyCode::Char('2') => Some(Action::SelectTab(Tab::Library)),
        KeyCode::Char('3') => Some(Action::SelectTab(Tab::Playlists)),
        KeyCode::Char('4') => Some(Action::SelectTab(Tab::Stats)),
        KeyCode::Char('5') => Some(Action::SelectTab(Tab::Settings)),
        KeyCode::Char('6') => Some(Action::SelectTab(Tab::Eq)),
        KeyCode::Tab => Some(Action::ToggleFocus),
        KeyCode::BackTab => Some(Action::PrevTab),

        // Arrow-first list navigation
        KeyCode::Up => Some(Action::MoveUp),
        KeyCode::Down => Some(Action::MoveDown),
        KeyCode::PageUp => Some(Action::PageUp),
        KeyCode::PageDown => Some(Action::PageDown),
        KeyCode::Home => Some(Action::MoveTop),
        KeyCode::End => Some(Action::MoveBottom),
        KeyCode::Enter => Some(Action::ActivateSelected),

        // Media & transport controls
        KeyCode::Char(' ') => Some(Action::TogglePlayPause),
        KeyCode::Char('n' | '>') => Some(Action::NextTrack),
        KeyCode::Char('p' | '<') => Some(Action::PrevTrack),
        KeyCode::Right => Some(Action::SeekRelative(5.0)),
        KeyCode::Left => Some(Action::SeekRelative(-5.0)),
        KeyCode::Char('+' | '=') => Some(Action::VolumeStep(0.05)),
        KeyCode::Char('-' | '_') => Some(Action::VolumeStep(-0.05)),
        KeyCode::Char('m') => Some(Action::ToggleMute),
        KeyCode::Char('s') => Some(Action::ToggleShuffle),
        KeyCode::Char('r') => Some(Action::CycleRepeat),

        // Mouse & refresh
        KeyCode::Char('M') => Some(Action::ToggleMouse),
        KeyCode::F(5) => Some(Action::RefreshCurrentTab),

        _ => None,
    }
}

fn pane_at(state: &AppState, col: u16, row: u16) -> Option<PaneId> {
    state
        .pane_hitboxes
        .iter()
        .find(|(_, r)| col >= r.x && col < r.x + r.width && row >= r.y && row < r.y + r.height)
        .map(|(pane, _)| *pane)
}

fn map_mouse(mouse: MouseEvent, state: &AppState) -> Option<Action> {
    if state.modal != Modal::None || !state.tui_config.mouse_enabled {
        return None;
    }
    match mouse.kind {
        MouseEventKind::Moved => {
            let pane = pane_at(state, mouse.column, mouse.row)?;
            (pane != state.focused_pane).then_some(Action::FocusPane(pane))
        }
        MouseEventKind::ScrollUp => {
            let pane = pane_at(state, mouse.column, mouse.row)?;
            Some(Action::ScrollPane { pane, delta: -1 })
        }
        MouseEventKind::ScrollDown => {
            let pane = pane_at(state, mouse.column, mouse.row)?;
            Some(Action::ScrollPane { pane, delta: 1 })
        }
        MouseEventKind::Down(MouseButton::Left) => {
            // Top tab bar is on row 0..=2.
            if mouse.row <= 2 {
                let x = mouse.column;
                if x < 28 {
                    return Some(Action::SelectTab(Tab::NowPlaying));
                }
                if x < 40 {
                    return Some(Action::SelectTab(Tab::Library));
                }
                if x < 54 {
                    return Some(Action::SelectTab(Tab::Playlists));
                }
                if x < 64 {
                    return Some(Action::SelectTab(Tab::Stats));
                }
                if x < 78 {
                    return Some(Action::SelectTab(Tab::Settings));
                }
                return None;
            }
            let pane = pane_at(state, mouse.column, mouse.row)?;
            (pane != state.focused_pane).then_some(Action::FocusPane(pane))
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use std::time::Instant;

    use super::*;
    use crate::config::TuiConfig;

    #[test]
    fn search_focus_consumes_global_shortcut_letters() {
        let mut state = AppState::new(TuiConfig::default(), Instant::now());
        state.tab = Tab::Library;
        state.search_focused = true;

        let action = map_event(
            &Event::Key(KeyEvent::new(KeyCode::Char('q'), KeyModifiers::NONE)),
            &state,
        );
        assert!(matches!(action, Some(Action::SearchInput('q'))));
    }

    #[test]
    fn arrow_keys_navigate_and_vim_keys_do_not() {
        let state = AppState::new(TuiConfig::default(), Instant::now());

        assert!(matches!(
            map_event(
                &Event::Key(KeyEvent::new(KeyCode::Down, KeyModifiers::NONE)),
                &state
            ),
            Some(Action::MoveDown)
        ));
        assert!(map_event(
            &Event::Key(KeyEvent::new(KeyCode::Char('j'), KeyModifiers::NONE)),
            &state
        )
        .is_none());
    }

    #[test]
    fn tab_local_shortcuts_do_not_fire_on_other_tabs() {
        let mut state = AppState::new(TuiConfig::default(), Instant::now());
        state.tab = Tab::Library;

        assert!(map_event(
            &Event::Key(KeyEvent::new(KeyCode::Char('u'), KeyModifiers::NONE)),
            &state
        )
        .is_none());
        assert!(matches!(
            map_event(
                &Event::Key(KeyEvent::new(KeyCode::Char('/'), KeyModifiers::NONE)),
                &state
            ),
            Some(Action::EnterSearch)
        ));

        state.tab = Tab::NowPlaying;
        assert!(matches!(
            map_event(
                &Event::Key(KeyEvent::new(KeyCode::Char('u'), KeyModifiers::NONE)),
                &state
            ),
            Some(Action::OpenQueueSwitcher)
        ));
        assert!(map_event(
            &Event::Key(KeyEvent::new(KeyCode::Char('/'), KeyModifiers::NONE)),
            &state
        )
        .is_none());
    }
}
