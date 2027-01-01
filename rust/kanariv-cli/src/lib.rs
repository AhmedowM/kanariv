//! Entry point: parse arguments, resolve config, dispatch, render.
//!
//! The render pipeline mirrors `detail::render` in `cli/src/shell/shell.cpp`:
//! error, failure line, quiet success, JSON payload, human line, bare payload.

mod app;
mod base64;
mod batch;
mod cli;
mod client;
mod config;
mod daemon;
mod error;
mod hash;
mod ipc;
mod live;
mod outcome;
mod output;
mod parse;
mod paths;
mod version;

pub use version::{build_info_json, set_dynamic_linkage};

use std::io::IsTerminal;
use std::time::Duration;

use clap::error::ErrorKind;
use clap::{CommandFactory, Parser};

use crate::app::App;
use crate::batch::BatchReport;
use crate::cli::{
    BookmarkCommand, Cli, Command, ConfigCommand, DeviceCommand, EqCommand, EqPresetCommand,
    HistoryCommand, LibraryCommand, LyricsCommand, ParamEqCommand, PlaylistCommand, QueueCommand,
    StatusArgs, TagCommand, TrackCommand,
};
use crate::error::{Error, Result};
use crate::ipc::Reply;
use crate::outcome::Outcome;
use crate::output::RenderOpts;
use crate::parse::VolumeArg;

/// `detail::exitUsage`: `shell.cpp` remaps every rejected CLI11 parse to this
/// constant, and so do the hand-written grammar checks (a parse error is a
/// wrong invocation, where `--help` is the fix).
const EXIT_USAGE: i32 = 2;

/// Entry point for both `kanariv-rs` and `kanariv_rs.dll`.
#[must_use]
pub fn run() -> i32 {
    let cli = match Cli::try_parse() {
        Ok(cli) => cli,
        Err(err) => {
            // Help and version are informational (exit 0); every other
            // rejection is a usage error.
            let informational = matches!(
                err.kind(),
                ErrorKind::DisplayHelp
                    | ErrorKind::DisplayVersion
                    | ErrorKind::DisplayHelpOnMissingArgumentOrSubcommand
            );
            let _ = err.print();
            return if informational { 0 } else { EXIT_USAGE };
        }
    };

    let Cli {
        config,
        log_level,
        device,
        version: show_version,
        daemon,
        // `--foreground` only means anything with `--daemon`, which never returns
        // here; the C++ takes the same pair on its spawn line.
        foreground: _,
        save,
        paths,
        command,
    } = cli;

    if show_version {
        println!("{}", version::FULL);
        return 0;
    }

    // `runDirectPlay` is first in the C++ dispatch order, so bare paths and
    // `--save` outrank any subcommand rather than falling through to it.
    let direct = !paths.is_empty() || save;
    if direct && command.is_some() {
        eprintln!("paths and --save take no subcommand");
        return EXIT_USAGE;
    }

    // `version` and `completions` run before config loading so they work from any directory.
    if let Some(Command::Version { json }) = command {
        let daemon_json =
            config::resolve(config.as_deref(), log_level.as_deref(), device.as_deref())
                .ok()
                .and_then(|cfg| {
                    client::send(
                        &cfg.socket_path,
                        &ipc::Command::BuildInfoReq,
                        std::time::Duration::from_millis(300),
                    )
                    .ok()
                })
                .and_then(|p| match p.reply {
                    ipc::Reply::BuildInfo(j) if !j.is_empty() => Some(j),
                    _ => None,
                });
        return version::render_with_daemon(json, daemon_json.as_deref());
    }
    if let Some(Command::Completions { shell }) = command {
        let mut cmd = Cli::command();
        clap_complete::generate(shell, &mut cmd, "kanariv", &mut std::io::stdout());
        return 0;
    }
    // `--daemon` carries no subcommand, so it must be excused from the bare-invocation
    // help rather than answered by it.
    if command.is_none() && !direct && !daemon {
        return print_root_help();
    }

    if let Some(level) = log_level.as_deref() {
        if !config::is_valid_log_level(level) {
            eprintln!("--log-level: invalid '{level}' (expected trace|debug|info|warn|error)");
            return EXIT_USAGE;
        }
    }

    let cfg = match config::resolve(config.as_deref(), log_level.as_deref(), device.as_deref()) {
        Ok(cfg) => cfg,
        Err(err) => return render_error(&err),
    };
    // First-run detection mirrors the C++ shell: the file must still be
    // absent after loading (a corrupt file counts as present). Defaults are
    // persisted only by mutating commands, never by `status`/`config get`.
    let config_missing = !cfg.config_path.exists();
    // `shell.cpp:166` answers `--daemon` right after the config reload, before any
    // command dispatch. The persist guard is built two lines earlier, at 164, and
    // `isMutating` counts `o.global.daemon` itself -- so the host writes the modeled
    // defaults on the way out, after the lifecycle teardown, which erases whatever
    // the raw config store accumulated while it served.
    if daemon {
        return match daemon::start(&cfg, true) {
            Ok(outcome) => {
                save_first_run_defaults(config_missing && !cfg.config_path.exists(), &cfg);
                render_outcome(&outcome, false)
            }
            Err(err) => render_error(&err),
        };
    }
    let persist_defaults = config_missing
        && match &command {
            Some(command) => is_mutating(command),
            // `isMutating` counts bare paths and `--save`.
            None => direct,
        };

    let app = App::new(cfg);
    let code = match command {
        Some(command) => dispatch(&app, command),
        None => direct_play(&app, &paths, save),
    };

    // PersistDefaultsGuard equivalent: runs after the command, and a write
    // failure only warns, exactly like the C++ guard's destructor.
    save_first_run_defaults(persist_defaults, app.config());
    code
}

