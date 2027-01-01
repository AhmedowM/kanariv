//! Playback/queue handlers, mirroring `kanariv::app`.
//!
//! Rendering stays out of here: handlers return payload + optional line,
//! exactly like the C++ `Outcome` contract.

use std::fmt::Write as _;
use std::thread;
use std::time::Duration;

use serde_json::Value;

use crate::batch::BatchReport;
use crate::client::{self, deadline_for};
use crate::config::Config;
use crate::error::{Error, Result, StatusCode};
use crate::ipc::{
    Command, ConfigValue, Payload, RepeatMode, Reply, Status, TagBatchEditEntry, Track,
};
use crate::outcome::Outcome;

pub struct App {
    config: Config,
}

/// Options for `App::library_stats`.
#[derive(Debug, Default)]
pub struct LibraryStatsQuery<'a> {
    pub top_tracks: Option<i32>,
    pub top_albums: Option<i32>,
    pub top_genres: Option<i32>,
    pub top_artists: Option<i32>,
    pub since_ms: Option<i64>,
    pub queues: &'a [String],
    pub playlists: &'a [i64],
}

impl App {
    #[must_use]
    pub fn new(config: Config) -> Self {
        Self { config }
    }

    #[must_use]
    pub fn config(&self) -> &Config {
        &self.config
    }

    fn send(&self, command: &Command) -> Result<Payload> {
        client::send(&self.config.socket_path, command, deadline_for(command))
    }

    fn send_play(&self, command: &Command) -> Result<Payload> {
        match self.send(command) {
            Err(err) if err.code == StatusCode::State && err.message == "daemon not running" => {
                // Autostart, then retry once. A failed start still retries so
                // the user sees the real daemon error ("empty queue", etc.).
                let _ = crate::daemon::start(&self.config, false);
                self.send(command)
            }
            other => other,
        }
    }

    fn confirm(&self, command: &Command, line: Option<String>) -> Result<Outcome> {
        Ok(Outcome::confirm(self.send(command)?, line))
    }

    pub fn status(&self) -> Result<Outcome> {
        self.confirm(&Command::StatusReq, None)
    }

    pub fn info(&self) -> Result<Outcome> {
        self.confirm(&Command::Info, None)
    }

    pub fn dsp_get_raw(&self) -> Result<(Payload, kanariv_ipc::DspSettingsData)> {
        let payload = self.send(&Command::DspGet)?;
        let settings = match payload.reply {
            Reply::DspSettings(ref s) => s.clone(),
            _ => kanariv_ipc::DspSettingsData::default(),
        };
        Ok((payload, settings))
    }

    pub fn dsp_set(&self, s: &kanariv_ipc::DspSettingsData) -> Result<Outcome> {
        let cmd = Command::DspSet {
            eq_enabled: s.eq_enabled,
            limiter_enabled: s.limiter_enabled,
            preamp_db: s.preamp_db,
            gains_db: s.gains_db,
            balance: s.balance,
            mono: s.mono,
            crossfeed_preset: s.crossfeed_preset,
            speed: s.speed,
            pitch_semitones: s.pitch_semitones,
            parametric_enabled: s.parametric_enabled,
            parametric_bands: s.parametric_bands.clone(),
        };
        let payload = self.send(&cmd)?;
        Ok(Outcome::confirm(payload, Some(format_dsp_line(s))))
    }

    pub fn eq_import_autoeq(&self, name: &str, text: &str) -> Result<Outcome> {
        let cmd = Command::EqImportAutoEq {
            name: name.to_string(),
            text: text.to_string(),
            apply_now: true,
        };
        let payload = self.send(&cmd)?;
        let line = match &payload.reply {
            Reply::DspSettings(s) => format_dsp_line(s),
            _ => format!("Imported AutoEQ '{name}'"),
        };
        Ok(Outcome::confirm(payload, Some(line)))
    }

    pub fn library_duplicates(&self) -> Result<Outcome> {
        let payload = self.send(&Command::LibraryDuplicates)?;
        let line = match &payload.reply {
            Reply::DuplicatesResult(d) => format!("{} duplicate group(s)", d.groups.len()),
            _ => "OK".to_string(),
        };
        Ok(Outcome::confirm(payload, Some(line)))
    }

    pub fn waveform(&self, path: Option<String>, buckets: i32) -> Result<Outcome> {
        let payload = self.send(&Command::WaveformGet { path, buckets })?;
        let line = match &payload.reply {
            Reply::WaveformData(wf) => {
                const BLOCKS: [char; 8] = ['▁', '▂', '▃', '▄', '▅', '▆', '▇', '█'];
                let spark: String = wf
                    .peaks
                    .iter()
                    .map(|&p| {
                        let idx = ((usize::from(p) * 7) / 255).min(7);
                        BLOCKS[idx]
                    })
                    .collect();
                format!(
                    "{}\n{}  (frames={} peak={:.3})",
                    wf.path, spark, wf.total_frames, wf.global_peak
                )
            }
            _ => String::new(),
        };
        Ok(Outcome::confirm(payload, Some(line)))
    }

    pub fn eq_preset_list(&self) -> Result<Outcome> {
        let payload = self.send(&Command::EqPresetList)?;
        let line = match &payload.reply {
            Reply::EqPresets(list) if list.is_empty() => "(no presets saved)".to_string(),
            Reply::EqPresets(list) => list
                .iter()
                .map(|p| format!("{}\t{}", p.name, p.bands_json))
                .collect::<Vec<_>>()
                .join("\n"),
            _ => String::new(),
        };
        Ok(Outcome::confirm(payload, Some(line)))
    }

    pub fn eq_preset_save(&self, name: &str) -> Result<Outcome> {
        let (_, cur) = self.dsp_get_raw()?;
        let bands_json = serde_json::to_string(&cur.gains_db).unwrap_or_else(|_| "[]".to_string());
        let payload = self.send(&Command::EqPresetSave {
            name: name.to_string(),
            bands_json,
        })?;
        Ok(Outcome::confirm(
            payload,
            Some(format!("saved preset '{name}'")),
        ))
    }

    pub fn eq_preset_load(&self, name: &str) -> Result<Outcome> {
        let payload = self.send(&Command::EqPresetLoad {
            name: name.to_string(),
        })?;
        let line = match &payload.reply {
            Reply::DspSettings(s) => format_dsp_line(s),
            _ => format!("loaded preset '{name}'"),
        };
        Ok(Outcome::confirm(payload, Some(line)))
    }

    pub fn eq_preset_delete(&self, name: &str) -> Result<Outcome> {
        let payload = self.send(&Command::EqPresetDelete {
            name: name.to_string(),
        })?;
        Ok(Outcome::confirm(
            payload,
            Some(format!("deleted preset '{name}'")),
        ))
    }
}

pub fn format_dsp_line(s: &kanariv_ipc::DspSettingsData) -> String {
    let cf = match s.crossfeed_preset {
        1 => "default",
        2 => "cmoy",
        3 => "jmeier",
        _ => "off",
    };
    let bands = s
        .gains_db
        .iter()
        .map(|g| format!("{g:+.1}"))
        .collect::<Vec<_>>()
        .join(" ");
    let pitch_str = if s.pitch_semitones.abs() > 1e-4 {
        format!(" pitch={:+.1}st", s.pitch_semitones)
    } else {
        String::new()
    };
    format!(
        "eq={} limiter={} preamp={:+.1}dB balance={:+.2} mono={} crossfeed={} speed={:.2}x{} param={}({}) bands=[{}]",
        if s.eq_enabled { "on" } else { "off" },
        if s.limiter_enabled { "on" } else { "off" },
        s.preamp_db,
        s.balance,
        if s.mono { "on" } else { "off" },
        cf,
        s.speed,
        pitch_str,
        if s.parametric_enabled { "on" } else { "off" },
        s.parametric_bands.len(),
        bands
    )
}

impl App {
    pub fn preview(&self, file: &str) -> Result<Outcome> {
        let _ = self.send_play(&Command::Preview {
            file: file.to_string(),
            stop: false,
            seek_sec: None,
        })?;
        Ok(Outcome::ok(None, Some(format!("previewing {file}"))))
    }

