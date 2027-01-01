//! Terminal user interface for the `kanariv` music player.

pub mod app;
pub mod config;
pub mod input;
pub mod ports;
pub mod theme;
pub mod ui;

use std::io::{self, IsTerminal, Stdout};
use std::panic;
use std::path::PathBuf;
use std::sync::mpsc;
use std::time::{Duration, Instant};

use crossterm::event::{
    self, DisableBracketedPaste, DisableMouseCapture, EnableBracketedPaste, EnableMouseCapture,
};
use crossterm::execute;
use crossterm::terminal::{
    disable_raw_mode, enable_raw_mode, EnterAlternateScreen, LeaveAlternateScreen,
};
use kanariv_ipc::model::PlaybackState;
use ratatui::backend::CrosstermBackend;
use ratatui::Terminal;

use crate::app::{update, Action, AppState, Effect};
use crate::config::{RuntimeTarget, TuiConfig};
use crate::ports::cover::CoverRenderer;
use crate::ports::daemon::{ensure_daemon, DaemonBridge};
use crate::ports::spectrum::SpectrumWorker;
use crate::theme::Theme;

/// Launch options passed from `kanariv tui` or the standalone `kanariv-tui` binary.
#[derive(Clone, Debug, Default)]
pub struct LaunchOptions {
    /// Explicit path to `config.json` (`None` = platform default).
    pub config_path: Option<PathBuf>,
    /// Explicit IPC socket / named pipe override.
    pub socket_path: Option<String>,
    /// Optional path to the `kanariv` daemon executable for auto-spawning.
    pub daemon_bin: Option<PathBuf>,
    /// Optional JSON string from `kanariv_build_info_json()`.
    pub build_info_json: Option<String>,
}

/// Scoped owner for raw mode, alternate screen, bracketed paste, and mouse capture.
struct TerminalGuard {
    mouse_enabled: bool,
    active: bool,
}

impl TerminalGuard {
    fn enter(mouse_enabled: bool) -> Result<Self, String> {
        enable_raw_mode().map_err(|e| format!("failed to enable raw mode: {e}"))?;
        let mut stdout = io::stdout();
        if let Err(err) = execute!(stdout, EnterAlternateScreen, EnableBracketedPaste) {
            let _ = disable_raw_mode();
            return Err(format!("failed to enter alternate screen: {err}"));
        }
        if mouse_enabled {
            let _ = execute!(stdout, EnableMouseCapture);
        }
        Ok(Self {
            mouse_enabled,
            active: true,
        })
    }

    fn set_mouse(&mut self, enable: bool) {
        if self.mouse_enabled == enable {
            return;
        }
        let mut stdout = io::stdout();
        if enable {
            let _ = execute!(stdout, EnableMouseCapture);
        } else {
            let _ = execute!(stdout, DisableMouseCapture);
        }
        self.mouse_enabled = enable;
    }

    fn restore(&mut self) {
        if !self.active {
            return;
        }
        self.active = false;
        let mut stdout = io::stdout();
        if self.mouse_enabled {
            let _ = execute!(stdout, DisableMouseCapture);
        }
        let _ = execute!(stdout, DisableBracketedPaste, LeaveAlternateScreen);
        let _ = disable_raw_mode();
    }
}

impl Drop for TerminalGuard {
    fn drop(&mut self) {
        self.restore();
    }
}

/// Runs the interactive TUI until the user quits.
///
/// # Errors
/// Returns an error if stdout/stdin are not an interactive TTY, terminal setup
/// fails, or an unrecoverable rendering error occurs.
pub fn run(options: LaunchOptions) -> Result<(), String> {
    if !io::stdout().is_terminal() || !io::stdin().is_terminal() {
        return Err("kanariv tui requires an interactive terminal (TTY)".to_string());
    }

    let target =
        RuntimeTarget::resolve(options.config_path, options.socket_path, options.daemon_bin);
    let tui_config = TuiConfig::load_near(&target.config_path);
    let theme = Theme::detect();

    // Probe terminal image capabilities before entering raw mode / alternate screen.
    let mut cover = CoverRenderer::detect();

    // Install panic hook that restores terminal state before printing panic info.
    let prev_hook = panic::take_hook();
    panic::set_hook(Box::new(move |info| {
        let mut stdout = io::stdout();
        let _ = execute!(
            stdout,
            DisableMouseCapture,
            DisableBracketedPaste,
            LeaveAlternateScreen
        );
        let _ = disable_raw_mode();
        prev_hook(info);
    }));

    let mut guard = TerminalGuard::enter(tui_config.mouse_enabled)?;
    let backend = CrosstermBackend::new(io::stdout());
    let mut terminal =
        Terminal::new(backend).map_err(|e| format!("failed to initialize terminal: {e}"))?;
    terminal
        .clear()
        .map_err(|e| format!("failed to clear terminal: {e}"))?;

    let result = run_loop(
        &mut terminal,
        &mut guard,
        &mut cover,
        &target,
        tui_config,
        options.build_info_json.as_deref(),
        theme,
    );
    guard.restore();
    result
}