fn run_tui(cfg: &config::Config) -> i32 {
    #[cfg(feature = "tui")]
    {
        let opts = kanariv_tui::LaunchOptions {
            config_path: Some(cfg.config_path.clone()),
            socket_path: Some(cfg.socket_path.clone()),
            daemon_bin: None,
            build_info_json: Some(build_info_json()),
        };
        if let Err(err) = kanariv_tui::run(opts) {
            eprintln!("kanariv tui: {err}");
            return 1;
        }
        0
    }
    #[cfg(not(feature = "tui"))]
    {
        let _ = cfg;
        eprintln!("TUI support is not enabled in this build (rebuild with --features tui).");
        1
    }
}

fn dispatch(app: &App, command: Command) -> i32 {
    match command {
        Command::Version { .. } | Command::Completions { .. } => 0,
        Command::Start { foreground } => render(daemon::start(app.config(), foreground), false),
        Command::Shutdown => render_outcome(&daemon::shutdown(app.config()), false),
        Command::Tui => run_tui(app.config()),
        Command::Play { json } => render(app.play(), json),
        Command::Pause { json } => render(app.pause(), json),
        Command::Resume { json } => render(app.resume(), json),
        Command::Restart { json } => render(app.restart(), json),
        Command::Stop { json } => render(app.stop(), json),
        Command::Next { json } => render(app.next(), json),
        Command::Prev { json } => render(app.prev(), json),
        Command::Seek { time, json } => match parse::parse_seek(&time) {
            Ok((target, relative)) => render(app.seek(target, relative), json),
            Err(message) => {
                eprintln!(
                    "seek: '{time}': {message} (expected mm:ss, hh:mm:ss, seconds, or +N/-N)"
                );
                EXIT_USAGE
            }
        },
        Command::Status(args) => status(app, &args),
        Command::Volume { level, json } => {
            match parse::parse_volume(level.as_deref().unwrap_or("")) {
                Ok(VolumeArg::Show) => render(app.set_volume(None, None, None), json),
                Ok(VolumeArg::Set {
                    level,
                    mute,
                    delta_pct,
                }) => render(app.set_volume(level, mute, delta_pct), json),
                Err(message) => {
                    eprintln!(
                        "volume: '{}': {message} (expected 0-100, +N/-N, mute, or unmute)",
                        level.as_deref().unwrap_or("")
                    );
                    EXIT_USAGE
                }
            }
        }
        Command::Queue { command } => match command {
            Some(command) => dispatch_queue(app, command),
            None => print_group_help("queue"),
        },
        Command::Info { json } => render(app.info(), json),
        Command::Config { command } => match command {
            Some(command) => dispatch_config(app, command),
            None => print_group_help("config"),
        },
        Command::Device { command } => match command {
            Some(command) => dispatch_device(app, command),
            None => print_group_help("device"),
        },
        Command::Playlist { command } => match command {
            Some(command) => dispatch_playlist(app, command),
            None => print_group_help("playlist"),
        },
        Command::Library { command } => match command {
            Some(command) => dispatch_library(app, command),
            None => print_group_help("library"),
        },
        Command::Tag { command } => match command {
            Some(command) => dispatch_tag(app, command),
            None => print_group_help("tag"),
        },
        Command::Track { command } => match command {
            Some(command) => dispatch_track(app, command),
            None => print_group_help("track"),
        },
        Command::History { command } => match command.as_ref() {
            Some(command) => dispatch_history(app, command),
            None => print_group_help("history"),
        },
        Command::Bookmark { command } => match command {
            Some(command) => dispatch_bookmark(app, command),
            None => print_group_help("bookmark"),
        },
        Command::Lyrics { command } => match command.as_ref() {
            Some(command) => dispatch_lyrics(app, command),
            None => print_group_help("lyrics"),
        },
        Command::Eq { command } => match command {
            Some(command) => dispatch_eq(app, command),
            None => print_group_help("eq"),
        },
        Command::Speed { rate, json } => dispatch_speed(app, rate, json),
        Command::Waveform {
            file,
            buckets,
            json,
        } => render(app.waveform(file, buckets), json),
        Command::Preview {
            file,
            stop,
            seek,
            keep_playing,
        } => run_preview(app, file.as_deref(), stop, seek, keep_playing),
    }
}

fn run_preview(
    app: &App,
    file: Option<&str>,
    stop: bool,
    seek: Option<f64>,
    keep_playing: bool,
) -> i32 {
    if stop {
        return match app.preview_stop() {
            Ok(outcome) => render_outcome(&outcome, false),
            Err(err) => render_error(&err),
        };
    }
    if let Some(seconds) = seek {
        return match app.preview_seek(seconds) {
            Ok(outcome) => render_outcome(&outcome, false),
            Err(err) => render_error(&err),
        };
    }
    let Some(file) = file else {
        return render_outcome(&Outcome::fail("preview: missing file path"), false);
    };
    if !std::path::Path::new(file).exists() {
        return render_outcome(
            &Outcome::fail(format!("preview: file not found {file}")),
            false,
        );
    }

    let daemon_state = || -> Option<ipc::PlaybackState> {
        let payload = client::send(
            &app.config().socket_path,
            &ipc::Command::StatusReq,
            std::time::Duration::from_millis(2000),
        )
        .ok()?;
        payload.status().map(|st| st.state)
    };

    // Pause active playback when ducking; because daemon Preview is now
    // non-blocking, do not immediately resume (which would cancel the preview).
    let _ducked =
        !keep_playing && daemon_state() == Some(ipc::PlaybackState::Playing) && app.pause().is_ok();

    match app.preview(file) {
        Ok(outcome) => render_outcome(&outcome, false),
        Err(err) => render_error(&err),
    }
}

fn save_first_run_defaults(enabled: bool, cfg: &config::Config) {
    if !enabled {
        return;
    }
    if let Err(err) = config::save_config(cfg) {
        eprintln!(
            "warning: could not write config file '{}': {}",
            config::generic_string(&cfg.config_path),
            err.message
        );
    }
}

