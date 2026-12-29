use kanariv_ipc::model::{PlaybackState, Playlist, RepeatMode, Track};

use crate::config::{CoverMode, VisualizerBackend};

use super::actions::{Action, Effect};
use super::state::{AppState, BuildInfo, FocusPane, Modal, PaneId, SettingsCategory, Tab};

/// Pure state transition function.
#[allow(clippy::too_many_lines)]
pub fn update(state: &mut AppState, action: Action) -> Vec<Effect> {
    let mut effects = Vec::new();

    match action {
        Action::Tick(now) => {
            if state
                .status_banner
                .as_ref()
                .is_some_and(|(_, until)| now >= *until)
            {
                state.status_banner = None;
            }
            if !state.spectrum_active || state.status.state != PlaybackState::Playing {
                if state.tui_config.reduced_motion {
                    state.spectrum_bands.fill(0.0);
                    state.spectrum_peaks.fill(0.0);
                } else {
                    for band in &mut state.spectrum_bands {
                        *band *= 0.86;
                        if *band < 0.004 {
                            *band = 0.0;
                        }
                    }
                    for peak in &mut state.spectrum_peaks {
                        *peak *= 0.90;
                        if *peak < 0.004 {
                            *peak = 0.0;
                        }
                    }
                }
            }
        }
        Action::Resize(w, h) => {
            state.viewport_width = w;
            state.viewport_height = h;
            clamp_selections(state);
        }
        Action::SelectTab(tab) => {
            state.tab = tab;
            state.search_focused = false;
            if let Some(&first) = PaneId::cycle_for_tab(tab).first() {
                set_focused_pane(state, first);
            }
            effects.extend(refresh_for_tab(state));
        }
        Action::NextTab => {
            state.tab = state.tab.next();
            state.search_focused = false;
            if let Some(&first) = PaneId::cycle_for_tab(state.tab).first() {
                set_focused_pane(state, first);
            }
            effects.extend(refresh_for_tab(state));
        }
        Action::PrevTab => {
            state.tab = state.tab.prev();
            state.search_focused = false;
            if let Some(&first) = PaneId::cycle_for_tab(state.tab).first() {
                set_focused_pane(state, first);
            }
            effects.extend(refresh_for_tab(state));
        }
        Action::ToggleFocus => {
            let cycle = PaneId::cycle_for_tab(state.tab);
            if cycle.len() > 1 {
                let idx = cycle
                    .iter()
                    .position(|p| *p == state.focused_pane)
                    .unwrap_or(0);
                set_focused_pane(state, cycle[(idx + 1) % cycle.len()]);
            }
        }
        Action::FocusPane(pane) => {
            if PaneId::cycle_for_tab(state.tab).contains(&pane) {
                set_focused_pane(state, pane);
            }
        }
        Action::ScrollPane { pane, delta } => {
            if PaneId::cycle_for_tab(state.tab).contains(&pane) {
                set_focused_pane(state, pane);
                move_selection(state, delta, &mut effects);
            }
        }
        Action::MoveUp => {
            if state.modal == Modal::SwitchQueue {
                state.queue_modal_selected =
                    step_index(state.queue_modal_selected, state.queues.len(), -1);
            } else if state.modal == Modal::Bookmarks {
                state.bookmark_selected =
                    step_index(state.bookmark_selected, state.bookmarks.len(), -1);
            } else if state.modal == Modal::EqPresets {
                state.eq_preset_selected =
                    step_index(state.eq_preset_selected, state.eq_presets.len(), -1);
            } else if state.modal == Modal::Lyrics {
                state.lyrics_scroll = state.lyrics_scroll.saturating_sub(1);
            } else {
                move_selection(state, -1, &mut effects);
            }
        }
        Action::MoveDown => {
            if state.modal == Modal::SwitchQueue {
                state.queue_modal_selected =
                    step_index(state.queue_modal_selected, state.queues.len(), 1);
            } else if state.modal == Modal::Bookmarks {
                state.bookmark_selected =
                    step_index(state.bookmark_selected, state.bookmarks.len(), 1);
            } else if state.modal == Modal::EqPresets {
                state.eq_preset_selected =
                    step_index(state.eq_preset_selected, state.eq_presets.len(), 1);
            } else if state.modal == Modal::Lyrics {
                state.lyrics_scroll = state.lyrics_scroll.saturating_add(1);
            } else {
                move_selection(state, 1, &mut effects);
            }
        }
        Action::PageUp => move_selection(state, -10, &mut effects),
        Action::PageDown => move_selection(state, 10, &mut effects),
        Action::MoveTop => jump_selection(state, true, &mut effects),
        Action::MoveBottom => jump_selection(state, false, &mut effects),
        Action::ActivateSelected => match state.tab {
            Tab::NowPlaying => {
                if let Some(track) = state.queue.get(state.queue_selected) {
                    effects.push(Effect::SendJumpQueueTrack(track.id));
                }
            }
            Tab::Library => {
                if let Some(track) = state.library_tracks.get(state.library_selected) {
                    effects.push(Effect::SendPlayTrackId(track.id));
                }
            }
            Tab::Playlists => match state.focus {
                FocusPane::Primary => {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        effects.push(Effect::SendLoadPlaylist(pl.id));
                    }
                }
                FocusPane::Secondary => {
                    if let Some(track) = state.playlist_tracks.get(state.playlist_track_selected) {
                        effects.push(Effect::SendPlayTrackId(track.id));
                    }
                }
            },
            Tab::Stats => match state.focused_pane {
                PaneId::StatsTopTracks => {
                    if let Some(track) = state
                        .stats
                        .as_ref()
                        .and_then(|s| s.top_tracks.as_ref())
                        .and_then(|v| v.get(state.stats_top_tracks_selected))
                    {
                        effects.push(Effect::SendPlayTrackId(track.id));
                    }
                }
                PaneId::StatsHistory => {
                    if let Some(entry) = state.history.get(state.history_selected) {
                        if entry.track_id > 0 {
                            effects.push(Effect::SendPlayTrackId(entry.track_id));
                        }
                    }
                }
                _ => {}
            },
            Tab::Settings => {
                if state.focused_pane == PaneId::SettingsCategories {
                    set_focused_pane(state, PaneId::SettingsItems);
                } else {
                    activate_setting(state, 1, &mut effects);
                }
            }
            Tab::Eq => {
                let d = &mut state.dsp;
                match state.eq_selected {
                    0..=9 => d.gains_db[state.eq_selected] = 0.0,
                    10 => d.eq_enabled = !d.eq_enabled,
                    11 => d.preamp_db = 0.0,
                    12 => d.limiter_enabled = !d.limiter_enabled,
                    13 => d.balance = 0.0,
                    14 => d.mono = !d.mono,
                    15 => d.crossfeed_preset = (d.crossfeed_preset + 1).rem_euclid(4),
                    _ => {}
                }
                effects.push(Effect::ApplyDsp(d.clone()));
            }
        },
        Action::AdjustSetting(delta) => {
            if state.tab == Tab::Settings && state.focused_pane == PaneId::SettingsItems {
                activate_setting(state, delta, &mut effects);
            }
        }
        Action::DeleteSelected => match state.tab {
            Tab::NowPlaying => {
                if let Some(track) = state.queue.get(state.queue_selected) {
                    effects.push(Effect::SendRemoveQueueTrack(track.id));
                }
            }
            Tab::Library => {
                if let Some(track) = state.library_tracks.get(state.library_selected) {
                    state.search_req_id = state.search_req_id.wrapping_add(1);
                    effects.push(Effect::SendRemoveLibraryTrack {
                        track_id: track.id,
                        req_id: state.search_req_id,
                        query: state.search_query.clone(),
                    });
                }
            }
            Tab::Playlists => {
                if state.focus == FocusPane::Primary {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        effects.push(Effect::SendDeletePlaylist(pl.id));
                    }
                } else if let (Some(pl), Some(track)) = (
                    state.playlists.get(state.playlist_selected),
                    state.playlist_tracks.get(state.playlist_track_selected),
                ) {
                    state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                    effects.push(Effect::SendRemovePlaylistTrack {
                        pid: pl.id,
                        track_id: track.id,
                        req_id: state.playlist_tracks_req_id,
                    });
                }
            }
            _ => {}
        },
        Action::MoveSelectedEntry(delta) => match state.tab {
            Tab::NowPlaying if !state.queue.is_empty() => {
                let from = state.queue_selected;
                let to = step_index(from, state.queue.len(), delta);
                if from != to {
                    state.queue_selected = to;
                    effects.push(Effect::SendMoveQueueEntry { from, to });
                }
            }
            Tab::Playlists
                if state.focus == FocusPane::Secondary && !state.playlist_tracks.is_empty() =>
            {
                let from = state.playlist_track_selected;
                let to = step_index(from, state.playlist_tracks.len(), delta);
                if from != to {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        state.playlist_track_selected = to;
                        state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                        effects.push(Effect::SendReorderPlaylistTrack {
                            pid: pl.id,
                            from: from as i64,
                            to: to as i64,
                            req_id: state.playlist_tracks_req_id,
                        });
                    }
                }
            }
            _ => {}
        },
        Action::ClearQueue => {
            if state.tab == Tab::NowPlaying {
                effects.push(Effect::SendClearQueue);
            }
        }
        Action::RateSelectedTrack(rating) => {
            let track_id = match state.tab {
                Tab::NowPlaying => state
                    .queue
                    .get(state.queue_selected)
                    .map(|t| t.id)
                    .or_else(|| (state.status.track_id != 0).then_some(state.status.track_id)),
                Tab::Library => state
                    .library_tracks
                    .get(state.library_selected)
                    .map(|t| t.id),
                Tab::Playlists => state
                    .playlist_tracks
                    .get(state.playlist_track_selected)
                    .map(|t| t.id),
                _ => (state.status.track_id != 0).then_some(state.status.track_id),
            };
            if let Some(track_id) = track_id {
                effects.push(Effect::SendRateTrack { track_id, rating });
            }
        }
        Action::AnalyzeLibrary => {
            if state.tab == Tab::Library {
                effects.push(Effect::SendAnalyzeLibrary);
            }
        }
        Action::TestSelectedDevice => {
            if state.tab == Tab::Settings
                && current_settings_category(state) == SettingsCategory::AudioDevices
            {
                let id = state
                    .devices
                    .get(state.settings_item_selected)
                    .map(|d| d.id.clone());
                effects.push(Effect::SendTestDevice(id));
            }
        }
        Action::EnqueueSelected => match state.tab {
            Tab::Library => {
                if let Some(track) = state.library_tracks.get(state.library_selected) {
                    effects.push(Effect::SendEnqueueTrackId(track.id));
                }
            }
            Tab::Playlists if state.focus == FocusPane::Secondary => {
                if let Some(track) = state.playlist_tracks.get(state.playlist_track_selected) {
                    effects.push(Effect::SendEnqueueTrackId(track.id));
                }
            }
            _ => {}
        },
        Action::EnterSearch => {
            state.tab = Tab::Library;
            state.search_focused = true;
            if state.library_tracks.is_empty() {
                effects.extend(refresh_for_tab(state));
            }
        }
        Action::ExitSearch => {
            state.search_focused = false;
        }
        Action::SearchInput(ch) => {
            state.search_query.push(ch);
            state.search_req_id = state.search_req_id.wrapping_add(1);
            effects.push(Effect::FetchLibrary {
                req_id: state.search_req_id,
                query: state.search_query.clone(),
            });
        }
        Action::SearchBackspace => {
            if state.search_query.pop().is_some() {
                state.search_req_id = state.search_req_id.wrapping_add(1);
                effects.push(Effect::FetchLibrary {
                    req_id: state.search_req_id,
                    query: state.search_query.clone(),
                });
            }
        }
        Action::SearchClear => {
            if !state.search_query.is_empty() {
                state.search_query.clear();
                state.search_req_id = state.search_req_id.wrapping_add(1);
                effects.push(Effect::FetchLibrary {
                    req_id: state.search_req_id,
                    query: String::new(),
                });
            }
            state.search_focused = false;
        }
        Action::ToggleHelp => toggle_modal(state, Modal::Help),
        Action::ToggleErrorLog => toggle_modal(state, Modal::ErrorLog),
        Action::OpenQueueSwitcher => {
            toggle_modal(state, Modal::SwitchQueue);
            if state.modal == Modal::SwitchQueue {
                effects.push(Effect::FetchQueues);
            }
        }
        Action::OpenLyricsModal => {
            toggle_modal(state, Modal::Lyrics);
            if state.modal == Modal::Lyrics {
                state.lyrics_scroll = 0;
                let tid = (state.status.track_id != 0).then_some(state.status.track_id);
                effects.push(Effect::FetchLyrics(tid));
            }
        }
        Action::OpenBookmarksModal => {
            toggle_modal(state, Modal::Bookmarks);
            if state.modal == Modal::Bookmarks {
                state.bookmark_selected = 0;
                let tid = (state.status.track_id != 0).then_some(state.status.track_id);
                effects.push(Effect::FetchBookmarks(tid));
            }
        }
        Action::AddBookmark => {
            if state.modal == Modal::Bookmarks {
                let tid = (state.status.track_id != 0).then_some(state.status.track_id);
                let pos_ms = (state.status.pos * 1000.0).max(0.0) as i64;
                effects.push(Effect::SendAddBookmark {
                    position_ms: pos_ms,
                    note: String::new(),
                    track_id: tid,
                });
            }
        }
        Action::DeleteBookmark => {
            if state.modal == Modal::Bookmarks {
                if let Some(bm) = state.bookmarks.get(state.bookmark_selected) {
                    effects.push(Effect::SendRemoveBookmark(bm.id));
                }
            }
        }
        Action::OpenScanModal => {
            state.prior_focus = state.focus;
            state.modal = Modal::ScanLibrary;
        }
        Action::ScanInput(ch) => {
            state.scan_path_input.push(ch);
        }
        Action::ScanBackspace => {
            state.scan_path_input.pop();
        }
        Action::ScanClear => {
            state.scan_path_input.clear();
        }
        Action::CloseModal => {
            if state.modal != Modal::None {
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
        }
        Action::RequestQuit => {
            state.stop_daemon_on_quit = false;
            state.should_quit = true;
        }
        Action::RequestQuitWithDaemon => {
            state.prior_focus = state.focus;
            state.modal = Modal::ConfirmQuitDaemon;
        }
        Action::ConfirmModal => match state.modal {
            Modal::ConfirmQuitDaemon => {
                state.modal = Modal::None;
                state.stop_daemon_on_quit = true;
                state.should_quit = true;
                effects.push(Effect::SendShutdownDaemon);
            }
            Modal::SwitchQueue => {
                if let Some(q) = state.queues.get(state.queue_modal_selected) {
                    effects.push(Effect::SendSwitchQueue(q.id));
                }
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
            Modal::ScanLibrary => {
                let path = state.scan_path_input.trim().to_string();
                state.search_req_id = state.search_req_id.wrapping_add(1);
                effects.push(Effect::SendScanLibrary {
                    path,
                    req_id: state.search_req_id,
                    query: state.search_query.clone(),
                });
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
            Modal::Bookmarks => {
                if let Some(bm) = state.bookmarks.get(state.bookmark_selected) {
                    effects.push(Effect::SendGotoBookmark(bm.id));
                }
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
            Modal::EqPresets => {
                if state.eq_preset_saving {
                    let name = state.eq_preset_name_input.trim().to_string();
                    state.eq_preset_saving = false;
                    state.eq_preset_name_input.clear();
                    if !name.is_empty() {
                        effects.push(Effect::SendEqPresetSave {
                            name,
                            settings: state.dsp.clone(),
                        });
                    }
                } else if let Some(preset) = state.eq_presets.get(state.eq_preset_selected) {
                    effects.push(Effect::SendEqPresetLoad(preset.name.clone()));
                    state.modal = Modal::None;
                    state.focus = state.prior_focus;
                }
            }
            _ => {
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
        },
        Action::TogglePlayPause => effects.push(Effect::SendTogglePlayPause),
        Action::NextTrack => effects.push(Effect::SendNext),
        Action::PrevTrack => effects.push(Effect::SendPrev),
        Action::SeekRelative(delta) => effects.push(Effect::SendSeekBy(delta)),
        Action::VolumeStep(delta) => {
            let pct = (delta * 100.0).round() as i32;
            effects.push(Effect::SendVolumeDelta(pct));
        }
        Action::ToggleMute => effects.push(Effect::SendToggleMute),
        Action::ToggleShuffle => effects.push(Effect::SendToggleShuffle),
        Action::CycleRepeat => {
            let next = match state.status.repeat {
                RepeatMode::Off => RepeatMode::All,
                RepeatMode::All => RepeatMode::One,
                RepeatMode::One | RepeatMode::Unknown => RepeatMode::Off,
            };
            effects.push(Effect::SendSetRepeat(next));
        }
        Action::ToggleVisualizer => {
            state.tui_config.visualizer_enabled = !state.tui_config.visualizer_enabled;
            if !state.tui_config.visualizer_enabled {
                state.visualizer_maximized = false;
            }
            effects.push(Effect::SaveTuiConfig(state.tui_config));
        }
        Action::ToggleVisualizerMaximize => {
            state.visualizer_maximized = !state.visualizer_maximized;
            if state.visualizer_maximized && !state.tui_config.visualizer_enabled {
                state.tui_config.visualizer_enabled = true;
            }
        }
        Action::CycleVisualizerStyle => {
            state.tui_config.visualizer_style = state.tui_config.visualizer_style.next();
            effects.push(Effect::SaveTuiConfig(state.tui_config));
        }
        Action::CycleCoverMode => {
            state.tui_config.cover_mode = state.tui_config.cover_mode.next();
            effects.push(Effect::SaveTuiConfig(state.tui_config));
            if state.tui_config.cover_mode == CoverMode::Off {
                effects.push(Effect::ClearCover);
            } else if state.status.track_id > 0 {
                state.cover_req_id = state.cover_req_id.wrapping_add(1);
                effects.push(Effect::FetchCover {
                    req_id: state.cover_req_id,
                    track_id: state.status.track_id,
                });
            }
        }
        Action::ToggleMouse => {
            state.tui_config.mouse_enabled = !state.tui_config.mouse_enabled;
            effects.push(Effect::SetMouseCapture(state.tui_config.mouse_enabled));
            effects.push(Effect::SaveTuiConfig(state.tui_config));
        }
        Action::RefreshCurrentTab => {
            effects.extend(refresh_for_tab(state));
        }
        Action::DaemonConnected(detail) => {
            state.daemon_connected = true;
            state.daemon_status_text = detail;
            effects.push(Effect::FetchQueue);
            effects.extend(refresh_for_tab(state));
        }
        Action::DaemonDisconnected(reason) => {
            state.daemon_connected = false;
            state.daemon_status_text = reason;
        }
        Action::StatusUpdated { status, now } => {
            let prev_track = state.status.track_id;
            let prev_q_size = state.status.q_size;
            let prev_q_idx = state.status.q_idx;
            state.status = status;
            state.last_status_at = now;
            state.daemon_connected = true;
            if state.status.state != PlaybackState::Playing {
                state.spectrum_active = false;
            }

            if state.status.track_id != prev_track {
                if state.status.track_id > 0 && state.tui_config.cover_mode != CoverMode::Off {
                    state.cover_req_id = state.cover_req_id.wrapping_add(1);
                    effects.push(Effect::FetchCover {
                        req_id: state.cover_req_id,
                        track_id: state.status.track_id,
                    });
                } else {
                    state.cover_track_id = 0;
                    effects.push(Effect::ClearCover);
                }
                if state.status.track_id > 0 {
                    effects.push(Effect::FetchWaveform {
                        track_id: state.status.track_id,
                        buckets: 128,
                    });
                } else {
                    state.waveform_track_id = 0;
                    state.waveform_peaks.clear();
                }
            }
            if state.status.q_size != prev_q_size || state.status.q_idx != prev_q_idx {
                effects.push(Effect::FetchQueue);
            }
        }
        Action::QueueLoaded { tracks, cursor } => {
            state.queue_selected =
                restore_selection(&tracks, state.queue_selected_id, state.queue_selected);
            state.queue_selected_id = tracks.get(state.queue_selected).map(|t| t.id);
            state.queue = tracks;
            state.queue_cursor = cursor;
        }
        Action::QueuesLoaded(queues) => {
            let active_idx = queues.iter().position(|q| q.active).unwrap_or(0);
            state.queue_modal_selected = active_idx;
            state.queues = queues;
        }
        Action::LibraryLoaded { req_id, tracks } => {
            if req_id != state.search_req_id {
                return effects;
            }
            state.library_selected =
                restore_selection(&tracks, state.library_selected_id, state.library_selected);
            state.library_selected_id = tracks.get(state.library_selected).map(|t| t.id);
            state.library_tracks = tracks;
        }
        Action::PlaylistsLoaded(playlists) => {
            state.playlist_selected = restore_playlist_selection(
                &playlists,
                state.playlist_selected_id,
                state.playlist_selected,
            );
            state.playlist_selected_id = playlists.get(state.playlist_selected).map(|p| p.id);
            state.playlists = playlists;
            if let Some(pl) = state.playlists.get(state.playlist_selected) {
                state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                effects.push(Effect::FetchPlaylistTracks {
                    req_id: state.playlist_tracks_req_id,
                    playlist_id: pl.id,
                });
            } else {
                state.playlist_tracks.clear();
                state.playlist_track_selected = 0;
            }
        }
        Action::PlaylistTracksLoaded { req_id, tracks } => {
            if req_id != state.playlist_tracks_req_id {
                return effects;
            }
            state.playlist_tracks = tracks;
            if state.playlist_tracks.is_empty() {
                state.playlist_track_selected = 0;
            } else {
                state.playlist_track_selected = state
                    .playlist_track_selected
                    .min(state.playlist_tracks.len() - 1);
            }
        }
        Action::StatsLoaded { stats, history } => {
            state.stats = Some(stats);
            state.history = history;
            if state.history.is_empty() {
                state.history_selected = 0;
            } else {
                state.history_selected = state.history_selected.min(state.history.len() - 1);
            }
        }
        Action::SettingsLoaded {
            devices,
            config,
            daemon_build_info,
        } => {
            state.devices = devices;
            state.daemon_config = config;
            if let Some(raw) = daemon_build_info {
                state.daemon_build_info = Some(BuildInfo::from_json(Some(&raw)));
            }
            clamp_selections(state);
        }
        Action::CoverLoaded { req_id, payload } => {
            if req_id != state.cover_req_id {
                return effects;
            }
            if let Some(p) = payload {
                state.cover_track_id = p.track_id;
                effects.push(Effect::DecodeCover(p));
            } else {
                state.cover_track_id = 0;
                effects.push(Effect::ClearCover);
            }
        }
        Action::SpectrumUpdated {
            active,
            bands,
            backend,
        } => {
            apply_spectrum_update(state, active, &bands, backend);
        }
        Action::VisualizerFrameUpdated {
            active,
            bands,
            backend,
            bass_energy,
            bass_punch,
            mid_punch,
            high_energy,
            overall_energy,
            reactivity,
        } => {
            apply_spectrum_update(state, active, &bands, backend);
            state.active_vis_reactivity = reactivity;
            if state.spectrum_active {
                state.vis_bass_energy = bass_energy.clamp(0.0, 1.0);
                state.vis_bass_punch = bass_punch.clamp(0.0, 1.0);
                state.vis_mid_punch = mid_punch.clamp(0.0, 1.0);
                state.vis_high_energy = high_energy.clamp(0.0, 1.0);
                state.vis_overall_energy = overall_energy.clamp(0.0, 1.0);
            } else {
                state.vis_bass_energy *= 0.85;
                state.vis_bass_punch *= 0.80;
                state.vis_mid_punch *= 0.80;
                state.vis_high_energy *= 0.85;
                state.vis_overall_energy *= 0.88;
            }
        }
        Action::DspLoaded(settings) => {
            state.dsp = settings;
        }
        Action::EqSelectDelta(delta) => {
            let next = (state.eq_selected as i32 + delta).rem_euclid(18) as usize;
            state.eq_selected = next;
        }
        Action::EqAdjust(delta) => {
            let d = &mut state.dsp;
            match state.eq_selected {
                0..=9 => {
                    d.gains_db[state.eq_selected] =
                        (d.gains_db[state.eq_selected] + f64::from(delta)).clamp(-24.0, 24.0);
                    d.eq_enabled = true;
                }
                10 => d.eq_enabled = !d.eq_enabled,
                11 => d.preamp_db = (d.preamp_db + f64::from(delta)).clamp(-36.0, 24.0),
                12 => d.limiter_enabled = !d.limiter_enabled,
                13 => d.balance = (d.balance + delta as f32 * 0.05).clamp(-1.0, 1.0),
                14 => d.mono = !d.mono,
                15 => d.crossfeed_preset = (d.crossfeed_preset + delta).rem_euclid(4),
                16 => d.speed = (d.speed + f64::from(delta) * 0.05).clamp(0.5, 2.0),
                17 => d.parametric_enabled = !d.parametric_enabled,
                _ => {}
            }
            effects.push(Effect::ApplyDsp(d.clone()));
        }
        Action::EqResetAll => {
            state.dsp.preamp_db = 0.0;
            state.dsp.gains_db = [0.0; 10];
            state.dsp.balance = 0.0;
            state.dsp.mono = false;
            state.dsp.crossfeed_preset = 0;
            state.dsp.speed = 1.0;
            effects.push(Effect::ApplyDsp(state.dsp.clone()));
        }
        Action::WaveformLoaded { track_id, peaks } => {
            if state.status.track_id == track_id {
                state.waveform_track_id = track_id;
                state.waveform_peaks = peaks;
            }
        }
        Action::OpenEqPresetsModal => {
            toggle_modal(state, Modal::EqPresets);
            if state.modal == Modal::EqPresets {
                state.eq_preset_selected = 0;
                state.eq_preset_saving = false;
                state.eq_preset_name_input.clear();
                effects.push(Effect::FetchEqPresets);
            }
        }
        Action::EqPresetsLoaded(presets) => {
            state.eq_presets = presets;
            if state.eq_preset_selected >= state.eq_presets.len() {
                state.eq_preset_selected = state.eq_presets.len().saturating_sub(1);
            }
        }
        Action::EqPresetStartSave => {
            if state.modal == Modal::EqPresets {
                state.eq_preset_saving = true;
                state.eq_preset_name_input.clear();
            }
        }
        Action::EqPresetCancelSave => {
            state.eq_preset_saving = false;
            state.eq_preset_name_input.clear();
        }
        Action::EqPresetSaveInput(ch) => {
            if state.eq_preset_saving && state.eq_preset_name_input.len() < 64 {
                state.eq_preset_name_input.push(ch);
            }
        }
        Action::EqPresetSaveBackspace => {
            if state.eq_preset_saving {
                state.eq_preset_name_input.pop();
            }
        }
        Action::EqPresetDelete => {
            if state.modal == Modal::EqPresets && !state.eq_preset_saving {
                if let Some(preset) = state.eq_presets.get(state.eq_preset_selected) {
                    effects.push(Effect::SendEqPresetDelete(preset.name.clone()));
                }
            }
        }
        Action::ErrorOccurred { message, now } => {
            state.push_error(message, now);
        }
        Action::LyricsLoaded(lyrics) => {
            state.lyrics = lyrics;
            state.lyrics_scroll = 0;
        }
        Action::BookmarksLoaded(bookmarks) => {
            state.bookmarks = bookmarks;
            state.bookmark_selected = clamp_idx(state.bookmark_selected, state.bookmarks.len());
        }
        Action::InfoMessage { message, now } => {
            state.status_banner = Some((message, now));
        }
    }

    effects
}

fn toggle_modal(state: &mut AppState, target: Modal) {
    if state.modal == target {
        state.modal = Modal::None;
        state.focus = state.prior_focus;
    } else {
        if state.modal == Modal::None {
            state.prior_focus = state.focus;
        }
        state.modal = target;
    }
}

fn refresh_for_tab(state: &mut AppState) -> Vec<Effect> {
    match state.tab {
        Tab::NowPlaying => vec![Effect::FetchQueue],
        Tab::Library => {
            state.search_req_id = state.search_req_id.wrapping_add(1);
            vec![Effect::FetchLibrary {
                req_id: state.search_req_id,
                query: state.search_query.clone(),
            }]
        }
        Tab::Playlists => vec![Effect::FetchPlaylists],
        Tab::Stats => vec![Effect::FetchStatsAndHistory],
        Tab::Settings => vec![Effect::FetchSettings],
        Tab::Eq => vec![Effect::FetchDsp],
    }
}

fn move_selection(state: &mut AppState, delta: isize, effects: &mut Vec<Effect>) {
    match state.tab {
        Tab::NowPlaying => {
            state.queue_selected = step_index(state.queue_selected, state.queue.len(), delta);
            state.queue_selected_id = state.queue.get(state.queue_selected).map(|t| t.id);
        }
        Tab::Library => {
            state.library_selected =
                step_index(state.library_selected, state.library_tracks.len(), delta);
            state.library_selected_id = state
                .library_tracks
                .get(state.library_selected)
                .map(|t| t.id);
        }
        Tab::Playlists => match state.focus {
            FocusPane::Primary => {
                let prev = state.playlist_selected;
                state.playlist_selected =
                    step_index(state.playlist_selected, state.playlists.len(), delta);
                state.playlist_selected_id =
                    state.playlists.get(state.playlist_selected).map(|p| p.id);
                if state.playlist_selected != prev {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                        effects.push(Effect::FetchPlaylistTracks {
                            req_id: state.playlist_tracks_req_id,
                            playlist_id: pl.id,
                        });
                    }
                }
            }
            FocusPane::Secondary => {
                state.playlist_track_selected = step_index(
                    state.playlist_track_selected,
                    state.playlist_tracks.len(),
                    delta,
                );
            }
        },
        Tab::Stats => match state.focused_pane {
            PaneId::StatsTopTracks => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_tracks.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_tracks_selected =
                    step_index(state.stats_top_tracks_selected, len, delta);
            }
            PaneId::StatsTopArtists => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_artists.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_artists_selected =
                    step_index(state.stats_top_artists_selected, len, delta);
            }
            PaneId::StatsTopAlbums => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_albums.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_albums_selected =
                    step_index(state.stats_top_albums_selected, len, delta);
            }
            PaneId::StatsTopGenres => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_genres.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_genres_selected =
                    step_index(state.stats_top_genres_selected, len, delta);
            }
            _ => {
                state.history_selected =
                    step_index(state.history_selected, state.history.len(), delta);
            }
        },
        Tab::Settings => {
            if state.focused_pane == PaneId::SettingsCategories {
                let prev = state.settings_category;
                state.settings_category =
                    step_index(state.settings_category, SettingsCategory::ALL.len(), delta);
                if state.settings_category != prev {
                    state.settings_item_selected = 0;
                }
            } else {
                let len = settings_item_len(state);
                state.settings_item_selected = step_index(state.settings_item_selected, len, delta);
            }
        }
        Tab::Eq => {}
    }
}