    pub fn preview_stop(&self) -> Result<Outcome> {
        let _ = self.send(&Command::Preview {
            file: String::new(),
            stop: true,
            seek_sec: None,
        })?;
        Ok(Outcome::ok(None, Some("preview stopped".to_string())))
    }

    pub fn preview_seek(&self, seconds: f64) -> Result<Outcome> {
        let _ = self.send(&Command::Preview {
            file: String::new(),
            stop: false,
            seek_sec: Some(seconds),
        })?;
        Ok(Outcome::ok(
            None,
            Some(format!("preview seeked to {seconds:.1}s")),
        ))
    }

    pub fn library_export(&self, path: &str) -> Result<Outcome> {
        self.confirm(
            &Command::LibraryExport {
                path: path.to_string(),
            },
            Some(format!("Exported library to {path}")),
        )
    }

    pub fn library_import(&self, path: &str) -> Result<Outcome> {
        self.confirm(
            &Command::LibraryImport {
                path: path.to_string(),
            },
            Some(format!("Imported library from {path}")),
        )
    }

    pub fn tag_set_cover(&self, id: &str, image_path: &str) -> Result<Outcome> {
        let (track_id, path) = if let Some(parsed) = crate::parse::parse_id(id) {
            (Some(parsed), None)
        } else {
            (None, Some(id.to_string()))
        };
        self.confirm(
            &Command::TagSetCover {
                id: track_id,
                path,
                image_path: image_path.to_string(),
            },
            Some(if image_path.is_empty() {
                "Cleared embedded cover art".to_string()
            } else {
                format!("Embedded cover art from {image_path}")
            }),
        )
    }

    pub fn set_volume(
        &self,
        level: Option<f32>,
        mute: Option<bool>,
        delta_pct: Option<i32>,
    ) -> Result<Outcome> {
        Ok(Outcome::confirm(
            self.send(&Command::VolumeSet {
                level,
                mute,
                delta_pct,
            })?,
            None,
        ))
    }

    /// `App::playFiles`: the queue the daemon just built answers as a status, and
    /// says whether it survives the session.
    pub fn play_files(&self, files: &[String], save: bool) -> Result<Outcome> {
        let payload = self.send_play(&Command::PlayFiles {
            paths: files.to_vec(),
            save,
        })?;
        let line = payload.status().map(|status| {
            let who = track_who(status);
            if save {
                format!("Playing {who}")
            } else {
                format!("Playing {who} (temporary queue)")
            }
        });
        Ok(Outcome::confirm(payload, line))
    }

    pub fn play(&self) -> Result<Outcome> {
        let (was_paused, was_stopped, prior_pos, prior_track) = match self.send(&Command::StatusReq)
        {
            Ok(payload) => match payload.status() {
                Some(status) => (
                    status.is_paused(),
                    status.is_stopped(),
                    status.pos,
                    status.track_id,
                ),
                None => (false, false, 0.0, 0),
            },
            Err(_) => (false, false, 0.0, 0),
        };

        let mut payload = self.send_play(&Command::Play)?;
        let Some(status) = payload.status() else {
            return Ok(Outcome::confirm(payload, None));
        };

        // Session restore: the daemon may report the persisted position
        // while stopped. If it did not land near the saved point, seek once
        // and refresh the status before building the line.
        let mut restored = false;
        if was_stopped && prior_track != 0 && prior_pos > 0.0 && status.track_id == prior_track {
            restored = (prior_pos - 0.5..=prior_pos + 0.5).contains(&status.pos);
            if !restored && self.send(&Command::Seek { seconds: prior_pos }).is_ok() {
                if let Ok(fresh) = self.send(&Command::StatusReq) {
                    payload = fresh;
                }
                restored = true;
            }
        }

        let who = payload
            .status()
            .map_or_else(|| "unknown track".to_string(), track_who);
        let line = if was_paused || restored {
            format!("Resuming {who} from {}", format_clock(prior_pos))
        } else {
            format!("Playing {who}")
        };
        Ok(Outcome::confirm(payload, Some(line)))
    }

    pub fn pause(&self) -> Result<Outcome> {
        match self.send(&Command::Pause) {
            Err(err) if err.code == StatusCode::State && err.message == "not playing" => {
                Ok(Outcome::warn("pause: nothing playing"))
            }
            Err(err) => Err(err),
            Ok(payload) => {
                let who = payload
                    .status()
                    .map_or_else(|| "unknown track".to_string(), track_who);
                let pos = payload.status().map_or(0.0, |status| status.pos);
                Ok(Outcome::confirm(
                    payload,
                    Some(format!("Paused {who} at {}", format_clock(pos))),
                ))
            }
        }
    }

    pub fn resume(&self) -> Result<Outcome> {
        match self.send(&Command::Resume) {
            Err(err) if err.code == StatusCode::State && err.message == "not paused" => {
                let probe = self.send(&Command::StatusReq);
                match probe {
                    Ok(payload) if payload.status().is_some_and(Status::is_playing) => {
                        Ok(Outcome::warn("resume: already playing"))
                    }
                    Ok(_) => self.play(),
                    Err(_) => Err(err),
                }
            }
            Err(err) => Err(err),
            Ok(payload) => {
                let who = payload
                    .status()
                    .map_or_else(|| "unknown track".to_string(), track_who);
                let at = payload.status().map_or(0.0, |status| status.pos);
                Ok(Outcome::confirm(
                    payload,
                    Some(format!("Resuming {who} from {}", format_clock(at))),
                ))
            }
        }
    }

    pub fn restart(&self) -> Result<Outcome> {
        let payload = self.send(&Command::Restart)?;
        let who = payload
            .status()
            .map_or_else(|| "unknown track".to_string(), track_who);
        Ok(Outcome::confirm(payload, Some(format!("Restarting {who}"))))
    }

    pub fn stop(&self) -> Result<Outcome> {
        self.confirm(&Command::Stop, Some("Stopped".to_string()))
    }

    pub fn next(&self) -> Result<Outcome> {
        let payload = match self.send(&Command::Next) {
            Err(err) if err.code == StatusCode::Busy => {
                thread::sleep(Duration::from_millis(50));
                self.send(&Command::Next)
            }
            other => other,
        };
        match payload {
            Err(err) if err.code == StatusCode::Busy => {
                Ok(Outcome::fail("next: engine busy, retry"))
            }
            Err(err) => Err(err),
            Ok(payload) => {
                let who = payload
                    .status()
                    .map_or_else(|| "unknown track".to_string(), track_who);
                Ok(Outcome::confirm(payload, Some(format!("Playing {who}"))))
            }
        }
    }

    pub fn prev(&self) -> Result<Outcome> {
        let payload = match self.send(&Command::Prev) {
            Err(err) if err.code == StatusCode::Busy => {
                thread::sleep(Duration::from_millis(50));
                self.send(&Command::Prev)
            }
            other => other,
        };
        match payload {
            Err(err) if err.code == StatusCode::Busy => {
                Ok(Outcome::fail("prev: engine busy, retry"))
            }
            Err(err) if err.code == StatusCode::NotFound && err.message == "at start" => {
                Ok(Outcome::warn("prev: at queue start"))
            }
            Err(err) => Err(err),
            Ok(payload) => {
                let who = payload
                    .status()
                    .map_or_else(|| "unknown track".to_string(), track_who);
                Ok(Outcome::confirm(payload, Some(format!("Playing {who}"))))
            }
        }
    }

    pub fn seek(&self, mut target: f64, relative: bool) -> Result<Outcome> {
        if relative {
            let position = self
                .send(&Command::StatusReq)
                .ok()
                .and_then(|payload| payload.status().map(|status| status.pos));
            target =
                position.map_or_else(|| target.max(0.0), |position| (position + target).max(0.0));
        }
        Ok(Outcome {
            payload: Some(self.send(&Command::Seek { seconds: target })?),
            line: None,
            to_stderr: false,
            failed: false,
            quiet: true,
        })
    }

    pub fn queue_list(&self) -> Result<Outcome> {
        self.confirm(&Command::QueueQueues, None)
    }