/// Mirrors `detail::isMutating` for the commands this frontend implements;
/// the match is exhaustive so new subcommands must classify themselves.
fn is_mutating(command: &Command) -> bool {
    match command {
        Command::Start { .. } => true,
        Command::Queue { command } => matches!(
            command,
            Some(
                QueueCommand::Switch { .. }
                    | QueueCommand::Create { .. }
                    | QueueCommand::Delete { .. }
                    | QueueCommand::Add { .. }
                    | QueueCommand::Remove { .. }
                    | QueueCommand::Move { .. }
                    | QueueCommand::Jump { .. }
                    | QueueCommand::Clear { .. }
                    | QueueCommand::Shuffle { .. }
                    | QueueCommand::Repeat { .. }
            )
        ),
        Command::Config { command } => matches!(
            command,
            Some(
                ConfigCommand::Set { .. }
                    | ConfigCommand::Import { .. }
                    | ConfigCommand::Reset { .. }
            )
        ),
        Command::Device { command } => {
            matches!(command, Some(DeviceCommand::Set { .. }))
        }
        Command::Playlist { command } => matches!(
            command,
            Some(
                PlaylistCommand::Create { .. }
                    | PlaylistCommand::Add { .. }
                    | PlaylistCommand::Remove { .. }
                    | PlaylistCommand::Reorder { .. }
                    | PlaylistCommand::Load { .. }
                    | PlaylistCommand::Delete { .. }
                    | PlaylistCommand::Rename { .. }
                    | PlaylistCommand::Import { .. }
            )
        ),
        Command::Library { command } => matches!(
            command,
            Some(
                LibraryCommand::Scan { .. }
                    | LibraryCommand::Analyze { .. }
                    | LibraryCommand::Add { .. }
                    | LibraryCommand::Remove { .. }
                    | LibraryCommand::Duplicates { .. }
                    | LibraryCommand::Maintenance { .. }
                    | LibraryCommand::Import { .. }
            )
        ),
        // `tag get` reads; `tag batch --dry-run` still counts as a write.
        Command::Tag { command } => matches!(
            command,
            Some(TagCommand::Edit { .. } | TagCommand::Cover { .. } | TagCommand::Batch { .. })
        ),
        Command::Track { command } => matches!(command, Some(TrackCommand::Rate { .. })),
        Command::History { command } => {
            matches!(command, Some(HistoryCommand::Clear { .. }))
        }
        Command::Bookmark { command } => matches!(
            command,
            Some(
                BookmarkCommand::Add { .. }
                    | BookmarkCommand::Remove { .. }
                    | BookmarkCommand::Goto { .. }
            )
        ),
        Command::Lyrics { command } => matches!(
            command,
            Some(LyricsCommand::Set { .. } | LyricsCommand::Remove { .. })
        ),
        Command::Eq { command } => !matches!(
            command,
            None | Some(
                EqCommand::Status { .. }
                    | EqCommand::Preset {
                        command: EqPresetCommand::List { .. }
                    }
            )
        ),
        _ => false,
    }
}

/// `detail::runDirectPlay`: expand each token the way `library add` does, report
/// what missed, and only then ask the daemon to play the list. A glob or folder
/// that matches nothing is a warning; a path that does not exist fails the run.
fn direct_play(app: &App, paths: &[String], save: bool) -> i32 {
    if paths.is_empty() {
        eprintln!("need a PATH (audio file, folder, or glob)");
        return EXIT_USAGE;
    }
    let mut files = Vec::new();
    let mut unmatched = Vec::new();
    for token in paths {
        crate::paths::expand_add_token(token, false, &mut files, &mut unmatched);
    }
    let mut hard_fail = false;
    for token in &unmatched {
        if crate::paths::has_glob_chars(token) || std::path::Path::new(token).is_dir() {
            eprintln!("No files matched: {token}");
        } else {
            eprintln!("no such file: {token}");
            hard_fail = true;
        }
    }
    if files.is_empty() {
        return i32::from(hard_fail);
    }
    render(app.play_files(&files, save), false)
}

fn status(app: &App, args: &StatusArgs) -> i32 {
    if args.watch && args.follow {
        eprintln!("status: --watch and --follow are aliases; pass only one");
        return EXIT_USAGE;
    }
    if args.watch || args.follow {
        if args.interval <= 0 {
            eprintln!(
                "status: --interval must be positive (got {})",
                args.interval
            );
            return EXIT_USAGE;
        }
        let stop = live::StopFlag::install();
        let mut session = client::Session::new(&app.config().socket_path);
        let interval = Duration::from_millis(u64::try_from(args.interval).unwrap_or(u64::MAX));
        return live::status_watch(&mut session, args.json, interval, use_color(), &stop);
    }
    render(app.status(), args.json)
}

fn dispatch_config(app: &App, command: ConfigCommand) -> i32 {
    match command {
        ConfigCommand::Get { key, json } => render(app.config_get(&key), json),
        ConfigCommand::Set { key, value } => render(app.config_set(&key, &value), false),
        ConfigCommand::List { json } => render(app.config_list(), json),
        ConfigCommand::Export { path, json } => render(app.config_export(&path), json),
        ConfigCommand::Import { path, json } => render(app.config_import(&path), json),
        ConfigCommand::Reset { key, json } => {
            if key.as_deref() == Some("") {
                eprintln!("config reset: empty key (omit --key to reset all)");
                return EXIT_USAGE;
            }
            render(app.config_reset(key.as_deref()), json)
        }
    }
}

fn parse_on_off(raw: &str) -> Option<bool> {
    match raw.to_ascii_lowercase().as_str() {
        "on" | "1" | "true" | "yes" => Some(true),
        "off" | "0" | "false" | "no" => Some(false),
        _ => None,
    }
}

fn parse_crossfeed(raw: &str) -> Option<i32> {
    match raw.to_ascii_lowercase().as_str() {
        "off" | "0" => Some(0),
        "default" | "bs2b" | "1" => Some(1),
        "cmoy" | "2" => Some(2),
        "jmeier" | "3" => Some(3),
        _ => None,
    }
}