fn jump_selection(state: &mut AppState, top: bool, effects: &mut Vec<Effect>) {
    let pick = |len: usize| if top || len == 0 { 0 } else { len - 1 };
    match state.tab {
        Tab::NowPlaying => {
            state.queue_selected = pick(state.queue.len());
            state.queue_selected_id = state.queue.get(state.queue_selected).map(|t| t.id);
        }
        Tab::Library => {
            state.library_selected = pick(state.library_tracks.len());
            state.library_selected_id = state
                .library_tracks
                .get(state.library_selected)
                .map(|t| t.id);
        }
        Tab::Playlists => match state.focus {
            FocusPane::Primary => {
                let prev = state.playlist_selected;
                state.playlist_selected = pick(state.playlists.len());
                state.playlist_selected_id =
                    state.playlists.get(state.playlist_selected).map(|p| p.id);
                if state.playlist_selected != prev {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                        effects.push(Effect::FetchPlaylistTracks {
                            req_id: state.playlist_tracks_req_id,
                            playlist_id: pl.id,
                        });
                    }
                }
            }
            FocusPane::Secondary => {
                state.playlist_track_selected = pick(state.playlist_tracks.len());
            }
        },
        Tab::Stats => match state.focused_pane {
            PaneId::StatsTopTracks => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_tracks.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_tracks_selected = pick(len);
            }
            PaneId::StatsTopArtists => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_artists.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_artists_selected = pick(len);
            }
            PaneId::StatsTopAlbums => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_albums.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_albums_selected = pick(len);
            }
            PaneId::StatsTopGenres => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_genres.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_genres_selected = pick(len);
            }
            _ => {
                state.history_selected = pick(state.history.len());
            }
        },
        Tab::Settings => {
            if state.focused_pane == PaneId::SettingsCategories {
                let prev = state.settings_category;
                state.settings_category = pick(SettingsCategory::ALL.len());
                if state.settings_category != prev {
                    state.settings_item_selected = 0;
                }
            } else {
                state.settings_item_selected = pick(settings_item_len(state));
            }
        }
        Tab::Eq => {}
    }
}