    pub fn queue_tracks(&self, order: &str, qid: Option<i64>) -> Result<(Payload, i64)> {
        let payload = self.send(&Command::QueueList {
            order: order.to_string(),
            qid,
        })?;
        let highlight = self
            .send(&Command::StatusReq)
            .ok()
            .and_then(|status| status.status().map(|status| status.track_id))
            .unwrap_or(0);
        Ok((payload, highlight))
    }

    pub fn queue_switch(&self, qid: i64) -> Result<Outcome> {
        self.confirm(
            &Command::QueueSwitch { qid },
            Some(format!("Switched to queue {qid}")),
        )
    }

    pub fn queue_create(&self, name: &str) -> Result<Outcome> {
        let payload = self.send(&Command::QueueCreate {
            name: name.to_string(),
        })?;
        let line = match &payload.reply {
            Reply::QueueCreated { id, name } => Some(format!("Created queue {id} '{name}'")),
            _ => None,
        };
        Ok(Outcome::confirm(payload, line))
    }

    pub fn queue_delete(&self, qid: i64) -> Result<Outcome> {
        self.confirm(
            &Command::QueueDelete { qid },
            Some(format!("Deleted queue {qid}")),
        )
    }

    pub fn queue_clear(&self) -> Result<Outcome> {
        self.confirm(&Command::QueueClear, Some("Queue cleared".to_string()))
    }

    pub fn queue_jump(&self, track_id: i64) -> Result<Outcome> {
        self.send_play(&Command::QueueJump { track_id })
            .map(|payload| Outcome::confirm(payload, None))
    }

    /// `App::queueRemove`. The queue is snapshotted in insertion order first, because
    /// every selector is resolved client-side against positions the daemon assigned, and
    /// the batch then sends discriminators (`#id:`/`#pos:`) rather than bare numbers.
    pub fn queue_remove(
        &self,
        id: &str,
        pos: &str,
        paths: &[String],
        recursive: bool,
    ) -> Result<BatchReport> {
        let has_id = !id.is_empty();
        let has_pos = !pos.is_empty();
        if let Some(err) = queue_remove_refusal(id, pos, paths) {
            return Ok(BatchReport::fail(err));
        }
        let listing = self.send(&Command::QueueList {
            order: "added".to_string(),
            qid: None,
        })?;
        let Reply::QueueTracks(tracks) = &listing.reply else {
            let mut report = BatchReport::default();
            report.out_block(&crate::output::render_payload(&listing, 0, false));
            return Ok(report);
        };
        let all: Vec<(usize, &kanariv_ipc::Track)> = tracks.iter().enumerate().collect();
        let mut report = BatchReport::default();
        let mut targets: Vec<(usize, i64)> = Vec::new();
        let mut hard_fail = false;
        if has_pos {
            let Some(parsed) = crate::parse::parse_id(pos) else {
                report.err_line(format!("queue remove: invalid number: {pos}"));
                report.exit_code = 1;
                return Ok(report);
            };
            if parsed < 0 || usize::try_from(parsed).unwrap_or(usize::MAX) >= all.len() {
                return Ok(BatchReport {
                    err: format!("queue remove: position out of range: {parsed}"),
                    exit_code: 1,
                    ..BatchReport::default()
                });
            }
            let index = usize::try_from(parsed).unwrap_or_default();
            targets.push((all[index].0, all[index].1.id));
        } else if has_id {
            let Some(parsed) = crate::parse::parse_id(id) else {
                report.err_line(format!("queue remove: invalid number: {id}"));
                report.exit_code = 1;
                return Ok(report);
            };
            targets.extend(
                all.iter()
                    .filter(|(_, t)| t.id == parsed)
                    .map(|(index, t)| (*index, t.id)),
            );
            if targets.is_empty() {
                return Ok(BatchReport {
                    err: format!("queue remove: track {parsed} is not in the queue"),
                    exit_code: 1,
                    ..BatchReport::default()
                });
            }
        } else {
            queue_remove_paths(
                paths,
                recursive,
                &all,
                &mut report,
                &mut targets,
                &mut hard_fail,
            );
        }
        // Descending, so an earlier removal never shifts a later `#pos:` target.
        targets.sort_by_key(|(index, _)| std::cmp::Reverse(*index));
        let selectors: Vec<String> = if has_id {
            targets.iter().map(|(_, id)| format!("#id:{id}")).collect()
        } else {
            targets
                .iter()
                .map(|(index, _)| format!("#pos:{index}"))
                .collect()
        };
        let mut removed = 0_usize;
        let mut removed_tracks = Vec::new();
        if !selectors.is_empty() {
            let res = self.send(&Command::QueueRemoveBatch { selectors })?;
            removed = print_remove_report(&res, &mut report);
            if let Reply::QueueRemoveReport { items } = &res.reply {
                removed_tracks.extend(
                    items
                        .iter()
                        .filter(|i| i.status == "removed")
                        .filter_map(|i| i.track.clone()),
                );
            }
        }
        report.json = kanariv_ipc::serialize::result(&Reply::QueueTracks(removed_tracks));
        report.exit_code = if removed == 0 {
            i32::from(!targets.is_empty() || hard_fail)
        } else {
            0
        };
        Ok(report)
    }

    pub fn queue_move(&self, from: usize, to: usize) -> Result<Outcome> {
        let payload = self.send(&Command::QueueMove { from, to })?;
        let count = match &payload.reply {
            Reply::QueueTracks(tracks) => tracks.len(),
            _ => 0,
        };
        Ok(Outcome::confirm(
            payload,
            Some(format!("Moved to position {to}. Queue: {count} tracks")),
        ))
    }

    /// `App::queueAdd`. The flag grammar is refused here before anything is sent, then
    /// exactly one of three shapes goes out: a playlist's ids, one query, or paths
    /// expanded client-side into a batch.
    pub fn queue_add(
        &self,
        paths: &[String],
        id: &str,
        search: bool,
        playlist: i64,
        replace: bool,
        recursive: bool,
    ) -> Result<BatchReport> {
        let has_id = !id.is_empty();
        let has_playlist = playlist != 0;
        if replace && !has_playlist {
            return Ok(BatchReport::fail("queue add: --replace needs --playlist"));
        }
        if has_playlist && (has_id || search || !paths.is_empty()) {
            return Ok(BatchReport::fail(
                "queue add: --playlist takes no PATH, --id, or --search",
            ));
        }
        if has_id && (!paths.is_empty() || search) {
            return Ok(BatchReport::fail(
                "queue add: --id takes no PATH or --search",
            ));
        }
        if search && paths.len() != 1 {
            return Ok(BatchReport::fail(
                "queue add: --search takes exactly one query",
            ));
        }
        if has_id && !crate::paths::is_numeric(id) {
            return Ok(BatchReport::fail(
                "queue add: --id needs a numeric library id",
            ));
        }
        if !has_id && !search && !has_playlist && paths.is_empty() {
            return Ok(BatchReport::fail(
                "queue add: need a PATH, --id ID, or --search QUERY",
            ));
        }
        let mut report = BatchReport::default();
        if replace {
            self.send(&Command::QueueClear)?;
        }
        if has_playlist {
            return self.queue_add_playlist(playlist, report);
        }
        let mut added = 0_usize;
        let mut hard_fail = false;
        if has_id || search {
            let query = if has_id {
                id.to_string()
            } else {
                paths[0].clone()
            };
            let res = self.send(&Command::QueueAdd { query, search })?;
            hard_fail = any_failed(&res);
            added = print_add_report(&res, &mut report);
            report.json = collect_added_tracks(&res);
        } else {
            let files = queue_add_expand(paths, recursive, &mut report, &mut hard_fail);
            if files.is_empty() {
                report.json = kanariv_ipc::serialize::result(&Reply::QueueTracks(Vec::new()));
            } else {
                let res = self.send(&Command::QueueAddBatch {
                    queries: files,
                    search: false,
                })?;
                hard_fail = hard_fail || any_failed(&res);
                added = print_add_report(&res, &mut report);
                report.json = collect_added_tracks(&res);
            }
        }
        crate::batch::count_line_text(added, &mut report.out);
        report.exit_code = i32::from(added == 0 && hard_fail);
        Ok(report)
    }