#[allow(clippy::too_many_lines)]
fn dispatch_eq(app: &App, command: EqCommand) -> i32 {
    match command {
        EqCommand::Status { json } => match app.dsp_get_raw() {
            Ok((payload, s)) => render_outcome(
                &Outcome::confirm(payload, Some(app::format_dsp_line(&s))),
                json,
            ),
            Err(err) => render_error(&err),
        },
        EqCommand::On { json } => {
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.eq_enabled = true;
            render(app.dsp_set(&s), json)
        }
        EqCommand::Off { json } => {
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.eq_enabled = false;
            render(app.dsp_set(&s), json)
        }
        EqCommand::Preamp { db, json } => {
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.preamp_db = db.clamp(-36.0, 24.0);
            render(app.dsp_set(&s), json)
        }
        EqCommand::Band { index, db, json } => {
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.gains_db[index as usize] = db.clamp(-24.0, 24.0);
            s.eq_enabled = true;
            render(app.dsp_set(&s), json)
        }
        EqCommand::Set { gains, json } => {
            if gains.len() != 10 {
                eprintln!("eq set: expected 10 band gain values in dB");
                return EXIT_USAGE;
            }
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            for (dst, src) in s.gains_db.iter_mut().zip(gains) {
                *dst = src.clamp(-24.0, 24.0);
            }
            s.eq_enabled = true;
            render(app.dsp_set(&s), json)
        }
        EqCommand::Reset { json } => {
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.preamp_db = 0.0;
            s.gains_db = [0.0; 10];
            s.balance = 0.0;
            s.mono = false;
            s.crossfeed_preset = 0;
            render(app.dsp_set(&s), json)
        }
        EqCommand::Limiter { state, json } => {
            let Some(on) = parse_on_off(&state) else {
                eprintln!("eq limiter: expected on|off, got '{state}'");
                return EXIT_USAGE;
            };
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.limiter_enabled = on;
            render(app.dsp_set(&s), json)
        }
        EqCommand::Balance { value, json } => {
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.balance = value.clamp(-1.0, 1.0);
            render(app.dsp_set(&s), json)
        }
        EqCommand::Mono { state, json } => {
            let Some(on) = parse_on_off(&state) else {
                eprintln!("eq mono: expected on|off, got '{state}'");
                return EXIT_USAGE;
            };
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.mono = on;
            render(app.dsp_set(&s), json)
        }
        EqCommand::Crossfeed { preset, json } => {
            let Some(id) = parse_crossfeed(&preset) else {
                eprintln!("eq crossfeed: expected off|default|cmoy|jmeier, got '{preset}'");
                return EXIT_USAGE;
            };
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.crossfeed_preset = id;
            render(app.dsp_set(&s), json)
        }
        EqCommand::Speed { rate, json } => {
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.speed = rate.clamp(0.5, 2.0);
            render(app.dsp_set(&s), json)
        }
        EqCommand::Pitch { semitones, json } => {
            let Ok((_, mut s)) = app.dsp_get_raw() else {
                return 1;
            };
            s.pitch_semitones = semitones.clamp(-12.0, 12.0);
            render(app.dsp_set(&s), json)
        }
        EqCommand::Param { command } => dispatch_param_eq(app, command),
        EqCommand::Preset { command } => match command {
            EqPresetCommand::List { json } => render(app.eq_preset_list(), json),
            EqPresetCommand::Save { name, json } => render(app.eq_preset_save(&name), json),
            EqPresetCommand::Load { name, json } => render(app.eq_preset_load(&name), json),
            EqPresetCommand::Delete { name, json } => render(app.eq_preset_delete(&name), json),
        },
        EqCommand::ImportAutoeq { name, file, json } => {
            let Ok(text) = std::fs::read_to_string(&file) else {
                eprintln!("error: failed to read AutoEQ file '{file}'");
                return 1;
            };
            render(app.eq_import_autoeq(&name, &text), json)
        }
    }
}

fn dispatch_speed(app: &App, rate: Option<f64>, json: bool) -> i32 {
    let Ok((payload, mut s)) = app.dsp_get_raw() else {
        return 1;
    };
    match rate {
        Some(r) => {
            s.speed = r.clamp(0.5, 2.0);
            render(app.dsp_set(&s), json)
        }
        None => render(
            Ok(Outcome::confirm(payload, Some(format!("{:.2}x", s.speed)))),
            json,
        ),
    }
}

fn dispatch_param_eq(app: &App, command: ParamEqCommand) -> i32 {
    let Ok((payload, mut s)) = app.dsp_get_raw() else {
        return 1;
    };
    match command {
        ParamEqCommand::List { json } => {
            let text = if s.parametric_bands.is_empty() {
                format!(
                    "parametric={} (no bands)",
                    if s.parametric_enabled { "on" } else { "off" }
                )
            } else {
                let mut lines = vec![format!(
                    "parametric={} ({} bands)",
                    if s.parametric_enabled { "on" } else { "off" },
                    s.parametric_bands.len()
                )];
                for (i, b) in s.parametric_bands.iter().enumerate() {
                    lines.push(format!(
                        "  [{i}] type={} freq={:.1}Hz gain={:+.1}dB q={:.3} enabled={}",
                        b.filter_type, b.frequency_hz, b.gain_db, b.q, b.enabled
                    ));
                }
                lines.join("\n")
            };
            render(Ok(Outcome::confirm(payload, Some(text))), json)
        }
        ParamEqCommand::On { json } => {
            s.parametric_enabled = true;
            render(app.dsp_set(&s), json)
        }
        ParamEqCommand::Off { json } => {
            s.parametric_enabled = false;
            render(app.dsp_set(&s), json)
        }
        ParamEqCommand::Add {
            filter_type,
            freq,
            gain_db,
            q,
            json,
        } => {
            s.parametric_bands.push(kanariv_ipc::ParametricBand {
                filter_type,
                frequency_hz: freq.clamp(20.0, 20000.0),
                q: q.clamp(0.1, 20.0),
                gain_db: gain_db.clamp(-24.0, 24.0),
                enabled: true,
            });
            s.parametric_enabled = true;
            render(app.dsp_set(&s), json)
        }
        ParamEqCommand::Remove { index, json } => {
            if index >= s.parametric_bands.len() {
                eprintln!("eq param remove: index {index} out of range");
                return EXIT_USAGE;
            }
            s.parametric_bands.remove(index);
            render(app.dsp_set(&s), json)
        }
        ParamEqCommand::Clear { json } => {
            s.parametric_bands.clear();
            s.parametric_enabled = false;
            render(app.dsp_set(&s), json)
        }
    }
}