fn clamp_selections(state: &mut AppState) {
    state.queue_selected = clamp_idx(state.queue_selected, state.queue.len());
    state.library_selected = clamp_idx(state.library_selected, state.library_tracks.len());
    state.playlist_selected = clamp_idx(state.playlist_selected, state.playlists.len());
    state.playlist_track_selected =
        clamp_idx(state.playlist_track_selected, state.playlist_tracks.len());
    state.history_selected = clamp_idx(state.history_selected, state.history.len());
    if let Some(s) = &state.stats {
        state.stats_top_tracks_selected = clamp_idx(
            state.stats_top_tracks_selected,
            s.top_tracks.as_ref().map_or(0, Vec::len),
        );
        state.stats_top_artists_selected = clamp_idx(
            state.stats_top_artists_selected,
            s.top_artists.as_ref().map_or(0, Vec::len),
        );
        state.stats_top_albums_selected = clamp_idx(
            state.stats_top_albums_selected,
            s.top_albums.as_ref().map_or(0, Vec::len),
        );
        state.stats_top_genres_selected = clamp_idx(
            state.stats_top_genres_selected,
            s.top_genres.as_ref().map_or(0, Vec::len),
        );
    }
    state.settings_category = clamp_idx(state.settings_category, SettingsCategory::ALL.len());
    state.settings_item_selected =
        clamp_idx(state.settings_item_selected, settings_item_len(state));
}