    /// `queue add --playlist ID`: the playlist's own library ids go out as a batch, so a
    /// refusal can only be the daemon's. That is why this branch fails on an empty result
    /// alone, where the PATH branch also demands an unmatched token.
    fn queue_add_playlist(&self, playlist: i64, mut report: BatchReport) -> Result<BatchReport> {
        let found = self.send(&Command::PlaylistTracks { pid: playlist })?;
        let Reply::PlaylistData { tracks, .. } = &found.reply else {
            report.out_block(&crate::output::render_payload(&found, 0, false));
            return Ok(report);
        };
        if tracks.is_empty() {
            return Ok(BatchReport::fail(format!(
                "queue add: playlist {playlist} has no tracks"
            )));
        }
        let queries: Vec<String> = tracks.iter().map(|track| track.id.to_string()).collect();
        let res = self.send(&Command::QueueAddBatch {
            queries,
            search: false,
        })?;
        let added = print_add_report(&res, &mut report);
        report.json = collect_added_tracks(&res);
        report.exit_code = i32::from(added == 0);
        crate::batch::count_line_text(added, &mut report.out);
        Ok(report)
    }

    pub fn queue_shuffle(&self, mode: Option<&str>) -> Result<Outcome> {
        let on = match mode {
            None => None,
            Some("on") => Some(true),
            Some("off") => Some(false),
            Some(other) => {
                return Ok(Outcome::fail(format!(
                    "shuffle: invalid mode '{other}' (expected on|off)"
                )))
            }
        };
        let payload = self.send(&Command::QueueShuffle { on })?;
        let resulting = payload.status().map(|status| status.shuffle).or(on);
        let Some(resulting) = resulting else {
            return Ok(Outcome::confirm(
                payload,
                Some("Shuffle toggled".to_string()),
            ));
        };
        Ok(Outcome::confirm(
            payload,
            Some(format!("Shuffle: {}", if resulting { "on" } else { "off" })),
        ))
    }

    pub fn queue_repeat(&self, mode: Option<&str>) -> Result<Outcome> {
        let wire = match mode {
            Some("off") => Some(RepeatMode::Off),
            Some("one") => Some(RepeatMode::One),
            Some("all") => Some(RepeatMode::All),
            Some(other) => {
                return Ok(Outcome::fail(format!(
                    "repeat: invalid mode '{other}' (expected off|one|all)"
                )))
            }
            None => {
                let current = self
                    .send(&Command::StatusReq)
                    .ok()
                    .and_then(|payload| payload.status().map(|status| status.repeat));
                match current {
                    Some(RepeatMode::Off) => Some(RepeatMode::All),
                    Some(RepeatMode::All) => Some(RepeatMode::One),
                    Some(RepeatMode::One) => Some(RepeatMode::Off),
                    _ => return Ok(Outcome::fail("repeat: could not read current mode")),
                }
            }
        };
        let payload = self.send(&Command::QueueRepeat { mode: wire })?;
        let final_mode = payload
            .status()
            .map_or_else(|| wire.unwrap_or(RepeatMode::Off), |status| status.repeat);
        let label = match final_mode {
            RepeatMode::All => "all",
            RepeatMode::One => "one",
            _ => "off",
        };
        Ok(Outcome::confirm(payload, Some(format!("Repeat: {label}"))))
    }

    pub fn config_get(&self, key: &str) -> Result<Outcome> {
        // The daemon owns clamped/canonicalized values while it runs; with no
        // daemon the file is the only authority, so read it directly.
        if client::probe(&self.config.socket_path) {
            return self.confirm(
                &Command::ConfigGet {
                    key: key.to_string(),
                },
                None,
            );
        }
        let value = crate::config::get_raw(&self.config.config_path, key)?;
        let json = serde_json::json!({
            "type": "ConfigValue",
            "key": key,
            "value": value,
        });
        Ok(Outcome::confirm(
            Payload {
                json,
                reply: Reply::ConfigValue(ConfigValue {
                    key: key.to_string(),
                    value,
                }),
            },
            None,
        ))
    }

    pub fn config_set(&self, key: &str, value: &str) -> Result<Outcome> {
        self.confirm(
            &Command::ConfigSet {
                key: key.to_string(),
                value: value.to_string(),
            },
            None,
        )
    }

    pub fn config_list(&self) -> Result<Outcome> {
        self.confirm(&Command::ConfigList, None)
    }

    pub fn config_export(&self, path: &str) -> Result<Outcome> {
        self.confirm(
            &Command::ConfigExport {
                path: path.to_string(),
            },
            Some(format!("Exported config to {path}")),
        )
    }

    pub fn config_import(&self, path: &str) -> Result<Outcome> {
        self.confirm(
            &Command::ConfigImport {
                path: path.to_string(),
            },
            Some(format!("Imported config from {path}")),
        )
    }

    pub fn config_reset(&self, key: Option<&str>) -> Result<Outcome> {
        let line = key.map_or_else(
            || "Reset all config".to_string(),
            |key| format!("Reset config key '{key}'"),
        );
        self.confirm(
            &Command::ConfigReset {
                key: key.map(ToString::to_string),
            },
            Some(line),
        )
    }

    pub fn device_list(&self) -> Result<Outcome> {
        self.confirm(&Command::DeviceList, None)
    }

    pub fn device_set(&self, id: &str) -> Result<Outcome> {
        self.confirm(
            &Command::DeviceSet { id: id.to_string() },
            Some(format!("Default device: {id}")),
        )
    }

    pub fn device_test(&self, id: Option<&str>, tone: bool) -> Result<Outcome> {
        let mut line = id.map_or_else(
            || "Default device available".to_string(),
            |id| format!("Device available: {id}"),
        );
        if tone {
            line.push_str(" (playing test tone)");
        }
        self.confirm(
            &Command::DeviceTest {
                id: id.map(ToString::to_string),
                tone,
            },
            Some(line),
        )
    }

    pub fn library_scan(&self, path: Option<&str>, full_hash: bool) -> Result<Outcome> {
        self.confirm(
            &Command::LibraryScan {
                path: path.map(ToString::to_string),
                full_hash,
            },
            None,
        )
    }

    pub fn library_analyze(&self, reanalyze: bool, library_id: Option<i64>) -> Result<Outcome> {
        self.confirm(
            &Command::LibraryAnalyze {
                reanalyze,
                library_id,
            },
            None,
        )
    }

    pub fn library_search(&self, query: &str, limit: i32) -> Result<Outcome> {
        self.confirm(
            &Command::LibrarySearch {
                query: query.to_string(),
                limit,
            },
            None,
        )
    }