fn dispatch_device(app: &App, command: DeviceCommand) -> i32 {
    match command {
        DeviceCommand::List { json } => render(app.device_list(), json),
        DeviceCommand::Set { id, json } => render(app.device_set(&id), json),
        DeviceCommand::Test { id, tone, json } => {
            render(app.device_test(id.as_deref(), tone), json)
        }
    }
}

fn dispatch_playlist(app: &App, command: PlaylistCommand) -> i32 {
    match command {
        PlaylistCommand::List { json } => render(app.playlist_list(), json),
        PlaylistCommand::Tracks { pid, json } => render(app.playlist_tracks(pid), json),
        PlaylistCommand::Create { name, smart, json } => render(
            app.playlist_create(&name, smart.as_deref().unwrap_or("")),
            json,
        ),
        PlaylistCommand::Add {
            pid,
            ids,
            paths,
            recursive,
            json,
        } => render_batch(&app.playlist_add(pid, &ids, &paths, recursive), json),
        PlaylistCommand::Remove {
            pid,
            track_id,
            json,
        } => render(app.playlist_remove(pid, track_id), json),
        PlaylistCommand::Reorder {
            pid,
            from,
            to,
            json,
        } => render(app.playlist_reorder(pid, from, to), json),
        PlaylistCommand::Load {
            pid,
            play,
            replace,
            json,
        } => render(app.playlist_load(pid, play, replace), json),
        PlaylistCommand::Save { name, queue, json } => {
            render(app.playlist_save(&name, queue), json)
        }
        PlaylistCommand::Delete { pid, json } => render(app.playlist_delete(pid), json),
        PlaylistCommand::Rename { pid, name, json } => {
            render(app.playlist_rename(pid, &name), json)
        }
        // Export declares no --json flag; the C++ dispatcher always passes false.
        PlaylistCommand::Export { pid, path, format } => {
            render_batch(&app.playlist_export(pid, &path, &format), false)
        }
        PlaylistCommand::Import { path, name, json } => {
            let name = name.as_deref().filter(|name| !name.is_empty());
            render(app.playlist_import(&path, name), json)
        }
    }
}

fn dispatch_library(app: &App, command: LibraryCommand) -> i32 {
    match command {
        LibraryCommand::Scan {
            path,
            full_hash,
            json,
        } => render(app.library_scan(path.as_deref(), full_hash), json),
        LibraryCommand::Analyze {
            reanalyze,
            library,
            json,
        } => render(
            app.library_analyze(reanalyze, (library != 0).then_some(library)),
            json,
        ),
        LibraryCommand::Search { query, limit, json } => library_search(app, &query, limit, json),
        LibraryCommand::Stats {
            top_tracks,
            top_albums,
            top_genres,
            top_artists,
            since_days,
            queues,
            playlists,
            json,
        } => {
            if json && (!queues.is_empty() || !playlists.is_empty()) {
                eprintln!("library stats: --json takes no --queue or --playlist");
                return EXIT_USAGE;
            }
            let since_ms = since_days.filter(|&d| d > 0).and_then(|days| {
                let now_ms = std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .ok()?
                    .as_millis() as i64;
                Some(now_ms.saturating_sub(i64::from(days) * 86_400_000))
            });
            let report = app.library_stats(&app::LibraryStatsQuery {
                top_tracks: (top_tracks >= 0).then_some(top_tracks),
                top_albums: (top_albums > 0).then_some(top_albums),
                top_genres: (top_genres > 0).then_some(top_genres),
                top_artists: (top_artists > 0).then_some(top_artists),
                since_ms,
                queues: &queues,
                playlists: &playlists,
            });
            match report {
                Err(err) => render_error(&err),
                Ok(report) => render_batch(&report, json),
            }
        }
        LibraryCommand::Add {
            path,
            recursive,
            json,
        } => render(app.library_add(&path, recursive), json),
        LibraryCommand::Remove { id, json } => render(app.library_remove(&id), json),
        LibraryCommand::List {
            query,
            sort,
            order,
            columns,
            artist,
            album,
            genre,
            rating,
            limit,
            offset,
            json,
        } => {
            let rating = (rating > 0).then_some(rating);
            render_with_columns(
                app.library_list(
                    &query, limit, offset, &sort, &order, &artist, &album, &genre, rating,
                ),
                json,
                &columns,
            )
        }
        LibraryCommand::Favorites {
            min_rating,
            limit,
            json,
        } => render(app.library_favorites(min_rating, limit), json),
        LibraryCommand::Duplicates { json } => render(app.library_duplicates(), json),
        LibraryCommand::Maintenance {
            action,
            library,
            dry_run,
            json,
        } => render(app.library_maintenance(&action, dry_run, library), json),
        LibraryCommand::Export { path, json } => render(app.library_export(&path), json),
        LibraryCommand::Import { path, json } => render(app.library_import(&path), json),
    }
}

/// `detail::runLibrary` search branch: the formatter prints the table with the
/// query highlighted, and the outcome line is ignored.
fn library_search(app: &App, query: &str, limit: i32, as_json: bool) -> i32 {
    let outcome = match app.library_search(query, limit) {
        Ok(outcome) => outcome,
        Err(err) => return render_error(&err),
    };
    let Some(payload) = outcome.payload else {
        return 0;
    };
    let opts = RenderOpts {
        columns: "",
        needle: query,
    };
    if as_json {
        output::print_json(&payload);
    } else {
        output::print_payload_with(&payload, 0, use_color(), &opts);
    }
    0
}