pub const SHORTCUT_ENTRIES: &[(&str, &str, &str)] = &[
    (
        "Global",
        "1..5",
        "Switch tabs (Now Playing / Library / Playlists / Stats / Settings)",
    ),
    (
        "Global",
        "Tab / Shift+Tab",
        "Switch focused pane / Previous tab",
    ),
    (
        "Global",
        "↑ / ↓ / PgUp / PgDn",
        "Scroll focused list (or hover + mouse wheel)",
    ),
    ("Global", "Enter", "Play, jump, or toggle selected item"),
    (
        "Global",
        "Space / n / p",
        "Play/Pause, Next, Previous track",
    ),
    ("Global", "← / →", "Seek -5s / +5s"),
    ("Global", "+ / - / m", "Volume +5% / -5% / Mute"),
    ("Global", "s / r", "Toggle Shuffle / Cycle Repeat"),
    ("Global", "M / F5", "Toggle Mouse / Refresh current tab"),
    ("Global", "? / !", "Help overlay / Error log"),
    (
        "Global",
        "q / Q",
        "Quit TUI (keep daemon) / Quit & stop daemon",
    ),
    ("Now Playing", "u", "Open Switch Queue modal"),
    (
        "Now Playing",
        "Del / Backspace",
        "Remove selected track from queue",
    ),
    (
        "Now Playing",
        "v / V",
        "Toggle Visualizer / Cycle Visualizer style",
    ),
    ("Now Playing", "c", "Cycle Cover Art mode"),
    ("Library", "/ / Ctrl+F / Esc", "Focus search / Clear search"),
    ("Library", "a", "Enqueue selected track without playing"),
    (
        "Playlists",
        "a",
        "Enqueue selected playlist track (Tracks pane)",
    ),
    (
        "Settings",
        "← / → / Enter",
        "Adjust or toggle selected setting",
    ),
];