    /// Port of `App::libraryStats`: the totals plus the optional queue and
    /// playlist overview sections, accumulated into one stdout blob.
    pub fn library_stats(&self, q: &LibraryStatsQuery<'_>) -> Result<BatchReport> {
        let stats = self.send(&Command::LibraryStats {
            top_tracks: q.top_tracks,
            top_albums: q.top_albums,
            top_genres: q.top_genres,
            top_artists: q.top_artists,
            since_ms: q.since_ms,
        })?;
        let mut report = BatchReport::default();
        report.out_block(&crate::output::render_payload(&stats, 0, false));
        report.json = Some(stats.json.clone());
        if !q.queues.is_empty() || !q.playlists.is_empty() {
            report.out.push('\n');
        }
        if !q.queues.is_empty() {
            let response = self.send(&Command::QueueQueues)?;
            let Reply::Queues(entries) = &response.reply else {
                report.out_block(&crate::output::render_payload(&response, 0, false));
                return Ok(report);
            };
            if q.queues.iter().any(|selector| selector == "all") {
                report.out_block(&crate::output::render_payload(&response, 0, false));
            } else {
                for selector in q.queues {
                    let Some(id) = crate::parse::parse_id(selector) else {
                        return Ok(BatchReport::fail(format!(
                            "library stats: bad queue selector '{selector}'"
                        )));
                    };
                    let Some(entry) = entries.iter().find(|entry| entry.id == id) else {
                        return Ok(BatchReport::fail(format!(
                            "library stats: no such queue: {id}"
                        )));
                    };
                    if !report.out.is_empty() {
                        report.out.push('\n');
                    }
                    let _ = write!(
                        report.out,
                        "Queue {} '{}': {} tracks",
                        entry.id, entry.name, entry.tracks
                    );
                }
            }
        }
        if !q.playlists.is_empty() {
            let playlist_names: Vec<(i64, String)> = match self.send(&Command::PlaylistList) {
                Ok(Payload {
                    reply: Reply::Playlists(entries),
                    ..
                }) => entries.into_iter().map(|p| (p.id, p.name)).collect(),
                _ => Vec::new(),
            };
            for &pid in q.playlists {
                let response = self.send(&Command::PlaylistTracks { pid })?;
                let Reply::PlaylistData { tracks, .. } = &response.reply else {
                    report.out_block(&crate::output::render_payload(&response, 0, false));
                    continue;
                };
                let name = playlist_names
                    .iter()
                    .find(|(id, _)| *id == pid)
                    .map_or("", |(_, name)| name.as_str());
                if name.is_empty() {
                    return Ok(BatchReport::fail(format!(
                        "library stats: no such playlist: {pid}"
                    )));
                }
                if !report.out.is_empty() {
                    report.out.push('\n');
                }
                if tracks.len() == 1 {
                    let _ = write!(report.out, "Playlist '{name}': 1 track");
                } else {
                    let _ = write!(report.out, "Playlist '{name}': {} tracks", tracks.len());
                }
            }
        }
        Ok(report)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn library_list(
        &self,
        query: &str,
        limit: i32,
        offset: i32,
        sort: &str,
        order: &str,
        artist: &str,
        album: &str,
        genre: &str,
        rating: Option<i32>,
    ) -> Result<Outcome> {
        self.confirm(
            &Command::LibraryList {
                query: (!query.is_empty()).then(|| query.to_string()),
                limit,
                offset,
                sort: sort.to_string(),
                order: order.to_string(),
                artist: (!artist.is_empty()).then(|| artist.to_string()),
                album: (!album.is_empty()).then(|| album.to_string()),
                genre: (!genre.is_empty()).then(|| genre.to_string()),
                rating,
            },
            None,
        )
    }

    pub fn library_favorites(&self, min_rating: i32, limit: i32) -> Result<Outcome> {
        self.confirm(
            &Command::LibraryList {
                query: None,
                limit,
                offset: 0,
                sort: String::new(),
                order: String::new(),
                artist: None,
                album: None,
                genre: None,
                rating: Some(min_rating),
            },
            None,
        )
    }

    pub fn library_maintenance(
        &self,
        action: &str,
        dry_run: bool,
        library_id: i64,
    ) -> Result<Outcome> {
        self.confirm(
            &Command::LibraryMaintenance {
                action: action.to_string(),
                dry_run,
                library_id,
            },
            None,
        )
    }

    pub fn library_add(&self, path: &str, recursive: bool) -> Result<Outcome> {
        self.confirm(
            &Command::LibraryAdd {
                path: path.to_string(),
                recursive,
            },
            Some(format!("Added {path} to library")),
        )
    }

    pub fn library_remove(&self, query: &str) -> Result<Outcome> {
        let mut label = String::new();
        if let Some(id) = crate::parse::parse_id(query).filter(|id| *id != 0) {
            if let Ok(payload) = self.send(&Command::TagGet {
                id: Some(id),
                path: None,
                cover: false,
            }) {
                if let Reply::SingleTrack { track, .. } = &payload.reply {
                    label = added_label(track);
                }
            }
        }
        if label.is_empty() {
            let filename = crate::paths::filename_of(query);
            if !filename.is_empty() {
                label = filename;
            }
        }
        let payload = self.send(&Command::LibraryRemove {
            query: query.to_string(),
        })?;
        let line = if label.is_empty() {
            format!("Removed {query} from library")
        } else {
            format!("Removed from library {label}")
        };
        Ok(Outcome::confirm(payload, Some(line)))
    }

    pub fn tag_edit(&self, id_or_path: &str, field: &str, value: &str) -> Result<Outcome> {
        let id = self.resolve_track_id(id_or_path)?;
        Ok(Outcome::confirm(
            self.send(&Command::TagEdit {
                id,
                field: field.to_string(),
                value: value.to_string(),
            })?,
            Some(format!("Updated {field} for track {id}")),
        ))
    }

    pub fn tag_get(&self, id_or_path: &str, cover: bool) -> Result<Outcome> {
        let (id, path) = match crate::parse::parse_id(id_or_path) {
            Some(id) => (Some(id), None),
            None => (None, Some(id_or_path.to_string())),
        };
        self.confirm(&Command::TagGet { id, path, cover }, None)
    }

    /// One tag field as human text plus its single-key JSON (`app::TagValue`).
    pub fn tag_value(&self, id_or_path: &str, field: &str) -> Result<TagValue> {
        if !is_tag_field(field) {
            return Err(Error::invalid_arg(format!("unknown tag field '{field}'")));
        }
        let id = self.resolve_track_id(id_or_path)?;

        // Cover art needs its own round trip with cover=true; every other
        // field comes from the plain TagGet.
        if field == "cover" {
            let payload = self.send(&Command::TagGet {
                id: Some(id),
                path: None,
                cover: true,
            })?;
            let cover = match &payload.reply {
                Reply::SingleTrack { cover_data, .. } => cover_data
                    .as_deref()
                    .filter(|data| !data.is_empty())
                    .map(ToString::to_string),
                _ => None,
            };
            let Some(cover) = cover else {
                return Err(Error::new(
                    StatusCode::NotFound,
                    format!("tag get cover: no cover art for track {id}"),
                ));
            };
            return Ok(TagValue {
                json: single_key_json(field, Value::String(cover.clone())),
                value: cover,
            });
        }

        let payload = self.send(&Command::TagGet {
            id: Some(id),
            path: None,
            cover: false,
        })?;
        let Reply::SingleTrack { track, .. } = &payload.reply else {
            return Err(Error::new(
                StatusCode::Internal,
                "tag get: no track in result",
            ));
        };
        let numeric = matches!(field, "year" | "track_number" | "disc_number");
        let raw = match field {
            "title" => track.title.clone(),
            "artist" => track.artist.clone(),
            "album" => track.album.clone(),
            "album_artist" => track.album_artist.clone(),
            "genre" => track.genre.clone(),
            "year" => track.year.to_string(),
            "track_number" => track.track_num.to_string(),
            "disc_number" => track.disc_num.to_string(),
            _ => String::new(),
        };
        // Numeric fields carry a JSON number, exactly like `std::stoll`.
        let json = if numeric {
            single_key_json(field, Value::from(raw.parse::<i64>().unwrap_or_default()))
        } else {
            single_key_json(field, Value::String(raw.clone()))
        };
        Ok(TagValue { value: raw, json })
    }

    /// `App::tagBatchEdit`: one request carries every assignment, which is why
    /// the command class is Batch rather than Interactive.
    pub fn tag_batch_edit(
        &self,
        entries: Vec<TagBatchEditEntry>,
        dry_run: bool,
    ) -> Result<Payload> {
        self.send(&Command::TagBatchEdit { dry_run, entries })
    }

    pub fn track_rate(&self, id_or_path: &str, rating: i32) -> Result<Outcome> {
        let id = self.resolve_track_id(id_or_path)?;
        Ok(Outcome::confirm(
            self.send(&Command::TrackRate {
                track_id: id,
                rating,
            })?,
            Some(format!("Rated track {id} as {rating}")),
        ))
    }

    /// `App::numericId` plus the path fallback the tag handlers share: a
    /// numeric token is an id, anything else resolves through `TagGet{path}`.
    fn resolve_track_id(&self, id_or_path: &str) -> Result<i64> {
        if let Some(id) = crate::parse::parse_id(id_or_path) {
            return Ok(id);
        }
        let payload = self.send(&Command::TagGet {
            id: None,
            path: Some(id_or_path.to_string()),
            cover: false,
        })?;
        match &payload.reply {
            Reply::SingleTrack { track, .. } => Ok(track.id),
            _ => Err(Error::new(
                StatusCode::NotFound,
                format!("track not found for path '{id_or_path}'"),
            )),
        }
    }

    /// `App::lyricsSet`
    pub fn lyrics_set(
        &self,
        lrc_text: String,
        is_synced: bool,
        source: &str,
        track: Option<&str>,
    ) -> Result<Outcome> {
        let id = self.lyrics_track(track)?;
        Ok(Outcome::confirm(
            self.send(&Command::LyricsSet {
                lrc_text,
                is_synced,
                source: source.to_string(),
                track_id: Some(id),
            })?,
            Some(format!("Lyrics set for track {id}")),
        ))
    }

    /// `App::lyricsGet`: the record plus the human line the handler builds from
    /// its text. A result that is not a `Lyrics` carries no line, which leaves
    /// the payload renderer to speak.
    pub fn lyrics_get(&self, track: Option<&str>) -> Result<Outcome> {
        let id = self.lyrics_track(track)?;
        let payload = self.send(&Command::LyricsGet { track_id: Some(id) })?;
        let line = match &payload.reply {
            Reply::Lyrics(lyrics) => Some(if lyrics.lrc_text.is_empty() {
                format!("No lyrics text for track {}", lyrics.track_id)
            } else {
                format!(
                    "Lyrics for track {} ({}):\n{}",
                    lyrics.track_id,
                    if lyrics.is_synced { "synced" } else { "plain" },
                    lyrics.lrc_text
                )
            }),
            _ => None,
        };
        Ok(Outcome::confirm(payload, line))
    }

    pub fn lyrics_remove(&self, track: Option<&str>) -> Result<Outcome> {
        let id = self.lyrics_track(track)?;
        Ok(Outcome::confirm(
            self.send(&Command::LyricsRemove { track_id: Some(id) })?,
            Some(format!("Lyrics removed for track {id}")),
        ))
    }

    /// The preamble the three lyrics handlers share: an id, a path, or whatever
    /// the daemon is playing. It reads as its own copy of `resolve_track_id`
    /// because it is: the wording differs (`track not found for 'x'`, not the
    /// tags `... for path 'x'`), and an absent token costs a status round trip.
    /// Id 0 means nothing is playing, which the handlers report rather than send.
    fn lyrics_track(&self, track: Option<&str>) -> Result<i64> {
        let Some(token) = track else {
            let id = self
                .send(&Command::StatusReq)?
                .status()
                .map(|status| status.track_id)
                .ok_or_else(|| Error::new(StatusCode::State, "status unavailable"))?;
            return if id == 0 {
                Err(Error::new(StatusCode::NotFound, "no current track"))
            } else {
                Ok(id)
            };
        };
        let id = if let Some(id) = crate::parse::parse_id(token) {
            id
        } else {
            let payload = self.send(&Command::TagGet {
                id: None,
                path: Some(token.to_string()),
                cover: false,
            })?;
            match &payload.reply {
                Reply::SingleTrack { track, .. } => track.id,
                _ => {
                    return Err(Error::new(
                        StatusCode::NotFound,
                        format!("track not found for '{token}'"),
                    ))
                }
            }
        };
        if id == 0 {
            return Err(Error::new(StatusCode::NotFound, "no current track"));
        }
        Ok(id)
    }

    pub fn history_list(&self, limit: i32) -> Result<Outcome> {
        self.confirm(&Command::HistoryList { limit: Some(limit) }, None)
    }

    pub fn history_clear(&self) -> Result<Outcome> {
        self.confirm(&Command::HistoryClear, Some("History cleared".to_string()))
    }

    /// `App::bookmarkAdd`: an omitted time means the current position, which
    /// costs a status round trip before the write.
    pub fn bookmark_add(
        &self,
        position: Option<f64>,
        note: &str,
        track: Option<i64>,
    ) -> Result<Outcome> {
        let mut pos = match position {
            Some(pos) => pos,
            None => self
                .send(&Command::StatusReq)?
                .status()
                .map(|status| status.pos)
                .ok_or_else(|| Error::new(StatusCode::State, "status unavailable"))?,
        };
        if pos < 0.0 {
            pos = 0.0;
        }
        let payload = self.send(&Command::BookmarkAdd {
            position_ms: (pos * 1000.0).round() as i64,
            note: note.to_string(),
            track_id: track,
        })?;
        Ok(Outcome::ok(
            Some(payload),
            Some(format!("Bookmark added at {}", format_clock(pos))),
        ))
    }

    pub fn bookmark_list(&self, track: Option<i64>) -> Result<Outcome> {
        self.confirm(&Command::BookmarkList { track_id: track }, None)
    }

    pub fn bookmark_remove(&self, id: i64) -> Result<Outcome> {
        self.confirm(
            &Command::BookmarkRemove { id },
            Some(format!("Bookmark {id} removed")),
        )
    }

    /// `App::bookmarkGoto`: the daemon answers with the new status, which the
    /// shell reports as a resume line rather than as a status table.
    pub fn bookmark_goto(&self, id: i64) -> Result<Outcome> {
        let payload = self.send(&Command::BookmarkGoto { id })?;
        let line = payload.status().map(|status| {
            format!(
                "Resuming {} from {}",
                track_who(status),
                format_clock(status.pos)
            )
        });
        Ok(Outcome::ok(Some(payload), line))
    }

    pub fn playlist_list(&self) -> Result<Outcome> {
        self.confirm(&Command::PlaylistList, None)
    }

    pub fn playlist_tracks(&self, pid: i64) -> Result<Outcome> {
        self.confirm(&Command::PlaylistTracks { pid }, None)
    }

    pub fn playlist_create(&self, name: &str, smart: &str) -> Result<Outcome> {
        let payload = self.send(&Command::PlaylistCreate {
            name: name.to_string(),
            smart_query: smart.to_string(),
        })?;
        let line = match &payload.reply {
            Reply::PlaylistCreated { id, name } => Some(format!("Created playlist {id} '{name}'")),
            _ => None,
        };
        Ok(Outcome::confirm(payload, line))
    }

    /// Port of `App::playlistAdd`: resolve ids and paths to library tracks,
    /// append each one, and report per-track lines.
    pub fn playlist_add(
        &self,
        pid: i64,
        ids: &[String],
        paths: &[String],
        recursive: bool,
    ) -> BatchReport {
        if ids.is_empty() && paths.is_empty() {
            return BatchReport::fail("playlist add: need --id ID or PATH");
        }
        let mut resolved = Vec::new();
        for text in ids {
            let Some(id) = crate::parse::parse_id(text) else {
                return BatchReport::fail(format!(
                    "playlist add: --id needs a non-negative numeric id: {text}"
                ));
            };
            resolved.push(id);
        }
        let mut report = BatchReport::default();
        let mut hard_fail = false;
        let files = expand_paths_with_report(
            paths,
            recursive,
            "playlist add",
            "--id for ids",
            &mut report,
            &mut hard_fail,
        );
        for file in &files {
            self.ensure_library_track(file, &mut report, &mut resolved, &mut hard_fail);
        }
        let (added, collected) =
            self.append_playlist_tracks(pid, resolved, &mut report, &mut hard_fail);
        report.json = Some(serde_json::json!({"type": "QueueTracks", "tracks": collected}));
        crate::batch::count_line_text(added, &mut report.out);
        report.exit_code = i32::from(added == 0 && hard_fail);
        report
    }

    /// Library-resolves one expanded path: `LibraryAdd`, then an exact
    /// `pathKey` match in a filename search (the C++ loop body).
    fn ensure_library_track(
        &self,
        file: &str,
        report: &mut BatchReport,
        resolved: &mut Vec<i64>,
        hard_fail: &mut bool,
    ) {
        if let Err(err) = self.send(&Command::LibraryAdd {
            path: file.to_string(),
            recursive: false,
        }) {
            report.err_block(&err.render());
            *hard_fail = true;
            return;
        }
        let search = match self.send(&Command::LibrarySearch {
            query: crate::paths::filename_of(file),
            limit: 50,
        }) {
            Ok(payload) => payload,
            Err(err) => {
                report.err_block(&err.render());
                *hard_fail = true;
                return;
            }
        };
        let Reply::SearchResults { tracks, .. } = &search.reply else {
            report.out_block(&crate::output::render_payload(&search, 0, false));
            *hard_fail = true;
            return;
        };
        let key = crate::paths::path_key(file);
        if let Some(track) = tracks
            .iter()
            .find(|track| crate::paths::path_key(&track.path) == key)
        {
            resolved.push(track.id);
        } else {
            report.err_line(format!("playlist add: not in library: {file}"));
            *hard_fail = true;
        }
    }

    /// Appends each resolved id and tags every success with the C++ label.
    fn append_playlist_tracks(
        &self,
        pid: i64,
        resolved: Vec<i64>,
        report: &mut BatchReport,
        hard_fail: &mut bool,
    ) -> (usize, Vec<serde_json::Value>) {
        let mut added = 0_usize;
        let mut collected = Vec::new();
        for track_id in resolved {
            match self.send(&Command::PlaylistAdd { pid, track_id }) {
                Err(err) if err.code == StatusCode::AlreadyExists => {
                    report.err_line(format!("already on playlist: track {track_id}"));
                    continue;
                }
                Err(err) => {
                    report.err_block(&err.render());
                    *hard_fail = true;
                    continue;
                }
                Ok(_) => {}
            }
            let mut label = String::new();
            if let Ok(payload) = self.send(&Command::TagGet {
                id: Some(track_id),
                path: None,
                cover: false,
            }) {
                if let Reply::SingleTrack { track, .. } = &payload.reply {
                    if let Some(raw) = payload.json.get("track") {
                        collected.push(raw.clone());
                    }
                    label = added_label(track);
                }
            }
            if label.is_empty() {
                label = format!("track {track_id}");
            }
            report.out_line(format!("Added {label} to playlist {pid}"));
            added += 1;
        }
        (added, collected)
    }

    pub fn playlist_load(&self, pid: i64, play: bool, replace: bool) -> Result<Outcome> {
        let payload = self.send(&Command::PlaylistLoad { pid, play, replace })?;
        let line = match &payload.reply {
            Reply::PlaylistLoaded { queue_id, status } => {
                let mut line = if replace {
                    format!("Replaced queue {queue_id} with playlist {pid}")
                } else {
                    format!("Loaded playlist {pid} into queue {queue_id}")
                };
                if play {
                    let _ = write!(line, "\nPlaying {}", track_who(status));
                }
                Some(line)
            }
            _ => None,
        };
        Ok(Outcome::confirm(payload, line))
    }

    pub fn playlist_save(&self, name: &str, queue_id: Option<i64>) -> Result<Outcome> {
        self.confirm(
            &Command::PlaylistSave {
                name: name.to_string(),
                queue_id,
            },
            Some(format!("Saved playlist '{name}'")),
        )
    }

    pub fn playlist_delete(&self, pid: i64) -> Result<Outcome> {
        self.confirm(
            &Command::PlaylistDelete { pid },
            Some(format!("Deleted playlist {pid}")),
        )
    }

    pub fn playlist_rename(&self, pid: i64, name: &str) -> Result<Outcome> {
        self.confirm(
            &Command::PlaylistRename {
                pid,
                new_name: name.to_string(),
            },
            Some(format!("Renamed playlist {pid} to '{name}'")),
        )
    }

    pub fn playlist_remove(&self, pid: i64, track_id: i64) -> Result<Outcome> {
        self.confirm(
            &Command::PlaylistRemove { pid, track_id },
            Some(format!("Removed track {track_id} from playlist {pid}")),
        )
    }

    pub fn playlist_reorder(&self, pid: i64, from: i64, to: i64) -> Result<Outcome> {
        self.confirm(
            &Command::PlaylistReorder { pid, from, to },
            Some(format!(
                "Reordered playlist {pid} track from {from} to {to}"
            )),
        )
    }

    /// Port of `App::playlistExport`: the daemon returns the rows, the
    /// frontend writes the file (m3u/pls text or the kanariv JSON shape).
    #[must_use]
    pub fn playlist_export(&self, pid: i64, path: &str, format: &str) -> BatchReport {
        let payload = match self.send(&Command::PlaylistExport {
            pid,
            path: path.to_string(),
            format: format.to_string(),
        }) {
            Ok(payload) => payload,
            Err(err) => return BatchReport::fail(format!("export: {}", err.message)),
        };
        let Reply::PlaylistData { tracks, format } = &payload.reply else {
            return BatchReport::fail("export: unexpected response from daemon");
        };
        let text = match format.as_str() {
            "m3u" | "pls" => render_playlist_text(tracks, format),
            "json" => render_playlist_json(&payload),
            _ => String::new(),
        };
        if std::fs::write(path, native_newlines(text)).is_err() {
            return BatchReport::fail(format!("export: failed to open output file '{path}'"));
        }
        BatchReport {
            out: format!("exported {} tracks to {path}", tracks.len()),
            ..BatchReport::default()
        }
    }

    pub fn playlist_import(&self, path: &str, name: Option<&str>) -> Result<Outcome> {
        self.confirm(
            &Command::PlaylistImport {
                path: path.to_string(),
                name: name.map(ToString::to_string),
            },
            None,
        )
    }
}

/// `kanariv::app::tagFields`: the nine fields `tag get`/`tag edit` accept.
const TAG_FIELDS: [&str; 9] = [
    "title",
    "artist",
    "album",
    "album_artist",
    "genre",
    "year",
    "track_number",
    "disc_number",
    "cover",
];

/// `kanariv::app::isTagField`.
#[must_use]
pub fn is_tag_field(field: &str) -> bool {
    TAG_FIELDS.contains(&field)
}

/// One field's human text plus its single-key JSON, mirroring `app::TagValue`.
#[derive(Debug)]
pub struct TagValue {
    pub value: String,
    pub json: String,
}

/// `utils::Json` with one member, dumped compactly: the CLI prints this text
/// verbatim for `tag get <id> <field> --json`.
fn single_key_json(key: &str, value: Value) -> String {
    let mut object = serde_json::Map::new();
    object.insert(key.to_string(), value);
    serde_json::to_string(&Value::Object(object)).unwrap_or_default()
}

/// `kanariv::app::addedLabel`: "artist - title: file", falling back by part.
#[must_use]
/// `detail::printAddReportText`: one line per item, and how many were added.
fn print_add_report(payload: &Payload, report: &mut BatchReport) -> usize {
    let Reply::QueueAddReport { items } = &payload.reply else {
        report.out_block(&crate::output::render_payload(payload, 0, false));
        return 0;
    };
    let mut added = 0_usize;
    for item in items {
        match item.status.as_str() {
            "added" => {
                if let Some(track) = &item.track {
                    report.out_line(format!("Added {}", added_label(track)));
                }
                added += 1;
            }
            "duplicate" => {
                if let Some(track) = &item.track {
                    report.err_line(format!("already in queue: {}", added_label(track)));
                }
            }
            _ => report.err_line(format!(
                "queue add: {}: {}",
                item.query,
                item.detail.as_deref().unwrap_or_default()
            )),
        }
    }
    added
}

/// `detail::printRemoveReportText`: one line per item, and how many went.
fn print_remove_report(payload: &Payload, report: &mut BatchReport) -> usize {
    let Reply::QueueRemoveReport { items } = &payload.reply else {
        report.out_block(&crate::output::render_payload(payload, 0, false));
        return 0;
    };
    let mut removed = 0_usize;
    for item in items {
        match item.status.as_str() {
            "removed" => {
                if let Some(track) = &item.track {
                    report.out_line(format!("Removed from queue {}", added_label(track)));
                }
                removed += 1;
            }
            "missing" => report.err_line(format!("queue remove: not in queue: {}", item.selector)),
            _ => report.err_line(format!(
                "queue remove: {}: {}",
                item.selector,
                item.detail.as_deref().unwrap_or_default()
            )),
        }
    }
    removed
}

/// `detail::anyItemFailed`: a batch is a failure only when an item was refused.
fn any_failed(payload: &Payload) -> bool {
    let Reply::QueueAddReport { items } = &payload.reply else {
        return false;
    };
    items.iter().any(|item| item.status == "failed")
}

/// `detail::collectAddedTracks`: every item whose track has an id, which is what the
/// serializer already filtered by, so the payload's own `track` members are the set.
fn collect_added_tracks(payload: &Payload) -> Option<serde_json::Value> {
    let items = payload.json.get("items")?.as_array()?;
    let tracks: Vec<serde_json::Value> = items
        .iter()
        .filter_map(|item| {
            item.get("track")
                .filter(|track| track.get("id").and_then(serde_json::Value::as_i64) != Some(0))
                .cloned()
        })
        .collect();
    Some(serde_json::json!({"type": "QueueTracks", "tracks": tracks}))
}

/// The `queue remove` selector grammar: one of PATH, `--id`, `--pos`, and the two keyword
/// values must be numbers. `None` means the call is well-shaped enough to reach the daemon.
fn queue_remove_refusal(id: &str, pos: &str, paths: &[String]) -> Option<String> {
    let modes =
        usize::from(!id.is_empty()) + usize::from(!pos.is_empty()) + usize::from(!paths.is_empty());
    if modes == 0 {
        return Some("queue remove: need PATH, --id ID, or --pos POS".to_string());
    }
    if modes > 1 {
        return Some("queue remove: PATH, --id, and --pos are exclusive".to_string());
    }
    if (!id.is_empty() && !crate::paths::is_numeric(id))
        || (!pos.is_empty() && !crate::paths::is_numeric(pos))
    {
        return Some("queue remove: --id and --pos need numeric values".to_string());
    }
    None
}

/// The PATH form of `queue remove`: expand each token client-side, then match the results
/// against the snapshot by `pathKey`, taking each queue row at most once so a repeated path
/// cannot remove the same row twice.
fn expand_paths_with_report(
    paths: &[String],
    recursive: bool,
    command_prefix: &str,
    id_hint: &str,
    report: &mut BatchReport,
    hard_fail: &mut bool,
) -> Vec<String> {
    let mut files = Vec::new();
    let mut unmatched = Vec::new();
    for token in paths {
        crate::paths::expand_add_token(token, recursive, &mut files, &mut unmatched);
    }
    for token in &unmatched {
        if crate::paths::is_numeric(token) {
            report.err_line(format!(
                "{command_prefix}: '{token}' is not a file (use {id_hint})"
            ));
            *hard_fail = true;
        } else if crate::paths::has_glob_chars(token) || std::path::Path::new(token).is_dir() {
            report.err_line(format!("No files matched: {token}"));
        } else {
            report.err_line(format!("{command_prefix}: no such file: {token}"));
            *hard_fail = true;
        }
    }
    files
}

fn queue_remove_paths(
    paths: &[String],
    recursive: bool,
    all: &[(usize, &kanariv_ipc::Track)],
    report: &mut BatchReport,
    targets: &mut Vec<(usize, i64)>,
    hard_fail: &mut bool,
) {
    let files = expand_paths_with_report(
        paths,
        recursive,
        "queue remove",
        "--id/--pos for ids",
        report,
        hard_fail,
    );
    let mut taken = vec![false; all.len()];
    for file in &files {
        let key = crate::paths::path_key(file);
        let mut found = false;
        for (index, track) in all {
            if !taken[*index] && crate::paths::path_key(&track.path) == key {
                targets.push((*index, track.id));
                taken[*index] = true;
                found = true;
            }
        }
        if !found {
            report.err_line(format!("queue remove: not in queue: {file}"));
            *hard_fail = true;
        }
    }
}

/// The PATH form of `queue add`: the expanded files, after reporting the tokens that
/// yielded none.
fn queue_add_expand(
    paths: &[String],
    recursive: bool,
    report: &mut BatchReport,
    hard_fail: &mut bool,
) -> Vec<String> {
    expand_paths_with_report(
        paths,
        recursive,
        "queue add",
        "--id for library ids",
        report,
        hard_fail,
    )
}

pub fn added_label(track: &Track) -> String {
    let filename = crate::paths::filename_of(&track.path);
    let who = if !track.artist.is_empty() && !track.title.is_empty() {
        format!("{} - {}", track.artist, track.title)
    } else {
        format!("{}{}", track.artist, track.title)
    };
    if !who.is_empty() && !filename.is_empty() {
        format!("{who}: {filename}")
    } else if !filename.is_empty() {
        filename
    } else if !who.is_empty() {
        who
    } else {
        format!("track {}", track.id)
    }
}

/// `writePlaylistText`: M3U and PLS bodies with `\n` line endings.
#[must_use]
pub fn render_playlist_text(tracks: &[Track], format: &str) -> String {
    let mut out = String::new();
    if format == "m3u" {
        out.push_str("#EXTM3U\n");
        for track in tracks {
            let duration = track.duration.round() as i64;
            let title = if track.title.is_empty() {
                track.path.as_str()
            } else {
                track.title.as_str()
            };
            let _ = write!(out, "#EXTINF:{duration},");
            if track.artist.is_empty() {
                out.push_str(title);
            } else {
                let _ = write!(out, "{} - {title}", track.artist);
            }
            out.push('\n');
            out.push_str(&track.path);
            out.push('\n');
        }
    } else if format == "pls" {
        out.push_str("[playlist]\n");
        for (index, track) in tracks.iter().enumerate() {
            let number = index + 1;
            let _ = writeln!(out, "File{number}={}", track.path);
            let title = if track.title.is_empty() {
                track.path.as_str()
            } else {
                track.title.as_str()
            };
            let title = if track.artist.is_empty() {
                title.to_string()
            } else {
                format!("{} - {title}", track.artist)
            };
            let _ = writeln!(out, "Title{number}={title}");
            let duration = track.duration.round() as i64;
            let _ = writeln!(out, "Length{number}={duration}");
        }
        let _ = writeln!(out, "NumberOfEntries={}", tracks.len());
        out.push_str("Version=2\n");
    }
    out
}

/// `writePlaylistJson`: the daemon's track objects under the kanariv header.
#[must_use]
pub fn render_playlist_json(payload: &Payload) -> String {
    let tracks = payload
        .json
        .get("tracks")
        .cloned()
        .unwrap_or_else(|| serde_json::Value::Array(Vec::new()));
    let mut root = serde_json::Map::new();
    root.insert(
        "format".to_string(),
        serde_json::Value::String("kanariv-playlist".to_string()),
    );
    root.insert("version".to_string(), serde_json::Value::from(1));
    root.insert("tracks".to_string(), tracks);
    let mut text = serde_json::to_string_pretty(&serde_json::Value::Object(root))
        .unwrap_or_else(|_| String::new());
    text.push('\n');
    text
}

/// `std::ofstream` text mode writes CRLF on Windows; the file parity target
/// is the C++ CLI's bytes, so reproduce that.
fn native_newlines(text: String) -> String {
    if cfg!(windows) {
        text.replace('\n', "\r\n")
    } else {
        text
    }
}

#[must_use]
pub fn track_who(status: &Status) -> String {
    if !status.artist.is_empty() && !status.title.is_empty() {
        return format!("{} - {}", status.artist, status.title);
    }
    if !status.artist.is_empty() {
        return status.artist.clone();
    }
    if !status.title.is_empty() {
        return status.title.clone();
    }
    if !status.path.is_empty() {
        if let Some(name) = std::path::Path::new(&status.path)
            .file_name()
            .and_then(|name| name.to_str())
        {
            if !name.is_empty() {
                return name.to_string();
            }
        }
    }
    "unknown track".to_string()
}

/// `kanariv::utils::formatClock` (mm:ss, or hh:mm:ss past an hour).
#[must_use]
pub fn format_clock(seconds: f64) -> String {
    crate::output::format_time(seconds)
}