fn dispatch_tag(app: &App, command: TagCommand) -> i32 {
    match command {
        TagCommand::Edit {
            id,
            field,
            value,
            json,
        } => render(app.tag_edit(&id, &field, &value), json),
        TagCommand::Cover {
            id,
            image,
            clear,
            json,
        } => {
            let img = if clear {
                ""
            } else {
                image.as_deref().unwrap_or("")
            };
            render(app.tag_set_cover(&id, img), json)
        }
        TagCommand::Get {
            id,
            field,
            out,
            json,
        } => tag_get(app, &id, field.as_deref(), &out, json),
        TagCommand::Batch {
            file,
            dry_run,
            json,
        } => tag_batch(app, &file, dry_run, json),
    }
}

fn dispatch_track(app: &App, command: TrackCommand) -> i32 {
    match command {
        TrackCommand::Rate { id, rating, json } => render(app.track_rate(&id, rating), json),
    }
}

/// `detail::runLyrics`: `set` reads its text or file, `get` owns the live
/// stream and the `--out` write, and both of those decide their own exit code
/// instead of going through the shared outcome renderer.
fn dispatch_lyrics(app: &App, command: &LyricsCommand) -> i32 {
    match command {
        LyricsCommand::Set {
            text,
            synced,
            file,
            source,
            track,
            json,
        } => {
            // A `--file` wins over the positional text and forces synced: an
            // .lrc file is time-coded by definition.
            if let Some(path) = file.as_deref().filter(|path| !path.is_empty()) {
                let Ok(bytes) = std::fs::read(path) else {
                    eprintln!("lyrics set: cannot open file '{path}'");
                    return 1;
                };
                return render(
                    app.lyrics_set(
                        String::from_utf8_lossy(&bytes).into_owned(),
                        true,
                        source,
                        track_arg(track.as_deref()),
                    ),
                    *json,
                );
            }
            let body = text.clone().unwrap_or_default();
            if body.is_empty() {
                eprintln!("lyrics set: provide TEXT or --file <path>");
                return EXIT_USAGE;
            }
            render(
                app.lyrics_set(body, *synced, source, track_arg(track.as_deref())),
                *json,
            )
        }
        LyricsCommand::Get {
            track,
            out,
            live,
            json,
        } => {
            let outcome = match app.lyrics_get(track_arg(track.as_deref())) {
                Ok(outcome) => outcome,
                Err(err) => return render_error(&err),
            };
            let lyrics = outcome
                .payload
                .as_ref()
                .and_then(|payload| match &payload.reply {
                    Reply::Lyrics(lyrics) => Some((payload, lyrics)),
                    _ => None,
                });
            if *live {
                let Some((_, lyrics)) = lyrics else {
                    eprintln!("lyrics get --live: no lyrics data");
                    return 1;
                };
                let stop = crate::live::StopFlag::install();
                let mut session = client::Session::new(&app.config().socket_path);
                return crate::live::lyrics_live(&mut session, lyrics, use_color(), &stop);
            }
            if let Some((payload, lyrics)) = lyrics {
                if let Some(path) = out.as_deref().filter(|path| !path.is_empty()) {
                    // The write wins over --json: the C++ returns before either
                    // renderer runs, so `--out --json` prints this human line.
                    let Ok(()) = std::fs::write(path, &lyrics.lrc_text) else {
                        eprintln!("lyrics get: cannot write to file '{path}'");
                        return 1;
                    };
                    println!("Wrote lyrics ({} bytes) to {}", lyrics.lrc_text.len(), path);
                    return 0;
                }
                if *json {
                    // `ipc::toJson(res).dump()`: compact, unlike the frontend JSON.
                    println!(
                        "{}",
                        serde_json::to_string(&payload.json).unwrap_or_default()
                    );
                    return 0;
                }
            }
            render_outcome(&outcome, *json)
        }
        LyricsCommand::Remove { track, json } => {
            render(app.lyrics_remove(track_arg(track.as_deref())), *json)
        }
    }
}

/// An empty `--track` means "not given", which is how the C++ option defaults.
fn track_arg(track: Option<&str>) -> Option<&str> {
    track.filter(|token| !token.is_empty())
}

fn dispatch_history(app: &App, command: &HistoryCommand) -> i32 {
    match *command {
        HistoryCommand::List { limit, json } => render(app.history_list(limit), json),
        HistoryCommand::Clear { json } => render(app.history_clear(), json),
    }
}

fn dispatch_bookmark(app: &App, command: BookmarkCommand) -> i32 {
    match command {
        BookmarkCommand::Add {
            time,
            note,
            track,
            json,
        } => {
            let position = match time.as_deref() {
                None | Some("") => None,
                Some(text) => match parse::parse_time(text) {
                    Ok(seconds) => Some(seconds),
                    Err(message) => {
                        eprintln!(
                            "bookmark add: '{text}': {message} (expected mm:ss, hh:mm:ss, or seconds)"
                        );
                        return EXIT_USAGE;
                    }
                },
            };
            render(
                app.bookmark_add(position, &note, (track > 0).then_some(track)),
                json,
            )
        }
        BookmarkCommand::List { track, json } => {
            render(app.bookmark_list((track > 0).then_some(track)), json)
        }
        BookmarkCommand::Remove { id, json } => render(app.bookmark_remove(id), json),
        BookmarkCommand::Goto { id, json } => render(app.bookmark_goto(id), json),
    }
}

/// `detail::runTags` get branch: the whole record, or one field as text (or
/// single-key JSON), or cover art written to a file.
fn tag_get(app: &App, id: &str, field: Option<&str>, out: &str, as_json: bool) -> i32 {
    let Some(field) = field.filter(|field| !field.is_empty()) else {
        return render(app.tag_get(id, false), as_json);
    };
    if !app::is_tag_field(field) {
        eprintln!(
            "tag get: unknown field '{field}' (expected one of \
             title|artist|album|album_artist|genre|year|track_number|disc_number|cover)"
        );
        return EXIT_USAGE;
    }
    let value = match app.tag_value(id, field) {
        Ok(value) => value,
        Err(err) => return render_error(&err),
    };
    if out.is_empty() || field != "cover" {
        if as_json {
            println!("{}", value.json);
        } else {
            println!("{}", value.value);
        }
        return 0;
    }
    let bytes = match crate::base64::decode(&value.value) {
        Ok(bytes) => bytes,
        Err(err) => return render_error(&err),
    };
    if std::fs::write(out, &bytes).is_err() {
        return render_error(&Error::io(format!("tag get: cannot open output '{out}'")));
    }
    println!("Wrote cover art ({} bytes) to {out}", bytes.len());
    0
}