#[must_use]
pub fn current_settings_category(state: &AppState) -> SettingsCategory {
    SettingsCategory::ALL
        .get(state.settings_category)
        .copied()
        .unwrap_or(SettingsCategory::Interface)
}

fn settings_item_len(state: &AppState) -> usize {
    match current_settings_category(state) {
        SettingsCategory::Interface => 8,
        SettingsCategory::AudioDevices => state.devices.len(),
        SettingsCategory::EngineConfig => state.daemon_config.len(),
        SettingsCategory::Shortcuts => SHORTCUT_ENTRIES.len(),
        SettingsCategory::About => {
            let mut n = 0usize;
            if let Some(ref d) = state.daemon_build_info {
                n += 9; // header + 8 fields
                if !d.libs.is_empty() {
                    n += 1;
                }
            }
            n += 7; // frontend header + 6 fields
            if !state.build_info.libs.is_empty() {
                n += 1;
            }
            n + 2 // GitHub + Website
        }
    }
}

fn activate_setting(state: &mut AppState, delta: isize, effects: &mut Vec<Effect>) {
    match current_settings_category(state) {
        SettingsCategory::Interface => {
            match state.settings_item_selected {
                0 => {
                    state.tui_config.cover_mode = state.tui_config.cover_mode.next();
                    effects.push(Effect::RebuildCoverProtocol);
                }
                1 => {
                    state.tui_config.visualizer_enabled = !state.tui_config.visualizer_enabled;
                }
                2 => {
                    state.tui_config.visualizer_style = state.tui_config.visualizer_style.next();
                }
                3 => {
                    state.tui_config.visualizer_backend = match state.tui_config.visualizer_backend
                    {
                        VisualizerBackend::Auto => VisualizerBackend::DaemonFft,
                        VisualizerBackend::DaemonFft => VisualizerBackend::Cava,
                        VisualizerBackend::Cava => VisualizerBackend::Smart,
                        VisualizerBackend::Smart => VisualizerBackend::Auto,
                    };
                }
                4 => {
                    state.tui_config.visualizer_reactivity =
                        state.tui_config.visualizer_reactivity.next();
                }
                5 => {
                    let step = if delta < 0 { -5_i16 } else { 5_i16 };
                    let next = (i16::from(state.tui_config.visualizer_fps) + step).clamp(5, 60);
                    state.tui_config.visualizer_fps = u8::try_from(next).unwrap_or(30);
                }
                6 => {
                    state.tui_config.mouse_enabled = !state.tui_config.mouse_enabled;
                    effects.push(Effect::SetMouseCapture(state.tui_config.mouse_enabled));
                }
                7 => state.tui_config.reduced_motion = !state.tui_config.reduced_motion,
                _ => return,
            }
            effects.push(Effect::SaveTuiConfig(state.tui_config));
        }
        SettingsCategory::AudioDevices => {
            if let Some(dev) = state.devices.get(state.settings_item_selected) {
                effects.push(Effect::SendSetDevice(dev.id.clone()));
            }
        }
        SettingsCategory::EngineConfig => {
            if let Some(entry) = state.daemon_config.get(state.settings_item_selected) {
                let next_val = if entry.value.eq_ignore_ascii_case("true") {
                    Some("false")
                } else if entry.value.eq_ignore_ascii_case("false") {
                    Some("true")
                } else {
                    cycle_config_enum(&entry.key, &entry.value, delta)
                };
                if let Some(val) = next_val {
                    effects.push(Effect::SendSetConfig {
                        key: entry.key.clone(),
                        value: val.to_string(),
                    });
                }
            }
        }
        SettingsCategory::Shortcuts | SettingsCategory::About => {}
    }
}