fn run_loop(
    terminal: &mut Terminal<CrosstermBackend<Stdout>>,
    guard: &mut TerminalGuard,
    cover: &mut CoverRenderer,
    target: &RuntimeTarget,
    tui_config: TuiConfig,
    build_info_json: Option<&str>,
    theme: Theme,
) -> Result<(), String> {
    let mut state = AppState::new(tui_config, Instant::now());
    state.build_info = app::BuildInfo::from_json(build_info_json);
    if let Ok(sz) = terminal.size() {
        state.viewport_width = sz.width;
        state.viewport_height = sz.height;
    }
    let (action_tx, action_rx) = mpsc::channel::<Action>();

    // Attach or auto-spawn daemon in a background thread so the splash/UI renders immediately.
    spawn_daemon_connector(target, &action_tx);

    let spectrum = SpectrumWorker::spawn(
        target.socket_path.clone(),
        tui_config.visualizer_backend,
        tui_config.visualizer_reactivity,
        tui_config.visualizer_fps,
        tui_config.visualizer_enabled,
        action_tx.clone(),
    );
    let bridge = DaemonBridge::spawn(target, action_tx);
    let mut needs_redraw = true;
    let mut resize_quiet_until: Option<Instant> = None;
    let mut last_clock_draw = Instant::now();

    while !state.should_quit {
        let now = Instant::now();
        if let Some(until) = resize_quiet_until {
            if now >= until {
                resize_quiet_until = None;
                state.resize_settling = false;
                needs_redraw = true;
            }
        }
        if state.status.state == PlaybackState::Playing
            && now.saturating_duration_since(last_clock_draw) >= Duration::from_millis(500)
        {
            needs_redraw = true;
        }
        if needs_redraw {
            let mut render_info = ui::RenderInfo {
                hitboxes: Vec::new(),
                visualizer_bars: 32,
            };
            terminal
                .draw(|frame| render_info = ui::render(frame, &state, cover, theme, now))
                .map_err(|e| format!("render failed: {e}"))?;
            state.pane_hitboxes = render_info.hitboxes;
            spectrum.set_bar_count(render_info.visualizer_bars);
            needs_redraw = false;
            last_clock_draw = now;
        }

        let poll_ms = next_poll_ms(&state, resize_quiet_until);
        if event::poll(Duration::from_millis(poll_ms)).map_err(|e| format!("input poll: {e}"))? {
            loop {
                let ev = event::read().map_err(|e| format!("input read: {e}"))?;
                if matches!(ev, event::Event::Resize(_, _)) {
                    state.resize_settling = true;
                    resize_quiet_until = Some(Instant::now() + Duration::from_millis(80));
                }
                if let Some(action) = input::map_event(&ev, &state) {
                    apply_action(action, &mut state, guard, cover, &bridge);
                    needs_redraw = true;
                }
                if !event::poll(Duration::ZERO).map_err(|e| format!("input poll: {e}"))? {
                    break;
                }
            }
        }

        while let Ok(action) = action_rx.try_recv() {
            apply_action(action, &mut state, guard, cover, &bridge);
            needs_redraw = true;
        }
        if cover.poll_encoded() {
            needs_redraw = true;
        }

        let had_banner = state.status_banner.is_some();
        let had_vis_energy = has_vis_energy(&state);
        apply_action(
            Action::Tick(Instant::now()),
            &mut state,
            guard,
            cover,
            &bridge,
        );
        if (had_banner && state.status_banner.is_none())
            || (had_vis_energy
                && (!state.spectrum_active || state.status.state != PlaybackState::Playing))
        {
            needs_redraw = true;
        }

        let is_playing = state.status.state == PlaybackState::Playing;
        spectrum.set_active(state.tui_config.visualizer_enabled, is_playing);
        spectrum.set_backend(state.tui_config.visualizer_backend);
        spectrum.set_reactivity(state.tui_config.visualizer_reactivity);
    }

    // Restore terminal immediately before dropping background workers.
    guard.restore();
    Ok(())
}

fn has_vis_energy(state: &AppState) -> bool {
    state.spectrum_bands.iter().any(|&v| v > 0.0) || state.spectrum_peaks.iter().any(|&v| v > 0.0)
}

fn next_poll_ms(state: &AppState, resize_quiet_until: Option<Instant>) -> u64 {
    let vis_settling = state.tui_config.visualizer_enabled
        && !state.tui_config.reduced_motion
        && has_vis_energy(state);
    if resize_quiet_until.is_some() {
        33
    } else if (state.tui_config.visualizer_enabled && state.status.state == PlaybackState::Playing)
        || vis_settling
    {
        (1000 / u64::from(state.tui_config.visualizer_fps.clamp(5, 60))).min(33)
    } else {
        100
    }
}

fn spawn_daemon_connector(target: &RuntimeTarget, action_tx: &mpsc::Sender<Action>) {
    let init_tx = action_tx.clone();
    let init_target = target.clone();
    std::thread::spawn(move || match ensure_daemon(&init_target) {
        Ok(detail) => {
            let _ = init_tx.send(Action::DaemonConnected(detail));
        }
        Err(err) => {
            let _ = init_tx.send(Action::DaemonDisconnected(err.clone()));
            let _ = init_tx.send(Action::ErrorOccurred {
                message: err,
                now: Instant::now(),
            });
        }
    });
}

fn apply_action(
    action: Action,
    state: &mut AppState,
    guard: &mut TerminalGuard,
    cover: &mut CoverRenderer,
    bridge: &DaemonBridge,
) {
    let effects = update(state, action);
    for eff in effects {
        match eff {
            Effect::DecodeCover(payload) => {
                cover.set_cover(payload.track_id, payload.image, state.tui_config.cover_mode);
            }
            Effect::ClearCover => cover.clear(),
            Effect::RebuildCoverProtocol => {
                cover.rebuild_protocol(state.tui_config.cover_mode);
            }
            Effect::SetMouseCapture(enable) => guard.set_mouse(enable),
            other => bridge.dispatch(other),
        }
    }
}