/// `detail::runTags` batch branch: the file grammar, then the per-entry report
/// the shell prints itself instead of going through the formatter.
fn tag_batch(app: &App, file: &str, dry_run: bool, as_json: bool) -> i32 {
    let Ok(bytes) = std::fs::read(file) else {
        eprintln!("tag batch: cannot open file '{file}'");
        return 1;
    };
    let content = String::from_utf8_lossy(&bytes).into_owned();
    let entries = match parse::parse_tag_batch(&content) {
        parse::TagBatchFile::Entries(entries) => entries,
        parse::TagBatchFile::NotArray => {
            return render_error(&Error::invalid_arg(
                "tag batch: JSON must be an array of entries",
            ));
        }
        parse::TagBatchFile::InvalidJson(detail) => {
            return render_error(&Error::invalid_arg(format!(
                "tag batch: invalid JSON: {detail}"
            )));
        }
        parse::TagBatchFile::Malformed(line) => {
            eprintln!("tag batch: malformed line (expected id|field|value): {line}");
            return EXIT_USAGE;
        }
    };
    if entries.is_empty() {
        eprintln!("tag batch: no entries found in '{file}'");
        return 1;
    }
    let payload = match app.tag_batch_edit(entries, dry_run) {
        Ok(payload) => payload,
        Err(err) => return render_error(&err),
    };
    let Reply::TagBatchEditResult {
        succeeded,
        failed,
        results,
    } = &payload.reply
    else {
        eprintln!("tag batch: unexpected result type");
        return 1;
    };
    if as_json {
        // `ipc::toJson(res).dump()`: compact, unlike the pretty frontend JSON.
        println!(
            "{}",
            serde_json::to_string(&payload.json).unwrap_or_default()
        );
        return 0;
    }
    println!("Tag batch: {succeeded} succeeded, {failed} failed");
    for entry in results {
        let target = entry.id.map_or_else(
            || entry.path.clone().unwrap_or_else(|| "?".to_string()),
            |id| id.to_string(),
        );
        let state = if entry.ok { "OK" } else { "FAIL" };
        let detail = if entry.ok { "" } else { &entry.error };
        println!("  [{target}] {}={state} {detail}", entry.field);
    }
    i32::from(*failed > 0)
}

fn render_batch(report: &BatchReport, as_json: bool) -> i32 {
    if !report.err.is_empty() {
        eprintln!("{}", report.err);
    }
    if as_json {
        if let Some(json) = &report.json {
            output::print_json_value(json);
        }
        return report.exit_code;
    }
    if !report.out.is_empty() {
        println!("{}", report.out);
    }
    report.exit_code
}

fn dispatch_queue(app: &App, command: QueueCommand) -> i32 {
    match command {
        QueueCommand::List { json } | QueueCommand::Queues { json } => {
            render(app.queue_list(), json)
        }
        QueueCommand::Tracks { order, queue, json } => match app.queue_tracks(&order, queue) {
            Err(err) => render_error(&err),
            Ok((payload, highlight)) => {
                if json {
                    output::print_json(&payload);
                } else {
                    output::print_payload(&payload, highlight, use_color());
                }
                0
            }
        },
        QueueCommand::Switch { qid, json } => render(app.queue_switch(qid), json),
        QueueCommand::Create { name, json } => render(app.queue_create(&name), json),
        QueueCommand::Delete { qid, json } => render(app.queue_delete(qid), json),
        QueueCommand::Add {
            paths,
            id,
            search,
            recursive,
            playlist,
            replace,
            json,
        } => match app.queue_add(&paths, &id, search, playlist, replace, recursive) {
            Err(err) => render_error(&err),
            Ok(report) => render_batch(&report, json),
        },
        QueueCommand::Remove {
            paths,
            id,
            pos,
            recursive,
            json,
        } => match app.queue_remove(&id, &pos, &paths, recursive) {
            Err(err) => render_error(&err),
            Ok(report) => render_batch(&report, json),
        },
        QueueCommand::Move { from, to, json } => render(app.queue_move(from, to), json),
        QueueCommand::Jump { id, json } => render(app.queue_jump(id), json),
        QueueCommand::Clear { json } => render(app.queue_clear(), json),
        QueueCommand::Shuffle { mode, json } => render(app.queue_shuffle(mode.as_deref()), json),
        QueueCommand::Repeat { mode, json } => render(app.queue_repeat(mode.as_deref()), json),
    }
}

fn render(result: Result<Outcome>, as_json: bool) -> i32 {
    match result {
        Ok(outcome) => render_outcome(&outcome, as_json),
        Err(err) => render_error(&err),
    }
}

/// `detail::render(res, asJson, columns)`: the only command with a column
/// allowlist is `library list`.
fn render_with_columns(result: Result<Outcome>, as_json: bool, columns: &str) -> i32 {
    match result {
        Ok(outcome) => render_outcome_with(
            &outcome,
            as_json,
            &RenderOpts {
                columns,
                needle: "",
            },
        ),
        Err(err) => render_error(&err),
    }
}

fn render_outcome(outcome: &Outcome, as_json: bool) -> i32 {
    render_outcome_with(outcome, as_json, &RenderOpts::default())
}