fn cycle_config_enum(key: &str, value: &str, delta: isize) -> Option<&'static str> {
    let options: &[&str] = match key {
        "queueActivationPolicy" => &["track_start", "saved_position"],
        "playingEntryPolicy" => &["finish_current", "stop_and_advance", "stop", "reject"],
        "shuffleMode" => &["upcoming", "all", "next_cycle"],
        "shuffleCyclePolicy" => &["reshuffle", "reuse"],
        "replayGain" => &["off", "track", "album"],
        "repeatDefault" => &["off", "one", "all"],
        _ => return None,
    };
    let idx = options
        .iter()
        .position(|opt| opt.eq_ignore_ascii_case(value))
        .unwrap_or(0);
    let step = if delta < 0 { options.len() - 1 } else { 1 };
    Some(options[(idx + step) % options.len()])
}

const fn set_focused_pane(state: &mut AppState, pane: PaneId) {
    state.focused_pane = pane;
    state.focus = match pane {
        PaneId::PlaylistTracks | PaneId::StatsHistory | PaneId::SettingsItems => {
            FocusPane::Secondary
        }
        _ => FocusPane::Primary,
    };
}

const fn clamp_idx(idx: usize, len: usize) -> usize {
    if len == 0 {
        0
    } else if idx >= len {
        len - 1
    } else {
        idx
    }
}