fn render_outcome_with(outcome: &Outcome, as_json: bool, opts: &RenderOpts) -> i32 {
    if outcome.failed {
        if let Some(line) = &outcome.line {
            eprintln!("{line}");
        }
        return 1;
    }
    if outcome.quiet && !as_json {
        return 0;
    }
    if as_json {
        if let Some(payload) = &outcome.payload {
            output::print_json(payload);
            return 0;
        }
    }
    if let Some(line) = &outcome.line {
        if outcome.to_stderr {
            eprintln!("{line}");
        } else {
            println!("{line}");
        }
        return 0;
    }
    if let Some(payload) = &outcome.payload {
        output::print_payload_with(payload, 0, use_color(), opts);
    }
    0
}

fn render_error(err: &Error) -> i32 {
    eprintln!("{}", err.render());
    err.exit_code()
}

fn use_color() -> bool {
    if std::env::var_os("NO_COLOR").is_some() {
        return false;
    }
    std::io::stdout().is_terminal()
}

fn print_root_help() -> i32 {
    let mut command = Cli::command();
    let _ = command.print_help();
    println!();
    0
}

fn print_group_help(group: &str) -> i32 {
    let mut command = Cli::command();
    if let Some(sub) = command.find_subcommand_mut(group) {
        let _ = sub.print_help();
        println!();
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_state_changing_commands_persist_defaults() {
        assert!(is_mutating(&Command::Start { foreground: false }));
        assert!(is_mutating(&Command::Config {
            command: Some(ConfigCommand::Set {
                key: "logLevel".into(),
                value: "1".into(),
            }),
        }));
        assert!(is_mutating(&Command::Config {
            command: Some(ConfigCommand::Reset {
                key: None,
                json: false
            }),
        }));
        assert!(is_mutating(&Command::Device {
            command: Some(DeviceCommand::Set {
                id: "auto".into(),
                json: false,
            }),
        }));
        assert!(is_mutating(&Command::Queue {
            command: Some(QueueCommand::Shuffle {
                mode: None,
                json: false,
            }),
        }));
        // `isMutating` lists add/remove/move alongside the rest.
        assert!(is_mutating(&Command::Queue {
            command: Some(QueueCommand::Add {
                paths: vec![],
                id: "1".into(),
                search: false,
                recursive: false,
                playlist: 0,
                replace: false,
                json: false,
            }),
        }));
        assert!(is_mutating(&Command::Queue {
            command: Some(QueueCommand::Remove {
                paths: vec![],
                id: "1".into(),
                pos: String::new(),
                recursive: false,
                json: false,
            }),
        }));
        assert!(is_mutating(&Command::Queue {
            command: Some(QueueCommand::Move {
                from: 0,
                to: 1,
                json: false,
            }),
        }));

        assert!(!is_mutating(&Command::Shutdown));
        assert!(!is_mutating(&Command::Pause { json: false }));
        assert!(!is_mutating(&Command::Status(StatusArgs {
            json: false,
            watch: false,
            follow: false,
            interval: 1000,
        })));
        assert!(!is_mutating(&Command::Config {
            command: Some(ConfigCommand::Get {
                key: "logLevel".into(),
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Config {
            command: Some(ConfigCommand::Export {
                path: "out.json".into(),
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Device {
            command: Some(DeviceCommand::List { json: false }),
        }));
        assert!(!is_mutating(&Command::Queue {
            command: Some(QueueCommand::Tracks {
                order: "playback".into(),
                queue: None,
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Queue { command: None }));
    }

    #[test]
    fn playlist_and_library_mutations_persist_defaults() {
        assert!(is_mutating(&Command::Playlist {
            command: Some(PlaylistCommand::Create {
                name: "mix".into(),
                smart: None,
                json: false,
            }),
        }));
        assert!(is_mutating(&Command::Playlist {
            command: Some(PlaylistCommand::Import {
                path: "mix.m3u".into(),
                name: None,
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Playlist {
            command: Some(PlaylistCommand::Save {
                name: "mix".into(),
                queue: None,
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Playlist {
            command: Some(PlaylistCommand::Export {
                pid: 1,
                path: "out.m3u".into(),
                format: "m3u".into(),
            }),
        }));
        assert!(!is_mutating(&Command::Playlist {
            command: Some(PlaylistCommand::List { json: false }),
        }));
        assert!(!is_mutating(&Command::Playlist { command: None }));

        assert!(is_mutating(&Command::Library {
            command: Some(LibraryCommand::Scan {
                path: None,
                full_hash: false,
                json: false,
            }),
        }));
        assert!(is_mutating(&Command::Library {
            command: Some(LibraryCommand::Remove {
                id: "7".into(),
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Library {
            command: Some(LibraryCommand::Search {
                query: "song".into(),
                limit: 50,
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Library {
            command: Some(LibraryCommand::Stats {
                top_tracks: -1,
                top_albums: 0,
                top_genres: 0,
                top_artists: 0,
                since_days: None,
                queues: Vec::new(),
                playlists: Vec::new(),
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Library { command: None }));

        assert!(is_mutating(&Command::Tag {
            command: Some(TagCommand::Edit {
                id: "3".into(),
                field: "title".into(),
                value: "New".into(),
                json: false,
            }),
        }));
        assert!(is_mutating(&Command::Tag {
            command: Some(TagCommand::Batch {
                file: "entries.txt".into(),
                dry_run: true,
                json: false,
            }),
        }));
        assert!(is_mutating(&Command::Track {
            command: Some(TrackCommand::Rate {
                id: "3".into(),
                rating: 4,
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Tag {
            command: Some(TagCommand::Get {
                id: "3".into(),
                field: None,
                out: String::new(),
                json: false,
            }),
        }));
        assert!(!is_mutating(&Command::Tag { command: None }));
        assert!(!is_mutating(&Command::Track { command: None }));
    }

    #[test]
    fn preview_is_not_mutating() {
        assert!(!is_mutating(&Command::Preview {
            file: Some("clip.wav".into()),
            stop: false,
            seek: None,
            keep_playing: false,
        }));
        assert!(!is_mutating(&Command::Preview {
            file: None,
            stop: true,
            seek: None,
            keep_playing: false,
        }));
    }
}