fn step_index(current: usize, len: usize, delta: isize) -> usize {
    if len == 0 {
        return 0;
    }
    if delta < 0 {
        current.saturating_sub(delta.unsigned_abs())
    } else {
        current.saturating_add(delta.unsigned_abs()).min(len - 1)
    }
}

fn restore_selection(tracks: &[Track], prev_id: Option<i64>, prev_idx: usize) -> usize {
    if tracks.is_empty() {
        return 0;
    }
    if let Some(id) = prev_id {
        if let Some(pos) = tracks.iter().position(|t| t.id == id) {
            return pos;
        }
    }
    prev_idx.min(tracks.len() - 1)
}

fn restore_playlist_selection(
    playlists: &[Playlist],
    prev_id: Option<i64>,
    prev_idx: usize,
) -> usize {
    if playlists.is_empty() {
        return 0;
    }
    if let Some(id) = prev_id {
        if let Some(pos) = playlists.iter().position(|p| p.id == id) {
            return pos;
        }
    }
    prev_idx.min(playlists.len() - 1)
}

fn apply_spectrum_update(
    state: &mut AppState,
    active: bool,
    bands: &[u8],
    backend: &'static str,
) {
    let is_playing = state.status.state == PlaybackState::Playing;
    state.spectrum_active = active && is_playing;
    state.active_vis_backend = backend;
    if !state.spectrum_active || bands.is_empty() {
        return;
    }
    if state.spectrum_bands.len() != bands.len() {
        state.spectrum_bands.resize(bands.len(), 0.0);
        state.spectrum_peaks.resize(bands.len(), 0.0);
    }
    let direct = state.tui_config.reduced_motion || backend == "cava" || backend == "smart";
    let attack = if direct { 1.0 } else { 0.35 };
    let decay = if direct { 0.0 } else { 0.90 };
    for (idx, &raw) in bands.iter().enumerate() {
        let target = if direct {
            f32::from(raw) / 255.0
        } else {
            let prev_b = f32::from(bands[idx.saturating_sub(1)]) / 255.0;
            let cur_b = f32::from(raw) / 255.0;
            let next_b = f32::from(bands[(idx + 1).min(bands.len() - 1)]) / 255.0;
            0.12 * prev_b + 0.76 * cur_b + 0.12 * next_b
        };
        let cur = state.spectrum_bands[idx];
        let next = if target >= cur {
            cur + (target - cur) * attack
        } else {
            (cur * decay).max(target)
        };
        state.spectrum_bands[idx] = next;
        state.spectrum_peaks[idx] = (state.spectrum_peaks[idx] * 0.94).max(next);
    }
}

#[cfg(test)]
mod tests {
    use std::time::Instant;

    use crate::config::TuiConfig;

    use super::*;

    fn track_with_id(id: i64, title: &str) -> Track {
        Track {
            id,
            title: title.to_string(),
            ..Track::default()
        }
    }

    #[test]
    fn stale_search_results_are_discarded() {
        let now = Instant::now();
        let mut state = AppState::new(TuiConfig::default(), now);
        let eff1 = update(&mut state, Action::SearchInput('a'));
        assert_eq!(eff1.len(), 1);
        let req1 = state.search_req_id;

        let _eff2 = update(&mut state, Action::SearchInput('b'));
        let req2 = state.search_req_id;
        assert_ne!(req1, req2);

        // Stale reply for req1 must be ignored.
        update(
            &mut state,
            Action::LibraryLoaded {
                req_id: req1,
                tracks: vec![track_with_id(1, "Old")],
            },
        );
        assert_eq!(state.library_tracks.len(), 0);

        // Current reply for req2 is applied.
        update(
            &mut state,
            Action::LibraryLoaded {
                req_id: req2,
                tracks: vec![track_with_id(2, "New")],
            },
        );
        assert_eq!(state.library_tracks.len(), 1);
        assert_eq!(state.library_tracks[0].title, "New");
    }

    #[test]
    fn queue_selection_tracks_identity_across_refresh() {
        let now = Instant::now();
        let mut state = AppState::new(TuiConfig::default(), now);
        update(
            &mut state,
            Action::QueueLoaded {
                tracks: vec![
                    track_with_id(10, "A"),
                    track_with_id(20, "B"),
                    track_with_id(30, "C"),
                ],
                cursor: Some(0),
            },
        );
        update(&mut state, Action::MoveDown);
        assert_eq!(state.queue_selected, 1);
        assert_eq!(state.queue_selected_id, Some(20));

        // Track 10 was removed; track 20 shifted to index 0.
        update(
            &mut state,
            Action::QueueLoaded {
                tracks: vec![track_with_id(20, "B"), track_with_id(30, "C")],
                cursor: Some(0),
            },
        );
        assert_eq!(state.queue_selected, 0);
        assert_eq!(state.queue_selected_id, Some(20));
    }

    #[test]
    fn modal_restores_prior_focus_on_close() {
        let now = Instant::now();
        let mut state = AppState::new(TuiConfig::default(), now);
        state.focus = FocusPane::Secondary;
        update(&mut state, Action::ToggleHelp);
        assert_eq!(state.modal, Modal::Help);
        update(&mut state, Action::CloseModal);
        assert_eq!(state.modal, Modal::None);
        assert_eq!(state.focus, FocusPane::Secondary);
    }

    #[test]
    fn paused_visualizer_decays_smoothly_instead_of_vanishing() {
        let now = Instant::now();
        let mut state = AppState::new(TuiConfig::default(), now);
        state.status.state = PlaybackState::Playing;
        update(
            &mut state,
            Action::SpectrumUpdated {
                active: true,
                bands: vec![255, 128],
                backend: "cava",
            },
        );
        assert!(state.spectrum_bands[0] > 0.9);

        // Pausing (either via StatusUpdated or inactive SpectrumUpdated) preserves
        // bars and lets Tick decay them smoothly.
        state.status.state = PlaybackState::Paused;
        update(
            &mut state,
            Action::SpectrumUpdated {
                active: false,
                bands: vec![0, 0],
                backend: "cava",
            },
        );
        assert!(!state.spectrum_active);
        assert!(state.spectrum_bands[0] > 0.9);

        update(&mut state, Action::Tick(now));
        assert!(state.spectrum_bands[0] > 0.7 && state.spectrum_bands[0] < 0.9);
    }

    #[test]
    fn select_and_cycle_all_tabs_including_eq_without_panic() {
        let now = Instant::now();
        let mut state = AppState::new(TuiConfig::default(), now);
        for tab in Tab::ALL {
            let _ = update(&mut state, Action::SelectTab(tab));
            assert_eq!(state.tab, tab);
            assert_ne!(PaneId::cycle_for_tab(tab), []);
        }
        let _ = update(&mut state, Action::SelectTab(Tab::NowPlaying));
        let _ = update(&mut state, Action::PrevTab);
        assert_eq!(state.tab, Tab::Eq);
        let _ = update(&mut state, Action::NextTab);
        assert_eq!(state.tab, Tab::NowPlaying);
    }
}
