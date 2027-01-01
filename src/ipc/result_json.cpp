#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <exception>
#include <expected>
#include <format>
#include <ipc/protocol_internal.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/ipc/protocol.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/types/format.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/json.hpp>
#include <kanariv/utils/record_json.hpp>
#include <kanariv/utils/status_format.hpp>
#include <optional>
#include <string>
#include <string_view>
#include <type_traits>
#include <utility>
#include <variant>
#include <vector>

namespace kanariv::ipc {

Json toJson(const Result& r) {
    return std::visit(
        [](const auto& v) -> Json {
            using T = std::decay_t<decltype(v)>;
            if constexpr (std::is_same_v<T, Status>) {
                Json j;
                j["type"] = "Status";
                j["state"] = std::format("{}", v.state);
                j["state_value"] = std::to_underlying(v.state);
                j["pos"] = v.pos;
                j["dur"] = v.dur;
                j["vol"] = v.vol;
                j["muted"] = v.muted;
                j["shuffle"] = v.shuffle;
                j["repeat"] = std::format("{}", v.repeat);
                j["repeat_value"] = std::to_underlying(v.repeat);
                j["track_id"] = v.track_id;
                j["title"] = v.title;
                j["artist"] = v.artist;
                j["path"] = v.path;
                j["q_size"] = v.q_size;
                j["q_idx"] = v.q_idx;
                j["version"] = v.version;
                if (!v.transition.empty())
                    j["transition"] = v.transition;
                if (v.preview_active) {
                    j["preview_active"] = true;
                    j["preview_pos"] = v.preview_pos;
                    j["preview_dur"] = v.preview_dur;
                    if (!v.preview_file.empty())
                        j["preview_file"] = v.preview_file;
                }
                if (v.ab_point_a.has_value())
                    j["ab_a"] = *v.ab_point_a;
                if (v.ab_point_b.has_value())
                    j["ab_b"] = *v.ab_point_b;
                if (!v.sleep_timer_mode.empty() && v.sleep_timer_mode != "off") {
                    j["sleep_mode"] = v.sleep_timer_mode;
                    j["sleep_rem_sec"] = v.sleep_timer_remaining_sec;
                    if (v.sleep_timer_remaining_tracks > 0)
                        j["sleep_rem_tracks"] = v.sleep_timer_remaining_tracks;
                    if (v.sleep_timer_finish_track)
                        j["sleep_finish_track"] = true;
                    if (v.sleep_timer_fade_out_sec > 0)
                        j["sleep_fade_sec"] = v.sleep_timer_fade_out_sec;
                }
                if (v.prev_track_id != 0) {
                    j["prev_track_id"] = v.prev_track_id;
                    if (!v.prev_title.empty())
                        j["prev_title"] = v.prev_title;
                    if (!v.prev_artist.empty())
                        j["prev_artist"] = v.prev_artist;
                    if (!v.prev_album.empty())
                        j["prev_album"] = v.prev_album;
                    if (!v.prev_path.empty())
                        j["prev_path"] = v.prev_path;
                    if (v.prev_dur > 0.0)
                        j["prev_dur"] = v.prev_dur;
                }
                if (v.next_track_id != 0) {
                    j["next_track_id"] = v.next_track_id;
                    if (!v.next_title.empty())
                        j["next_title"] = v.next_title;
                    if (!v.next_artist.empty())
                        j["next_artist"] = v.next_artist;
                    if (!v.next_album.empty())
                        j["next_album"] = v.next_album;
                    if (!v.next_path.empty())
                        j["next_path"] = v.next_path;
                    if (v.next_dur > 0.0)
                        j["next_dur"] = v.next_dur;
                }
                return j;
            } else if constexpr (std::is_same_v<T, QueueTracks>) {
                Json j;
                j["type"] = "QueueTracks";
                j["tracks"] = Json::array();
                for (const auto& t : v.tracks)
                    j["tracks"].push_back(kanariv::utils::trackToJson(t));
                return j;
            } else if constexpr (std::is_same_v<T, QueueAddReport>) {
                Json j;
                j["type"] = "QueueAddReport";
                j["items"] = Json::array();
                for (const auto& it : v.items) {
                    Json e = Json::object();
                    e["query"] = it.query;
                    if (it.track.id != 0)
                        e["track"] = kanariv::utils::trackToJson(it.track);
                    e["status"] = it.status;
                    if (!it.detail.empty())
                        e["detail"] = it.detail;
                    j["items"].push_back(e);
                }
                return j;
            } else if constexpr (std::is_same_v<T, QueueRemoveReport>) {
                Json j;
                j["type"] = "QueueRemoveReport";
                j["items"] = Json::array();
                for (const auto& it : v.items) {
                    Json e = Json::object();
                    e["selector"] = it.selector;
                    if (it.track.id != 0)
                        e["track"] = kanariv::utils::trackToJson(it.track);
                    e["status"] = it.status;
                    if (!it.detail.empty())
                        e["detail"] = it.detail;
                    j["items"].push_back(e);
                }
                return j;
            } else if constexpr (std::is_same_v<T, Queues>) {
                Json j;
                j["type"] = "Queues";
                j["queues"] = Json::array();
                for (const auto& q : v.entries) {
                    Json e = Json::object();
                    e["id"] = q.id;
                    e["name"] = q.name;
                    e["tracks"] = q.tracks;
                    e["active"] = q.active;
                    e["temp"] = q.temp;
                    j["queues"].push_back(e);
                }
                return j;
            } else if constexpr (std::is_same_v<T, QueueCreated>) {
                Json j;
                j["type"] = "QueueCreated";
                j["id"] = v.id;
                j["name"] = v.name;
                return j;
            } else if constexpr (std::is_same_v<T, PlaylistLoaded>) {
                Json j;
                j["type"] = "PlaylistLoaded";
                j["queue_id"] = v.queue_id;
                j["status"] = toJson(Result{v.status});
                return j;
            } else if constexpr (std::is_same_v<T, VolumeInfo>) {
                Json j;
                j["type"] = "VolumeInfo";
                j["vol"] = v.vol;
                j["muted"] = v.muted;
                return j;
            } else if constexpr (std::is_same_v<T, kanariv::types::LibraryStats>) {
                Json j;
                j["type"] = "LibraryStats";
                j["tracks"] = v.tracks;
                j["queues"] = v.queues;
                j["playlists"] = v.playlists;
                j["total_duration_ms"] = v.total_duration_ms;
                j["total_play_time_ms"] = v.total_play_time_ms;
                if (v.top_tracks) {
                    j["top_tracks"] = Json::array();
                    for (const auto& t : *v.top_tracks)
                        j["top_tracks"].push_back(kanariv::utils::trackToJson(t));
                }
                if (v.top_albums) {
                    j["top_albums"] = Json::array();
                    for (const auto& e : *v.top_albums) {
                        Json je;
                        je["name"] = e.name;
                        je["track_count"] = static_cast<int64_t>(e.track_count);
                        je["total_plays"] = e.total_plays;
                        j["top_albums"].push_back(je);
                    }
                }
                if (v.top_genres) {
                    j["top_genres"] = Json::array();
                    for (const auto& e : *v.top_genres) {
                        Json je;
                        je["name"] = e.name;
                        je["track_count"] = static_cast<int64_t>(e.track_count);
                        je["total_plays"] = e.total_plays;
                        j["top_genres"].push_back(je);
                    }
                }
                if (v.top_artists) {
                    j["top_artists"] = Json::array();
                    for (const auto& e : *v.top_artists) {
                        Json je;
                        je["name"] = e.name;
                        je["track_count"] = static_cast<int64_t>(e.track_count);
                        je["total_plays"] = e.total_plays;
                        j["top_artists"].push_back(je);
                    }
                }
                return j;
            } else if constexpr (std::is_same_v<T, Tracks>) {
                Json j;
                j["type"] = "Tracks";
                j["tracks"] = Json::array();
                for (const auto& t : v.tracks)
                    j["tracks"].push_back(kanariv::utils::trackToJson(t));
                return j;
            } else if constexpr (std::is_same_v<T, SearchResults>) {
                Json j;
                j["type"] = "SearchResults";
                j["query"] = v.query;
                j["tracks"] = Json::array();
                for (const auto& t : v.tracks)
                    j["tracks"].push_back(kanariv::utils::trackToJson(t));
                return j;
            } else if constexpr (std::is_same_v<T, ScanReport>) {
                Json j;
                j["type"] = "ScanReport";
                j["added"] = v.added;
                return j;
            } else if constexpr (std::is_same_v<T, AnalyzeReport>) {
                Json j;
                j["type"] = "AnalyzeReport";
                j["tracks"] = v.tracks;
                j["analyzed"] = v.analyzed;
                j["failed"] = v.failed;
                j["skipped"] = v.skipped;
                return j;
            } else if constexpr (std::is_same_v<T, Playlists>) {
                Json j;
                j["type"] = "Playlists";
                j["playlists"] = Json::array();
                for (const auto& p : v.playlists)
                    j["playlists"].push_back(detail::playlistToJson(p));
                return j;
            } else if constexpr (std::is_same_v<T, PlaylistData>) {
                Json j;
                j["type"] = "PlaylistData";
                j["tracks"] = Json::array();
                for (const auto& t : v.tracks)
                    j["tracks"].push_back(kanariv::utils::trackToJson(t));
                j["format"] = v.format;
                return j;
            } else if constexpr (std::is_same_v<T, PlaylistCreated>) {
                Json j;
                j["type"] = "PlaylistCreated";
                j["id"] = v.id;
                j["name"] = v.name;
                return j;
            } else if constexpr (std::is_same_v<T, PlaylistImportReport>) {
                Json j;
                j["type"] = "PlaylistImportReport";
                j["pid"] = v.pid;
                j["name"] = v.name;
                j["tracks"] = Json::array();
                for (const auto& t : v.tracks)
                    j["tracks"].push_back(kanariv::utils::trackToJson(t));
                j["matched"] = v.matched;
                j["skipped"] = v.skipped;
                j["duplicates"] = v.duplicates;
                return j;
            } else if constexpr (std::is_same_v<T, LibraryMaintenanceReport>) {
                Json j;
                j["type"] = "LibraryMaintenanceReport";
                j["tracks_checked"] = v.tracks_checked;
                j["missing_tracks"] = Json::array();
                for (const auto& t : v.missing_tracks)
                    j["missing_tracks"].push_back(kanariv::utils::trackToJson(t));
                j["duplicate_groups"] = v.duplicate_groups;
                j["duplicate_tracks"] = v.duplicate_tracks;
                return j;
            } else if constexpr (std::is_same_v<T, ConfigValue>) {
                Json j;
                j["type"] = "ConfigValue";
                j["key"] = v.key;
                j["value"] = v.value;
                return j;
            } else if constexpr (std::is_same_v<T, ConfigValues>) {
                Json j;
                j["type"] = "ConfigValues";
                j["values"] = Json::array();
                for (const auto& cv : v.values) {
                    Json kv = Json::object();
                    kv["key"] = cv.key;
                    kv["value"] = cv.value;
                    j["values"].push_back(kv);
                }
                return j;
            } else if constexpr (std::is_same_v<T, SingleTrack>) {
                Json j;
                j["type"] = "SingleTrack";
                j["track"] = kanariv::utils::trackToJson(v.track);
                if (!v.cover_mime.empty())
                    j["cover_mime"] = v.cover_mime;
                if (!v.cover_data.empty())
                    j["cover_data"] = v.cover_data;
                return j;
            } else if constexpr (std::is_same_v<T, TrackInfo>) {
                Json j;
                j["type"] = "TrackInfo";
                j["track"] = kanariv::utils::trackToJson(v.track);
                j["play_count"] = v.play_count;
                j["last_played"] = v.last_played;
                return j;
            } else if constexpr (std::is_same_v<T, types::HistoryEntry>) {
                Json j;
                j["type"] = "HistoryEntry";
                j["id"] = v.id;
                j["track_id"] = v.track_id;
                j["started_at"] = v.started_at;
                j["completed_at"] = v.completed_at;
                j["position_ms"] = v.position_ms;
                j["completion_pct"] = v.completion_pct;
                j["queue_id"] = v.queue_id;
                j["title"] = v.title;
                j["artist"] = v.artist;
                j["path"] = v.path;
                j["duration"] = v.duration;
                return j;
            } else if constexpr (std::is_same_v<T, History>) {
                Json j;
                j["type"] = "History";
                j["entries"] = Json::array();
                for (const auto& e : v.entries) {
                    Json ej;
                    ej["id"] = e.id;
                    ej["track_id"] = e.track_id;
                    ej["started_at"] = e.started_at;
                    ej["completed_at"] = e.completed_at;
                    ej["position_ms"] = e.position_ms;
                    ej["completion_pct"] = e.completion_pct;
                    ej["queue_id"] = e.queue_id;
                    ej["title"] = e.title;
                    ej["artist"] = e.artist;
                    ej["path"] = e.path;
                    ej["duration"] = e.duration;
                    j["entries"].push_back(ej);
                }
                return j;
            } else if constexpr (std::is_same_v<T, Bookmarks>) {
                Json j;
                j["type"] = "Bookmarks";
                j["entries"] = Json::array();
                for (const auto& e : v.entries) {
                    Json ej;
                    ej["id"] = e.id;
                    ej["track_id"] = e.track_id;
                    ej["position_ms"] = e.position_ms;
                    ej["note"] = e.note;
                    ej["created"] = e.created;
                    j["entries"].push_back(ej);
                }
                return j;
            } else if constexpr (std::is_same_v<T, Lyrics>) {
                Json j;
                j["type"] = "Lyrics";
                j["id"] = v.id;
                j["track_id"] = v.track_id;
                j["lrc_text"] = v.lrc_text;
                j["is_synced"] = v.is_synced;
                j["source"] = v.source;
                j["fetched_at"] = v.fetched_at;
                if (!v.lines.empty()) {
                    j["lines"] = Json::array();
                    for (const auto& line : v.lines) {
                        Json lo = Json::object();
                        if (line.time_ms.has_value())
                            lo["time_ms"] = *line.time_ms;
                        lo["text"] = line.text;
                        j["lines"].push_back(std::move(lo));
                    }
                }
                return j;
            } else if constexpr (std::is_same_v<T, TagBatchEditResult>) {
                Json j;
                j["type"] = "TagBatchEditResult";
                j["succeeded"] = v.succeeded;
                j["failed"] = v.failed;
                j["results"] = Json::array();
                for (const auto& r : v.results) {
                    Json er = Json::object();
                    if (r.id.has_value())
                        er["id"] = *r.id;
                    if (r.path.has_value())
                        er["path"] = *r.path;
                    er["field"] = r.field;
                    er["ok"] = r.ok;
                    er["error"] = r.error;
                    j["results"].push_back(std::move(er));
                }
                return j;
            } else if constexpr (std::is_same_v<T, Devices>) {
                Json j;
                j["type"] = "Devices";
                j["devices"] = Json::array();
                for (const auto& d : v.devices) {
                    Json dj;
                    dj["id"] = d.id;
                    dj["name"] = d.name;
                    dj["isDefault"] = d.isDefault;
                    j["devices"].push_back(dj);
                }
                return j;
            } else if constexpr (std::is_same_v<T, Empty>) {
                Json j;
                j["type"] = "Empty";
                return j;
            } else if constexpr (std::is_same_v<T, BuildInfo>) {
                Json j;
                j["type"] = "BuildInfo";
                j["json"] = v.json;
                return j;
            } else if constexpr (std::is_same_v<T, DspSettings>) {
                Json j;
                j["type"] = "DspSettings";
                j["eq_enabled"] = v.eq_enabled;
                j["limiter_enabled"] = v.limiter_enabled;
                j["preamp_db"] = v.preamp_db;
                j["gains_db"] = Json::array();
                for (const double g : v.gains_db) {
                    Json jg;
                    jg = g;
                    j["gains_db"].push_back(jg);
                }
                j["balance"] = static_cast<double>(v.balance);
                j["mono"] = v.mono;
                j["crossfeed_preset"] = v.crossfeed_preset;
                j["speed"] = v.speed;
                j["pitch_semitones"] = v.pitch_semitones;
                j["parametric_enabled"] = v.parametric_enabled;
                j["parametric_bands"] = Json::array();
                for (const auto& b : v.parametric_bands) {
                    Json jb;
                    jb["type"] = b.type;
                    jb["frequency_hz"] = b.frequency_hz;
                    jb["q"] = b.q;
                    jb["gain_db"] = b.gain_db;
                    jb["enabled"] = b.enabled;
                    j["parametric_bands"].push_back(jb);
                }
                return j;
            } else if constexpr (std::is_same_v<T, FolderPrefsResult>) {
                Json j;
                j["type"] = "FolderPrefsResult";
                j["items"] = Json::array();
                for (const auto& it : v.items) {
                    Json ji;
                    ji["path"] = it.path;
                    ji["remember_position"] = it.remember_position;
                    ji["excluded"] = it.excluded;
                    j["items"].push_back(ji);
                }
                return j;
            } else if constexpr (std::is_same_v<T, DuplicatesResult>) {
                Json j;
                j["type"] = "DuplicatesResult";
                j["groups"] = Json::array();
                for (const auto& g : v.groups) {
                    Json jg;
                    jg["key"] = g.key;
                    jg["tracks"] = Json::array();
                    for (const auto& tr : g.tracks) {
                        Json jt;
                        jt["id"] = tr.id;
                        jt["path"] = tr.path;
                        jt["title"] = tr.title;
                        jt["artist"] = tr.artist;
                        jt["album"] = tr.album;
                        jt["duration"] = tr.duration;
                        jt["size"] = tr.size;
                        jg["tracks"].push_back(jt);
                    }
                    j["groups"].push_back(jg);
                }
                return j;
            } else if constexpr (std::is_same_v<T, ListeningRecapResult>) {
                Json j;
                j["type"] = "ListeningRecapResult";
                const auto& r = v.recap;
                j["from_ms"] = r.from_ms;
                j["to_ms"] = r.to_ms;
                j["total_listen_ms"] = r.total_listen_ms;
                j["total_plays"] = r.total_plays;
                j["unique_tracks"] = r.unique_tracks;
                j["unique_artists"] = r.unique_artists;
                j["current_streak_days"] = r.current_streak_days;
                j["longest_streak_days"] = r.longest_streak_days;
                j["peak_hour"] = r.peak_hour;
                j["daily"] = Json::array();
                for (const auto& d : r.daily) {
                    Json jd;
                    jd["day_epoch_ms"] = d.day_epoch_ms;
                    jd["listen_ms"] = d.listen_ms;
                    jd["play_count"] = d.play_count;
                    j["daily"].push_back(jd);
                }
                auto writeTop = [&](const char* key, const std::vector<kanariv::types::TopEntity>& list) {
                    j[key] = Json::array();
                    for (const auto& e : list) {
                        Json je;
                        je["name"] = e.name;
                        je["plays"] = e.total_plays;
                        j[key].push_back(je);
                    }
                };
                writeTop("top_artists", r.top_artists);
                writeTop("top_albums", r.top_albums);
                writeTop("top_genres", r.top_genres);
                j["top_tracks"] = Json::array();
                for (const auto& tr : r.top_tracks)
                    j["top_tracks"].push_back(kanariv::utils::trackToJson(tr));
                return j;
            } else if constexpr (std::is_same_v<T, FolderTreeResult>) {
                Json j;
                j["type"] = "FolderTreeResult";
                j["parent_path"] = v.tree.parent_path;
                j["folders"] = Json::array();
                for (const auto& f : v.tree.folders) {
                    Json jf;
                    jf["path"] = f.path;
                    jf["name"] = f.name;
                    jf["track_count"] = f.track_count;
                    jf["subfolder_count"] = f.subfolder_count;
                    jf["excluded"] = f.excluded;
                    jf["remember_position"] = f.remember_position;
                    j["folders"].push_back(jf);
                }
                j["tracks"] = Json::array();
                for (const auto& tr : v.tree.tracks)
                    j["tracks"].push_back(kanariv::utils::trackToJson(tr));
                return j;
            } else if constexpr (std::is_same_v<T, DeviceProfilesResult>) {
                Json j;
                j["type"] = "DeviceProfilesResult";
                j["profiles"] = Json::array();
                for (const auto& p : v.profiles) {
                    Json jp;
                    jp["device_key"] = p.device_key;
                    jp["display_name"] = p.display_name;
                    jp["eq_preset"] = p.eq_preset;
                    jp["preamp_db"] = p.preamp_db;
                    jp["crossfeed_preset"] = p.crossfeed_preset;
                    jp["volume"] = static_cast<double>(p.volume);
                    jp["auto_apply"] = p.auto_apply;
                    j["profiles"].push_back(jp);
                }
                return j;
            } else if constexpr (std::is_same_v<T, PatternBatchResult>) {
                Json j;
                j["type"] = "PatternBatchResult";
                j["dry_run"] = v.dry_run;
                j["items"] = Json::array();
                for (const auto& it : v.items) {
                    Json ji;
                    ji["track_id"] = it.track_id;
                    ji["source"] = it.source;
                    ji["target"] = it.target;
                    ji["applied"] = it.applied;
                    if (!it.error.empty())
                        ji["error"] = it.error;
                    j["items"].push_back(ji);
                }
                return j;
            } else if constexpr (std::is_same_v<T, WaveformData>) {
                Json j;
                j["type"] = "WaveformData";
                j["path"] = v.path;
                j["total_frames"] = v.total_frames;
                j["global_peak"] = static_cast<double>(v.global_peak);
                j["peaks"] = Json::array();
                for (const std::uint8_t pk : v.peaks) {
                    Json jp;
                    jp = static_cast<std::int64_t>(pk);
                    j["peaks"].push_back(jp);
                }
                return j;
            } else if constexpr (std::is_same_v<T, EqPresets>) {
                Json j;
                j["type"] = "EqPresets";
                j["presets"] = Json::array();
                for (const auto& p : v.presets) {
                    Json jp;
                    jp["id"] = p.id;
                    jp["name"] = p.name;
                    jp["bands_json"] = p.bands_json;
                    j["presets"].push_back(jp);
                }
                return j;
            } else if constexpr (std::is_same_v<T, AudioFeatures>) {
                auto writeArr = [](Json& obj, const char* key, const std::array<float, 6>& a) {
                    obj[key] = Json::array();
                    for (const float x : a) {
                        Json jx;
                        jx = static_cast<double>(x);
                        obj[key].push_back(jx);
                    }
                };
                Json j;
                j["type"] = "AudioFeatures";
                j["active"] = v.active;
                writeArr(j, "bands", v.bands);
                writeArr(j, "envelopes", v.envelopes);
                writeArr(j, "harmonic_bands", v.harmonic_bands);
                writeArr(j, "percussive_bands", v.percussive_bands);
                j["harmonic_energy"] = static_cast<double>(v.harmonic_energy);
                j["percussive_energy"] = static_cast<double>(v.percussive_energy);
                j["harmonic_ratio"] = static_cast<double>(v.harmonic_ratio);
                j["kick_strength"] = static_cast<double>(v.kick_strength);
                j["kick_triggered"] = v.kick_triggered;
                j["snare_strength"] = static_cast<double>(v.snare_strength);
                j["snare_triggered"] = v.snare_triggered;
                j["hat_strength"] = static_cast<double>(v.hat_strength);
                j["hat_triggered"] = v.hat_triggered;
                j["overall_strength"] = static_cast<double>(v.overall_strength);
                j["overall_triggered"] = v.overall_triggered;
                j["centroid_hz"] = static_cast<double>(v.centroid_hz);
                j["flatness"] = static_cast<double>(v.flatness);
                j["rolloff_hz"] = static_cast<double>(v.rolloff_hz);
                j["rms"] = static_cast<double>(v.rms);
                j["peak"] = static_cast<double>(v.peak);
                j["crest_factor"] = static_cast<double>(v.crest_factor);
                j["bpm"] = static_cast<double>(v.bpm);
                j["beat_confidence"] = static_cast<double>(v.beat_confidence);
                j["beat_phase"] = static_cast<double>(v.beat_phase);
                j["frame_index"] = static_cast<std::int64_t>(v.frame_index);
                return j;
            } else if constexpr (std::is_same_v<T, Spectrum>) {
                Json j;
                j["type"] = "Spectrum";
                j["active"] = v.active;
                j["bands"] = Json::array();
                for (const std::uint8_t b : v.bands) {
                    Json jb;
                    jb = static_cast<int>(b);
                    j["bands"].push_back(jb);
                }
                return j;
            } else if constexpr (std::is_same_v<T, VisualizerFrame>) {
                Json j;
                j["type"] = "VisualizerFrame";
                j["active"] = v.active;
                j["bands"] = Json::array();
                for (const std::uint8_t b : v.bands) {
                    Json jb;
                    jb = static_cast<int>(b);
                    j["bands"].push_back(jb);
                }
                j["bass_energy"] = static_cast<double>(v.bass_energy);
                j["bass_punch"] = static_cast<double>(v.bass_punch);
                j["mid_punch"] = static_cast<double>(v.mid_punch);
                j["high_energy"] = static_cast<double>(v.high_energy);
                j["overall_energy"] = static_cast<double>(v.overall_energy);
                j["backend"] = v.backend;
                j["reactivity"] = v.reactivity;
                return j;
            } else {
                Json j;
                j["type"] = "Unknown";
                return j;
            }
        },
        r);
}

kanariv::utils::Expected<Result> resultFromJson(const Json& j) {
    try {
        if (!j.contains("type") || !j["type"].isString()) {
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "missing Result type")};
        }
        std::string t = j["type"].getOrThrow<std::string>();
        if (t == "Status") {
            Status s{};
            if (j.contains("state") && j["state"].isString()) {
                auto ps = kanariv::types::parsePlaybackState(j["state"].getOrThrow<std::string>());
                if (!ps)
                    return std::unexpected{kanariv::utils::makeError(
                        kanariv::utils::StatusCode::InvalidArg, "unknown PlaybackState")};
                s.state = *ps;
            } else if (j.contains("state_value") && j["state_value"].isNumber()) {
                int v = j["state_value"].getOrThrow<int>();
                s.state = static_cast<kanariv::types::PlaybackState>(v);
            }
            if (j.contains("pos") && j["pos"].isNumber())
                s.pos = j["pos"].getOrThrow<double>();
            if (j.contains("dur") && j["dur"].isNumber())
                s.dur = j["dur"].getOrThrow<double>();
            if (j.contains("vol") && j["vol"].isNumber())
                s.vol = j["vol"].getOrThrow<float>();
            if (j.contains("muted") && j["muted"].isBoolean())
                s.muted = j["muted"].getOrThrow<bool>();
            if (j.contains("shuffle") && j["shuffle"].isBoolean())
                s.shuffle = j["shuffle"].getOrThrow<bool>();
            if (j.contains("repeat") && j["repeat"].isString()) {
                auto rm = kanariv::types::parseRepeatMode(j["repeat"].getOrThrow<std::string>());
                if (!rm)
                    return std::unexpected{kanariv::utils::makeError(
                        kanariv::utils::StatusCode::InvalidArg, "unknown RepeatMode")};
                s.repeat = *rm;
            } else if (j.contains("repeat_value") && j["repeat_value"].isNumber()) {
                int v = j["repeat_value"].getOrThrow<int>();
                s.repeat = static_cast<kanariv::types::RepeatMode>(v);
            }
            if (j.contains("track_id") && j["track_id"].isNumber())
                s.track_id = j["track_id"].getOrThrow<int64_t>();
            if (j.contains("title") && j["title"].isString())
                s.title = j["title"].getOrThrow<std::string>();
            if (j.contains("artist") && j["artist"].isString())
                s.artist = j["artist"].getOrThrow<std::string>();
            if (j.contains("path") && j["path"].isString())
                s.path = j["path"].getOrThrow<std::string>();
            if (j.contains("q_size") && j["q_size"].isNumber())
                s.q_size = j["q_size"].getOrThrow<std::size_t>();
            if (j.contains("q_idx") && j["q_idx"].isNumber())
                s.q_idx = j["q_idx"].getOrThrow<std::size_t>();
            if (j.contains("version") && j["version"].isString())
                s.version = j["version"].getOrThrow<std::string>();
            if (j.contains("transition") && j["transition"].isString())
                s.transition = j["transition"].getOrThrow<std::string>();
            if (j.contains("preview_active") && j["preview_active"].isBoolean())
                s.preview_active = j["preview_active"].getOrThrow<bool>();
            if (j.contains("preview_pos") && j["preview_pos"].isNumber())
                s.preview_pos = j["preview_pos"].getOrThrow<double>();
            if (j.contains("preview_dur") && j["preview_dur"].isNumber())
                s.preview_dur = j["preview_dur"].getOrThrow<double>();
            if (j.contains("preview_file") && j["preview_file"].isString())
                s.preview_file = j["preview_file"].getOrThrow<std::string>();
            if (j.contains("ab_a") && j["ab_a"].isNumber())
                s.ab_point_a = j["ab_a"].getOrThrow<double>();
            if (j.contains("ab_b") && j["ab_b"].isNumber())
                s.ab_point_b = j["ab_b"].getOrThrow<double>();
            if (j.contains("sleep_mode") && j["sleep_mode"].isString())
                s.sleep_timer_mode = j["sleep_mode"].getOrThrow<std::string>();
            if (j.contains("sleep_rem_sec") && j["sleep_rem_sec"].isNumber())
                s.sleep_timer_remaining_sec = j["sleep_rem_sec"].getOrThrow<int64_t>();
            if (j.contains("sleep_rem_tracks") && j["sleep_rem_tracks"].isNumber())
                s.sleep_timer_remaining_tracks = j["sleep_rem_tracks"].getOrThrow<int32_t>();
            if (j.contains("sleep_finish_track") && j["sleep_finish_track"].isBoolean())
                s.sleep_timer_finish_track = j["sleep_finish_track"].getOrThrow<bool>();
            if (j.contains("sleep_fade_sec") && j["sleep_fade_sec"].isNumber())
                s.sleep_timer_fade_out_sec = j["sleep_fade_sec"].getOrThrow<int32_t>();
            if (j.contains("prev_track_id") && j["prev_track_id"].isNumber())
                s.prev_track_id = j["prev_track_id"].getOrThrow<int64_t>();
            if (j.contains("prev_title") && j["prev_title"].isString())
                s.prev_title = j["prev_title"].getOrThrow<std::string>();
            if (j.contains("prev_artist") && j["prev_artist"].isString())
                s.prev_artist = j["prev_artist"].getOrThrow<std::string>();
            if (j.contains("prev_album") && j["prev_album"].isString())
                s.prev_album = j["prev_album"].getOrThrow<std::string>();
            if (j.contains("prev_path") && j["prev_path"].isString())
                s.prev_path = j["prev_path"].getOrThrow<std::string>();
            if (j.contains("prev_dur") && j["prev_dur"].isNumber())
                s.prev_dur = j["prev_dur"].getOrThrow<double>();
            if (j.contains("next_track_id") && j["next_track_id"].isNumber())
                s.next_track_id = j["next_track_id"].getOrThrow<int64_t>();
            if (j.contains("next_title") && j["next_title"].isString())
                s.next_title = j["next_title"].getOrThrow<std::string>();
            if (j.contains("next_artist") && j["next_artist"].isString())
                s.next_artist = j["next_artist"].getOrThrow<std::string>();
            if (j.contains("next_album") && j["next_album"].isString())
                s.next_album = j["next_album"].getOrThrow<std::string>();
            if (j.contains("next_path") && j["next_path"].isString())
                s.next_path = j["next_path"].getOrThrow<std::string>();
            if (j.contains("next_dur") && j["next_dur"].isNumber())
                s.next_dur = j["next_dur"].getOrThrow<double>();
            return Result{std::move(s)};
        }
        if (t == "QueueTracks") {
            QueueTracks qt{};
            if (j.contains("tracks") && j["tracks"].isArray()) {
                const Json tracks = j["tracks"];
                for (std::size_t ti = 0, tn = tracks.size(); ti < tn; ++ti) {
                    auto jt = tracks.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    auto tr = kanariv::utils::trackFromJson(*jt);
                    if (!tr)
                        return std::unexpected{tr.error()};
                    qt.tracks.push_back(std::move(*tr));
                }
            }
            return Result{std::move(qt)};
        }
        if (t == "QueueAddReport" || t == "QueueRemoveReport") {
            const bool adding = t == "QueueAddReport";
            QueueAddReport addReport{};
            QueueRemoveReport removeReport{};
            if (j.contains("items") && j["items"].isArray()) {
                const Json items = j["items"];
                for (std::size_t ii = 0, in = items.size(); ii < in; ++ii) {
                    auto je = items.at(ii);
                    if (!je)
                        return std::unexpected{je.error()};
                    const Json& item = *je;
                    kanariv::types::TrackRow track{};
                    if (item.contains("track")) {
                        auto tr = kanariv::utils::trackFromJson(item["track"]);
                        if (!tr)
                            return std::unexpected{tr.error()};
                        track = std::move(*tr);
                    }
                    std::string detail;
                    if (auto d = item.at("detail"); d && d->isString())
                        detail = d->getOrThrow<std::string>();
                    if (adding) {
                        QueueAddItem it{};
                        if (auto q = item.at("query"); q && q->isString())
                            it.query = q->getOrThrow<std::string>();
                        if (auto s = item.at("status"); s && s->isString())
                            it.status = s->getOrThrow<std::string>();
                        it.track = std::move(track);
                        it.detail = std::move(detail);
                        addReport.items.push_back(std::move(it));
                    } else {
                        QueueRemoveItem it{};
                        if (auto s = item.at("selector"); s && s->isString())
                            it.selector = s->getOrThrow<std::string>();
                        if (auto st = item.at("status"); st && st->isString())
                            it.status = st->getOrThrow<std::string>();
                        it.track = std::move(track);
                        it.detail = std::move(detail);
                        removeReport.items.push_back(std::move(it));
                    }
                }
            }
            if (adding)
                return Result{std::move(addReport)};
            return Result{std::move(removeReport)};
        }
        if (t == "Queues") {
            Queues qs{};
            if (j.contains("queues") && j["queues"].isArray()) {
                const Json arr = j["queues"];
                for (std::size_t qi = 0, qn = arr.size(); qi < qn; ++qi) {
                    auto je = arr.at(qi);
                    if (!je)
                        return std::unexpected{je.error()};
                    QueueEntry e{};
                    if (auto idExp = je->at("id"); idExp && idExp->isNumber())
                        e.id = idExp->getOrThrow<int64_t>();
                    if (auto nameExp = je->at("name"); nameExp && nameExp->isString())
                        e.name = nameExp->getOrThrow<std::string>();
                    if (auto trExp = je->at("tracks"); trExp && trExp->isNumber())
                        e.tracks = trExp->getOrThrow<std::size_t>();
                    if (auto acExp = je->at("active"); acExp && acExp->isBoolean())
                        e.active = acExp->getOrThrow<bool>();
                    if (auto tmExp = je->at("temp"); tmExp && tmExp->isBoolean())
                        e.temp = tmExp->getOrThrow<bool>();
                    qs.entries.push_back(std::move(e));
                }
            }
            return Result{std::move(qs)};
        }
        if (t == "QueueCreated") {
            QueueCreated q{};
            if (j.contains("id") && j["id"].isNumber())
                q.id = j["id"].getOrThrow<int64_t>();
            if (j.contains("name") && j["name"].isString())
                q.name = j["name"].getOrThrow<std::string>();
            return Result{std::move(q)};
        }
        if (t == "PlaylistLoaded") {
            PlaylistLoaded p{};
            if (j.contains("queue_id") && j["queue_id"].isNumber())
                p.queue_id = j["queue_id"].getOrThrow<int64_t>();
            if (j.contains("status")) {
                auto sub = resultFromJson(j["status"]);
                if (!sub)
                    return std::unexpected{sub.error()};
                if (auto* st = std::get_if<Status>(&*sub))
                    p.status = std::move(*st);
                else
                    return std::unexpected{kanariv::utils::makeError(
                        kanariv::utils::StatusCode::Corrupt, "PlaylistLoaded status not a Status")};
            }
            return Result{std::move(p)};
        }
        if (t == "VolumeInfo") {
            VolumeInfo vi{};
            if (j.contains("vol") && j["vol"].isNumber())
                vi.vol = j["vol"].getOrThrow<float>();
            if (j.contains("muted") && j["muted"].isBoolean())
                vi.muted = j["muted"].getOrThrow<bool>();
            return Result{std::move(vi)};
        }
        if (t == "LibraryStats" || t == "LibraryStatsDetailed") {
            kanariv::types::LibraryStats ls{};
            if (j.contains("tracks") && j["tracks"].isNumber())
                ls.tracks = j["tracks"].getOrThrow<std::size_t>();
            if (j.contains("queues") && j["queues"].isNumber())
                ls.queues = j["queues"].getOrThrow<std::size_t>();
            if (j.contains("playlists") && j["playlists"].isNumber())
                ls.playlists = j["playlists"].getOrThrow<std::size_t>();
            if (j.contains("total_duration_ms") && j["total_duration_ms"].isNumber())
                ls.total_duration_ms = j["total_duration_ms"].getOrThrow<int64_t>();
            if (j.contains("total_play_time_ms") && j["total_play_time_ms"].isNumber())
                ls.total_play_time_ms = j["total_play_time_ms"].getOrThrow<int64_t>();
            if (j.contains("top_tracks") && j["top_tracks"].isArray()) {
                ls.top_tracks.emplace();
                const Json topTracks = j["top_tracks"];
                for (std::size_t ti = 0, tn = topTracks.size(); ti < tn; ++ti) {
                    auto jt = topTracks.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    auto tr = kanariv::utils::trackFromJson(*jt);
                    if (!tr)
                        return std::unexpected{tr.error()};
                    ls.top_tracks->push_back(std::move(*tr));
                }
            } else if (t == "LibraryStatsDetailed") {
                ls.top_tracks.emplace();
            }
            if (j.contains("top_albums") && j["top_albums"].isArray()) {
                ls.top_albums.emplace();
                const Json topAlbums = j["top_albums"];
                for (std::size_t ti = 0, tn = topAlbums.size(); ti < tn; ++ti) {
                    auto jt = topAlbums.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    const Json& jo = *jt;
                    kanariv::types::TopEntity e;
                    if (jo.contains("name") && jo["name"].isString())
                        e.name = jo["name"].getOrThrow<std::string>();
                    if (jo.contains("track_count") && jo["track_count"].isNumber())
                        e.track_count =
                            static_cast<std::size_t>(jo["track_count"].getOrThrow<int64_t>());
                    if (jo.contains("total_plays") && jo["total_plays"].isNumber())
                        e.total_plays = jo["total_plays"].getOrThrow<int64_t>();
                    ls.top_albums->push_back(std::move(e));
                }
            }
            if (j.contains("top_genres") && j["top_genres"].isArray()) {
                ls.top_genres.emplace();
                const Json topGenres = j["top_genres"];
                for (std::size_t ti = 0, tn = topGenres.size(); ti < tn; ++ti) {
                    auto jt = topGenres.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    const Json& jo = *jt;
                    kanariv::types::TopEntity e;
                    if (jo.contains("name") && jo["name"].isString())
                        e.name = jo["name"].getOrThrow<std::string>();
                    if (jo.contains("track_count") && jo["track_count"].isNumber())
                        e.track_count =
                            static_cast<std::size_t>(jo["track_count"].getOrThrow<int64_t>());
                    if (jo.contains("total_plays") && jo["total_plays"].isNumber())
                        e.total_plays = jo["total_plays"].getOrThrow<int64_t>();
                    ls.top_genres->push_back(std::move(e));
                }
            }
            if (j.contains("top_artists") && j["top_artists"].isArray()) {
                ls.top_artists.emplace();
                const Json topArtists = j["top_artists"];
                for (std::size_t ti = 0, tn = topArtists.size(); ti < tn; ++ti) {
                    auto jt = topArtists.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    const Json& jo = *jt;
                    kanariv::types::TopEntity e;
                    if (jo.contains("name") && jo["name"].isString())
                        e.name = jo["name"].getOrThrow<std::string>();
                    if (jo.contains("track_count") && jo["track_count"].isNumber())
                        e.track_count =
                            static_cast<std::size_t>(jo["track_count"].getOrThrow<int64_t>());
                    if (jo.contains("total_plays") && jo["total_plays"].isNumber())
                        e.total_plays = jo["total_plays"].getOrThrow<int64_t>();
                    ls.top_artists->push_back(std::move(e));
                }
            }
            return Result{std::move(ls)};
        }
        if (t == "Tracks") {
            Tracks trs{};
            if (j.contains("tracks") && j["tracks"].isArray()) {
                const Json tracks = j["tracks"];
                for (std::size_t ti = 0, tn = tracks.size(); ti < tn; ++ti) {
                    auto jt = tracks.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    auto tr = kanariv::utils::trackFromJson(*jt);
                    if (!tr)
                        return std::unexpected{tr.error()};
                    trs.tracks.push_back(std::move(*tr));
                }
            }
            return Result{std::move(trs)};
        }
        if (t == "SearchResults") {
            SearchResults sr{};
            if (j.contains("query") && j["query"].isString())
                sr.query = j["query"].getOrThrow<std::string>();
            if (j.contains("tracks") && j["tracks"].isArray()) {
                const Json tracks = j["tracks"];
                for (std::size_t ti = 0, tn = tracks.size(); ti < tn; ++ti) {
                    auto jt = tracks.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    auto tr = kanariv::utils::trackFromJson(*jt);
                    if (!tr)
                        return std::unexpected{tr.error()};
                    sr.tracks.push_back(std::move(*tr));
                }
            }
            return Result{std::move(sr)};
        }
        if (t == "ScanReport") {
            ScanReport sr{};
            if (j.contains("added") && j["added"].isNumber())
                sr.added = j["added"].getOrThrow<std::size_t>();
            return Result{std::move(sr)};
        }
        if (t == "AnalyzeReport") {
            AnalyzeReport ar{};
            if (j.contains("tracks") && j["tracks"].isNumber())
                ar.tracks = j["tracks"].getOrThrow<int64_t>();
            if (j.contains("analyzed") && j["analyzed"].isNumber())
                ar.analyzed = j["analyzed"].getOrThrow<int64_t>();
            if (j.contains("failed") && j["failed"].isNumber())
                ar.failed = j["failed"].getOrThrow<int64_t>();
            if (j.contains("skipped") && j["skipped"].isNumber())
                ar.skipped = j["skipped"].getOrThrow<int64_t>();
            return Result{std::move(ar)};
        }
        if (t == "Playlists") {
            Playlists pl{};
            if (j.contains("playlists") && j["playlists"].isArray()) {
                const Json playlists = j["playlists"];
                for (std::size_t pi = 0, pn = playlists.size(); pi < pn; ++pi) {
                    auto jp = playlists.at(pi);
                    if (!jp)
                        return std::unexpected{jp.error()};
                    auto pr = detail::playlistFromJson(*jp);
                    if (!pr)
                        return std::unexpected{pr.error()};
                    pl.playlists.push_back(std::move(*pr));
                }
            }
            return Result{std::move(pl)};
        }
        if (t == "PlaylistData") {
            PlaylistData pd{};
            if (j.contains("tracks") && j["tracks"].isArray()) {
                const Json tracks = j["tracks"];
                for (std::size_t ti = 0, tn = tracks.size(); ti < tn; ++ti) {
                    auto jt = tracks.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    auto tr = kanariv::utils::trackFromJson(*jt);
                    if (!tr)
                        return std::unexpected{tr.error()};
                    pd.tracks.push_back(std::move(*tr));
                }
            }
            if (j.contains("format") && j["format"].isString())
                pd.format = j["format"].getOrThrow<std::string>();
            return Result{std::move(pd)};
        }
        if (t == "PlaylistCreated") {
            PlaylistCreated p{};
            if (j.contains("id") && j["id"].isNumber())
                p.id = j["id"].getOrThrow<int64_t>();
            if (j.contains("name") && j["name"].isString())
                p.name = j["name"].getOrThrow<std::string>();
            return Result{std::move(p)};
        }
        if (t == "PlaylistImportReport") {
            PlaylistImportReport r{};
            if (j.contains("pid") && j["pid"].isNumber())
                r.pid = j["pid"].getOrThrow<int64_t>();
            if (j.contains("name") && j["name"].isString())
                r.name = j["name"].getOrThrow<std::string>();
            if (j.contains("tracks") && j["tracks"].isArray()) {
                const Json tracks = j["tracks"];
                for (std::size_t ti = 0, tn = tracks.size(); ti < tn; ++ti) {
                    auto jt = tracks.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    auto tr = kanariv::utils::trackFromJson(*jt);
                    if (!tr)
                        return std::unexpected{tr.error()};
                    r.tracks.push_back(std::move(*tr));
                }
            }
            if (j.contains("matched") && j["matched"].isNumber())
                r.matched = j["matched"].getOrThrow<std::size_t>();
            if (j.contains("skipped") && j["skipped"].isNumber())
                r.skipped = j["skipped"].getOrThrow<std::size_t>();
            if (j.contains("duplicates") && j["duplicates"].isNumber())
                r.duplicates = j["duplicates"].getOrThrow<std::size_t>();
            return Result{std::move(r)};
        }
        if (t == "LibraryMaintenanceReport") {
            LibraryMaintenanceReport r{};
            if (j.contains("tracks_checked") && j["tracks_checked"].isNumber())
                r.tracks_checked = j["tracks_checked"].getOrThrow<std::size_t>();
            if (j.contains("missing_tracks") && j["missing_tracks"].isArray()) {
                const Json tracks = j["missing_tracks"];
                for (std::size_t ti = 0, tn = tracks.size(); ti < tn; ++ti) {
                    auto jt = tracks.at(ti);
                    if (!jt)
                        return std::unexpected{jt.error()};
                    auto tr = kanariv::utils::trackFromJson(*jt);
                    if (!tr)
                        return std::unexpected{tr.error()};
                    r.missing_tracks.push_back(std::move(*tr));
                }
            }
            if (j.contains("duplicate_groups") && j["duplicate_groups"].isNumber())
                r.duplicate_groups = j["duplicate_groups"].getOrThrow<std::size_t>();
            if (j.contains("duplicate_tracks") && j["duplicate_tracks"].isNumber())
                r.duplicate_tracks = j["duplicate_tracks"].getOrThrow<std::size_t>();
            return Result{std::move(r)};
        }
        if (t == "ConfigValue") {
            ConfigValue cv{};
            if (j.contains("key") && j["key"].isString())
                cv.key = j["key"].getOrThrow<std::string>();
            if (j.contains("value") && j["value"].isString())
                cv.value = j["value"].getOrThrow<std::string>();
            return Result{std::move(cv)};
        }
        if (t == "ConfigValues") {
            ConfigValues cvs{};
            if (j.contains("values") && j["values"].isArray()) {
                const Json values = j["values"];
                for (std::size_t vi = 0, vn = values.size(); vi < vn; ++vi) {
                    auto jvExp = values.at(vi);
                    if (!jvExp)
                        return std::unexpected{jvExp.error()};
                    const Json jv = std::move(*jvExp);
                    ConfigValue cv{};
                    if (jv.contains("key") && jv["key"].isString())
                        cv.key = jv["key"].getOrThrow<std::string>();
                    if (jv.contains("value") && jv["value"].isString())
                        cv.value = jv["value"].getOrThrow<std::string>();
                    cvs.values.push_back(std::move(cv));
                }
            }
            return Result{std::move(cvs)};
        }
        if (t == "SingleTrack") {
            SingleTrack st{};
            if (j.contains("track")) {
                auto tr = kanariv::utils::trackFromJson(j["track"]);
                if (!tr)
                    return std::unexpected{tr.error()};
                st.track = std::move(*tr);
            } else if (j.contains("id")) {
                // legacy: track fields directly in object
                auto tr = kanariv::utils::trackFromJson(j);
                if (!tr)
                    return std::unexpected{tr.error()};
                st.track = std::move(*tr);
            }
            if (j.contains("cover_mime") && j["cover_mime"].isString())
                st.cover_mime = j["cover_mime"].getOrThrow<std::string>();
            if (j.contains("cover_data") && j["cover_data"].isString())
                st.cover_data = j["cover_data"].getOrThrow<std::string>();
            return Result{std::move(st)};
        }
        if (t == "TrackInfo") {
            TrackInfo ti{};
            if (j.contains("track")) {
                auto tr = kanariv::utils::trackFromJson(j["track"]);
                if (!tr)
                    return std::unexpected{tr.error()};
                ti.track = std::move(*tr);
            }
            if (j.contains("play_count") && j["play_count"].isNumber())
                ti.play_count = j["play_count"].getOrThrow<int64_t>();
            if (j.contains("last_played") && j["last_played"].isNumber())
                ti.last_played = j["last_played"].getOrThrow<int64_t>();
            return Result{std::move(ti)};
        }
        if (t == "History") {
            History h{};
            if (j.contains("entries") && j["entries"].isArray()) {
                const Json entries = j["entries"];
                for (std::size_t ei = 0, en = entries.size(); ei < en; ++ei) {
                    auto jeExp = entries.at(ei);
                    if (!jeExp)
                        return std::unexpected{jeExp.error()};
                    const Json je = std::move(*jeExp);
                    types::HistoryEntry e{};
                    if (je.contains("id") && je["id"].isNumber())
                        e.id = je["id"].getOrThrow<int64_t>();
                    if (je.contains("track_id") && je["track_id"].isNumber())
                        e.track_id = je["track_id"].getOrThrow<int64_t>();
                    if (je.contains("started_at") && je["started_at"].isNumber())
                        e.started_at = je["started_at"].getOrThrow<int64_t>();
                    if (je.contains("completed_at") && je["completed_at"].isNumber())
                        e.completed_at = je["completed_at"].getOrThrow<int64_t>();
                    if (je.contains("position_ms") && je["position_ms"].isNumber())
                        e.position_ms = je["position_ms"].getOrThrow<int64_t>();
                    if (je.contains("completion_pct") && je["completion_pct"].isNumber())
                        e.completion_pct = je["completion_pct"].getOrThrow<double>();
                    if (je.contains("queue_id") && je["queue_id"].isNumber())
                        e.queue_id = je["queue_id"].getOrThrow<int64_t>();
                    if (je.contains("title") && je["title"].isString())
                        e.title = je["title"].getOrThrow<std::string>();
                    if (je.contains("artist") && je["artist"].isString())
                        e.artist = je["artist"].getOrThrow<std::string>();
                    if (je.contains("path") && je["path"].isString())
                        e.path = je["path"].getOrThrow<std::string>();
                    if (je.contains("duration") && je["duration"].isNumber())
                        e.duration = je["duration"].getOrThrow<double>();
                    h.entries.push_back(std::move(e));
                }
            }
            return Result{std::move(h)};
        }
        if (t == "Bookmarks") {
            Bookmarks b{};
            if (j.contains("entries") && j["entries"].isArray()) {
                const Json entries = j["entries"];
                for (std::size_t bi = 0, bn = entries.size(); bi < bn; ++bi) {
                    auto jbExp = entries.at(bi);
                    if (!jbExp)
                        return std::unexpected{jbExp.error()};
                    const Json jb = std::move(*jbExp);
                    types::Bookmark e{};
                    if (jb.contains("id") && jb["id"].isNumber())
                        e.id = jb["id"].getOrThrow<int64_t>();
                    if (jb.contains("track_id") && jb["track_id"].isNumber())
                        e.track_id = jb["track_id"].getOrThrow<int64_t>();
                    if (jb.contains("position_ms") && jb["position_ms"].isNumber())
                        e.position_ms = jb["position_ms"].getOrThrow<int64_t>();
                    if (jb.contains("note") && jb["note"].isString())
                        e.note = jb["note"].getOrThrow<std::string>();
                    if (jb.contains("created") && jb["created"].isNumber())
                        e.created = jb["created"].getOrThrow<int64_t>();
                    b.entries.push_back(std::move(e));
                }
            }
            return Result{std::move(b)};
        }
        if (t == "Lyrics") {
            Lyrics l{};
            if (j.contains("id") && j["id"].isNumber())
                l.id = j["id"].getOrThrow<int64_t>();
            if (j.contains("track_id") && j["track_id"].isNumber())
                l.track_id = j["track_id"].getOrThrow<int64_t>();
            if (j.contains("lrc_text") && j["lrc_text"].isString())
                l.lrc_text = j["lrc_text"].getOrThrow<std::string>();
            if (j.contains("is_synced") && j["is_synced"].isBoolean())
                l.is_synced = j["is_synced"].getOrThrow<bool>();
            if (j.contains("source") && j["source"].isString())
                l.source = j["source"].getOrThrow<std::string>();
            if (j.contains("fetched_at") && j["fetched_at"].isNumber())
                l.fetched_at = j["fetched_at"].getOrThrow<int64_t>();
            if (j.contains("lines") && j["lines"].isArray()) {
                for (std::size_t i = 0; i < j["lines"].size(); ++i) {
                    const auto& item = j["lines"][i];
                    if (!item.isObject())
                        continue;
                    LyricLine ln{};
                    if (item.contains("time_ms") && item["time_ms"].isNumber())
                        ln.time_ms = item["time_ms"].getOrThrow<int64_t>();
                    if (item.contains("text") && item["text"].isString())
                        ln.text = item["text"].getOrThrow<std::string>();
                    l.lines.push_back(std::move(ln));
                }
            }
            return Result{std::move(l)};
        }
        if (t == "TagBatchEditResult") {
            TagBatchEditResult r{};
            if (j.contains("succeeded") && j["succeeded"].isNumber())
                r.succeeded = j["succeeded"].getOrThrow<int64_t>();
            if (j.contains("failed") && j["failed"].isNumber())
                r.failed = j["failed"].getOrThrow<int64_t>();
            if (j.contains("results") && j["results"].isArray()) {
                const Json arr = j["results"];
                for (std::size_t ri = 0, rn = arr.size(); ri < rn; ++ri) {
                    auto jreExp = arr.at(ri);
                    if (!jreExp)
                        return std::unexpected{jreExp.error()};
                    const Json jre = std::move(*jreExp);
                    TagBatchEditEntryResult er{};
                    if (jre.contains("id") && jre["id"].isNumber())
                        er.id = jre["id"].getOrThrow<int64_t>();
                    if (jre.contains("path") && jre["path"].isString())
                        er.path = jre["path"].getOrThrow<std::string>();
                    if (jre.contains("field") && jre["field"].isString())
                        er.field = jre["field"].getOrThrow<std::string>();
                    if (jre.contains("ok") && jre["ok"].isBoolean())
                        er.ok = jre["ok"].getOrThrow<bool>();
                    if (jre.contains("error") && jre["error"].isString())
                        er.error = jre["error"].getOrThrow<std::string>();
                    r.results.push_back(std::move(er));
                }
            }
            return Result{std::move(r)};
        }
        if (t == "Devices") {
            Devices d{};
            if (j.contains("devices") && j["devices"].isArray()) {
                const Json devices = j["devices"];
                for (std::size_t di_ = 0, dn = devices.size(); di_ < dn; ++di_) {
                    auto jdExp = devices.at(di_);
                    if (!jdExp)
                        return std::unexpected{jdExp.error()};
                    const Json jd = std::move(*jdExp);
                    types::DeviceInfo di{};
                    if (jd.contains("id") && jd["id"].isString())
                        di.id = jd["id"].getOrThrow<std::string>();
                    if (jd.contains("name") && jd["name"].isString())
                        di.name = jd["name"].getOrThrow<std::string>();
                    if (jd.contains("isDefault") && jd["isDefault"].isBoolean())
                        di.isDefault = jd["isDefault"].getOrThrow<bool>();
                    d.devices.push_back(std::move(di));
                }
            }
            return Result{std::move(d)};
        }
        if (t == "Empty") {
            return Result{Empty{}};
        }
        if (t == "BuildInfo") {
            BuildInfo bi{};
            if (j.contains("json") && j["json"].isString())
                bi.json = j["json"].getOrThrow<std::string>();
            return Result{bi};
        }
        if (t == "DspSettings") {
            DspSettings ds{};
            if (j.contains("eq_enabled") && j["eq_enabled"].isBoolean())
                ds.eq_enabled = j["eq_enabled"].getOrThrow<bool>();
            if (j.contains("limiter_enabled") && j["limiter_enabled"].isBoolean())
                ds.limiter_enabled = j["limiter_enabled"].getOrThrow<bool>();
            if (j.contains("preamp_db") && j["preamp_db"].isNumber())
                ds.preamp_db = j["preamp_db"].getOrThrow<double>();
            if (j.contains("gains_db") && j["gains_db"].isArray()) {
                const Json arr = j["gains_db"];
                const std::size_t n = std::min<std::size_t>(arr.size(), 10);
                for (std::size_t i = 0; i < n; ++i) {
                    if (auto e = arr.at(i); e && e->isNumber())
                        ds.gains_db[i] = e->getOrThrow<double>();
                }
            }
            if (j.contains("balance") && j["balance"].isNumber())
                ds.balance = static_cast<float>(j["balance"].getOrThrow<double>());
            if (j.contains("mono") && j["mono"].isBoolean())
                ds.mono = j["mono"].getOrThrow<bool>();
            if (j.contains("crossfeed_preset") && j["crossfeed_preset"].isInteger())
                ds.crossfeed_preset = j["crossfeed_preset"].getOrThrow<int>();
            if (j.contains("speed") && j["speed"].isNumber())
                ds.speed = j["speed"].getOrThrow<double>();
            if (j.contains("pitch_semitones") && j["pitch_semitones"].isNumber())
                ds.pitch_semitones = j["pitch_semitones"].getOrThrow<double>();
            if (j.contains("parametric_enabled") && j["parametric_enabled"].isBoolean())
                ds.parametric_enabled = j["parametric_enabled"].getOrThrow<bool>();
            if (j.contains("parametric_bands") && j["parametric_bands"].isArray()) {
                const Json arr = j["parametric_bands"];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    auto jbOpt = arr.at(i);
                    if (!jbOpt || !jbOpt->isObject())
                        continue;
                    const Json jb = *jbOpt;
                    ParametricBandResult b{};
                    if (jb.contains("type") && jb["type"].isString())
                        b.type = jb["type"].getOrThrow<std::string>();
                    if (jb.contains("frequency_hz") && jb["frequency_hz"].isNumber())
                        b.frequency_hz = jb["frequency_hz"].getOrThrow<double>();
                    if (jb.contains("q") && jb["q"].isNumber())
                        b.q = jb["q"].getOrThrow<double>();
                    if (jb.contains("gain_db") && jb["gain_db"].isNumber())
                        b.gain_db = jb["gain_db"].getOrThrow<double>();
                    if (jb.contains("enabled") && jb["enabled"].isBoolean())
                        b.enabled = jb["enabled"].getOrThrow<bool>();
                    ds.parametric_bands.push_back(std::move(b));
                }
            }
            return Result{ds};
        }
        if (t == "FolderPrefsResult") {
            FolderPrefsResult fr{};
            if (j.contains("items") && j["items"].isArray()) {
                const Json arr = j["items"];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    auto jiOpt = arr.at(i);
                    if (!jiOpt || !jiOpt->isObject())
                        continue;
                    const Json ji = *jiOpt;
                    kanariv::types::FolderPrefs fp;
                    if (ji.contains("path") && ji["path"].isString())
                        fp.path = ji["path"].getOrThrow<std::string>();
                    if (ji.contains("remember_position") && ji["remember_position"].isBoolean())
                        fp.remember_position = ji["remember_position"].getOrThrow<bool>();
                    if (ji.contains("excluded") && ji["excluded"].isBoolean())
                        fp.excluded = ji["excluded"].getOrThrow<bool>();
                    fr.items.push_back(std::move(fp));
                }
            }
            return fr;
        }
        if (t == "DuplicatesResult") {
            DuplicatesResult dr{};
            if (j.contains("groups") && j["groups"].isArray()) {
                const Json arr = j["groups"];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    auto jgOpt = arr.at(i);
                    if (!jgOpt || !jgOpt->isObject())
                        continue;
                    const Json jg = *jgOpt;
                    kanariv::types::DuplicateGroup grp;
                    if (jg.contains("key") && jg["key"].isString())
                        grp.key = jg["key"].getOrThrow<std::string>();
                    if (jg.contains("tracks") && jg["tracks"].isArray()) {
                        const Json tarr = jg["tracks"];
                        for (std::size_t k = 0, tn = tarr.size(); k < tn; ++k) {
                            auto jtOpt = tarr.at(k);
                            if (!jtOpt || !jtOpt->isObject())
                                continue;
                            const Json jt = *jtOpt;
                            kanariv::types::TrackRow tr;
                            if (jt.contains("id") && jt["id"].isNumber())
                                tr.id = jt["id"].getOrThrow<int64_t>();
                            if (jt.contains("path") && jt["path"].isString())
                                tr.path = jt["path"].getOrThrow<std::string>();
                            if (jt.contains("title") && jt["title"].isString())
                                tr.title = jt["title"].getOrThrow<std::string>();
                            if (jt.contains("artist") && jt["artist"].isString())
                                tr.artist = jt["artist"].getOrThrow<std::string>();
                            if (jt.contains("album") && jt["album"].isString())
                                tr.album = jt["album"].getOrThrow<std::string>();
                            if (jt.contains("duration") && jt["duration"].isNumber())
                                tr.duration = jt["duration"].getOrThrow<double>();
                            if (jt.contains("size") && jt["size"].isNumber())
                                tr.size = jt["size"].getOrThrow<int64_t>();
                            grp.tracks.push_back(std::move(tr));
                        }
                    }
                    dr.groups.push_back(std::move(grp));
                }
            }
            return dr;
        }
        if (t == "ListeningRecapResult") {
            ListeningRecapResult out{};
            auto& r = out.recap;
            if (j.contains("from_ms") && j["from_ms"].isNumber())
                r.from_ms = j["from_ms"].getOrThrow<int64_t>();
            if (j.contains("to_ms") && j["to_ms"].isNumber())
                r.to_ms = j["to_ms"].getOrThrow<int64_t>();
            if (j.contains("total_listen_ms") && j["total_listen_ms"].isNumber())
                r.total_listen_ms = j["total_listen_ms"].getOrThrow<int64_t>();
            if (j.contains("total_plays") && j["total_plays"].isNumber())
                r.total_plays = j["total_plays"].getOrThrow<int32_t>();
            if (j.contains("unique_tracks") && j["unique_tracks"].isNumber())
                r.unique_tracks = j["unique_tracks"].getOrThrow<int32_t>();
            if (j.contains("unique_artists") && j["unique_artists"].isNumber())
                r.unique_artists = j["unique_artists"].getOrThrow<int32_t>();
            if (j.contains("current_streak_days") && j["current_streak_days"].isNumber())
                r.current_streak_days = j["current_streak_days"].getOrThrow<int32_t>();
            if (j.contains("longest_streak_days") && j["longest_streak_days"].isNumber())
                r.longest_streak_days = j["longest_streak_days"].getOrThrow<int32_t>();
            if (j.contains("peak_hour") && j["peak_hour"].isNumber())
                r.peak_hour = j["peak_hour"].getOrThrow<int32_t>();
            if (j.contains("daily") && j["daily"].isArray()) {
                const Json arr = j["daily"];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    auto jdOpt = arr.at(i);
                    if (!jdOpt || !jdOpt->isObject())
                        continue;
                    const Json jd = *jdOpt;
                    kanariv::types::DailyListeningBucket b{};
                    if (jd.contains("day_epoch_ms") && jd["day_epoch_ms"].isNumber())
                        b.day_epoch_ms = jd["day_epoch_ms"].getOrThrow<int64_t>();
                    if (jd.contains("listen_ms") && jd["listen_ms"].isNumber())
                        b.listen_ms = jd["listen_ms"].getOrThrow<int64_t>();
                    if (jd.contains("play_count") && jd["play_count"].isNumber())
                        b.play_count = jd["play_count"].getOrThrow<int32_t>();
                    r.daily.push_back(b);
                }
            }
            auto readTop = [&](const char* key, std::vector<kanariv::types::TopEntity>& dst) {
                if (!j.contains(key) || !j[key].isArray())
                    return;
                const Json arr = j[key];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    auto jeOpt = arr.at(i);
                    if (!jeOpt || !jeOpt->isObject())
                        continue;
                    const Json je = *jeOpt;
                    kanariv::types::TopEntity e{};
                    if (je.contains("name") && je["name"].isString())
                        e.name = je["name"].getOrThrow<std::string>();
                    if (je.contains("plays") && je["plays"].isNumber())
                        e.total_plays = je["plays"].getOrThrow<int64_t>();
                    dst.push_back(std::move(e));
                }
            };
            readTop("top_artists", r.top_artists);
            readTop("top_albums", r.top_albums);
            readTop("top_genres", r.top_genres);
            return out;
        }
        if (t == "FolderTreeResult") {
            FolderTreeResult out{};
            if (j.contains("parent_path") && j["parent_path"].isString())
                out.tree.parent_path = j["parent_path"].getOrThrow<std::string>();
            if (j.contains("folders") && j["folders"].isArray()) {
                const Json arr = j["folders"];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    auto el = arr.at(i);
                    if (!el || !el->isObject())
                        continue;
                    const Json jf = *el;
                    kanariv::types::FolderEntry fe{};
                    if (jf.contains("path") && jf["path"].isString())
                        fe.path = jf["path"].getOrThrow<std::string>();
                    if (jf.contains("name") && jf["name"].isString())
                        fe.name = jf["name"].getOrThrow<std::string>();
                    if (jf.contains("track_count") && jf["track_count"].isNumber())
                        fe.track_count = jf["track_count"].getOrThrow<int32_t>();
                    if (jf.contains("subfolder_count") && jf["subfolder_count"].isNumber())
                        fe.subfolder_count = jf["subfolder_count"].getOrThrow<int32_t>();
                    if (jf.contains("excluded") && jf["excluded"].isBoolean())
                        fe.excluded = jf["excluded"].getOrThrow<bool>();
                    if (jf.contains("remember_position") && jf["remember_position"].isBoolean())
                        fe.remember_position = jf["remember_position"].getOrThrow<bool>();
                    out.tree.folders.push_back(std::move(fe));
                }
            }
            return out;
        }
        if (t == "DeviceProfilesResult") {
            DeviceProfilesResult out{};
            if (j.contains("profiles") && j["profiles"].isArray()) {
                const Json arr = j["profiles"];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    auto el = arr.at(i);
                    if (!el || !el->isObject())
                        continue;
                    const Json jp = *el;
                    kanariv::types::DeviceAudioProfile p{};
                    if (jp.contains("device_key") && jp["device_key"].isString())
                        p.device_key = jp["device_key"].getOrThrow<std::string>();
                    if (jp.contains("display_name") && jp["display_name"].isString())
                        p.display_name = jp["display_name"].getOrThrow<std::string>();
                    if (jp.contains("eq_preset") && jp["eq_preset"].isString())
                        p.eq_preset = jp["eq_preset"].getOrThrow<std::string>();
                    if (jp.contains("preamp_db") && jp["preamp_db"].isNumber())
                        p.preamp_db = jp["preamp_db"].getOrThrow<double>();
                    if (jp.contains("crossfeed_preset") && jp["crossfeed_preset"].isNumber())
                        p.crossfeed_preset = jp["crossfeed_preset"].getOrThrow<int32_t>();
                    if (jp.contains("volume") && jp["volume"].isNumber())
                        p.volume = static_cast<float>(jp["volume"].getOrThrow<double>());
                    if (jp.contains("auto_apply") && jp["auto_apply"].isBoolean())
                        p.auto_apply = jp["auto_apply"].getOrThrow<bool>();
                    out.profiles.push_back(std::move(p));
                }
            }
            return out;
        }
        if (t == "PatternBatchResult") {
            PatternBatchResult out{};
            if (j.contains("dry_run") && j["dry_run"].isBoolean())
                out.dry_run = j["dry_run"].getOrThrow<bool>();
            if (j.contains("items") && j["items"].isArray()) {
                const Json arr = j["items"];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    auto el = arr.at(i);
                    if (!el || !el->isObject())
                        continue;
                    const Json ji = *el;
                    PatternBatchItem item{};
                    if (ji.contains("track_id") && ji["track_id"].isNumber())
                        item.track_id = ji["track_id"].getOrThrow<int64_t>();
                    if (ji.contains("source") && ji["source"].isString())
                        item.source = ji["source"].getOrThrow<std::string>();
                    if (ji.contains("target") && ji["target"].isString())
                        item.target = ji["target"].getOrThrow<std::string>();
                    if (ji.contains("applied") && ji["applied"].isBoolean())
                        item.applied = ji["applied"].getOrThrow<bool>();
                    if (ji.contains("error") && ji["error"].isString())
                        item.error = ji["error"].getOrThrow<std::string>();
                    out.items.push_back(std::move(item));
                }
            }
            return out;
        }
        if (t == "WaveformData") {
            WaveformData wf{};
            if (j.contains("path") && j["path"].isString())
                wf.path = j["path"].getOrThrow<std::string>();
            if (j.contains("total_frames") && j["total_frames"].isInteger())
                wf.total_frames = static_cast<std::uint64_t>(j["total_frames"].getOrThrow<std::int64_t>());
            if (j.contains("global_peak") && j["global_peak"].isNumber())
                wf.global_peak = static_cast<float>(j["global_peak"].getOrThrow<double>());
            if (j.contains("peaks") && j["peaks"].isArray()) {
                const Json arr = j["peaks"];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    if (auto e = arr.at(i); e && e->isInteger())
                        wf.peaks.push_back(static_cast<std::uint8_t>(
                            std::clamp<std::int64_t>(e->getOrThrow<std::int64_t>(), 0, 255)));
                }
            }
            return Result{wf};
        }
        if (t == "EqPresets") {
            EqPresets out{};
            if (j.contains("presets") && j["presets"].isArray()) {
                const Json arr = j["presets"];
                for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                    auto jp = arr.at(i);
                    if (!jp || !jp->isObject())
                        continue;
                    const Json obj = *jp;
                    EqPresetItem item{};
                    if (obj.contains("id") && obj["id"].isNumber())
                        item.id = obj["id"].getOrThrow<std::int64_t>();
                    if (obj.contains("name") && obj["name"].isString())
                        item.name = obj["name"].getOrThrow<std::string>();
                    if (obj.contains("bands_json") && obj["bands_json"].isString())
                        item.bands_json = obj["bands_json"].getOrThrow<std::string>();
                    out.presets.push_back(std::move(item));
                }
            }
            return Result{std::move(out)};
        }
        if (t == "AudioFeatures") {
            AudioFeatures af{};
            auto readArr = [&](const char* key, std::array<float, 6>& dst) {
                if (!j.contains(key) || !j[key].isArray())
                    return;
                const Json arr = j[key];
                const std::size_t n = std::min<std::size_t>(arr.size(), 6);
                for (std::size_t i = 0; i < n; ++i) {
                    if (auto e = arr.at(i); e && e->isNumber())
                        dst[i] = static_cast<float>(e->getOrThrow<double>());
                }
            };
            auto readF = [&](const char* key, float& dst) {
                if (j.contains(key) && j[key].isNumber())
                    dst = static_cast<float>(j[key].getOrThrow<double>());
            };
            auto readB = [&](const char* key, bool& dst) {
                if (j.contains(key) && j[key].isBoolean())
                    dst = j[key].getOrThrow<bool>();
            };
            readB("active", af.active);
            readArr("bands", af.bands);
            readArr("envelopes", af.envelopes);
            readArr("harmonic_bands", af.harmonic_bands);
            readArr("percussive_bands", af.percussive_bands);
            readF("harmonic_energy", af.harmonic_energy);
            readF("percussive_energy", af.percussive_energy);
            readF("harmonic_ratio", af.harmonic_ratio);
            readF("kick_strength", af.kick_strength);
            readB("kick_triggered", af.kick_triggered);
            readF("snare_strength", af.snare_strength);
            readB("snare_triggered", af.snare_triggered);
            readF("hat_strength", af.hat_strength);
            readB("hat_triggered", af.hat_triggered);
            readF("overall_strength", af.overall_strength);
            readB("overall_triggered", af.overall_triggered);
            readF("centroid_hz", af.centroid_hz);
            readF("flatness", af.flatness);
            readF("rolloff_hz", af.rolloff_hz);
            readF("rms", af.rms);
            readF("peak", af.peak);
            readF("crest_factor", af.crest_factor);
            readF("bpm", af.bpm);
            readF("beat_confidence", af.beat_confidence);
            readF("beat_phase", af.beat_phase);
            if (j.contains("frame_index") && j["frame_index"].isNumber())
                af.frame_index = static_cast<std::uint64_t>(j["frame_index"].getOrThrow<std::int64_t>());
            return Result{af};
        }
        if (t == "Spectrum") {
            Spectrum sp{};
            if (j.contains("active") && j["active"].isBoolean())
                sp.active = j["active"].getOrThrow<bool>();
            if (j.contains("bands") && j["bands"].isArray()) {
                const Json bands = j["bands"];
                sp.bands.reserve(bands.size());
                for (std::size_t bi = 0, bn = bands.size(); bi < bn; ++bi) {
                    auto jbExp = bands.at(bi);
                    if (!jbExp)
                        return std::unexpected{jbExp.error()};
                    if (jbExp->isNumber()) {
                        const int val = jbExp->getOrThrow<int>();
                        sp.bands.push_back(static_cast<std::uint8_t>(std::clamp(val, 0, 255)));
                    }
                }
            }
            return Result{std::move(sp)};
        }
        if (t == "VisualizerFrame") {
            VisualizerFrame vf{};
            if (j.contains("active") && j["active"].isBoolean())
                vf.active = j["active"].getOrThrow<bool>();
            if (j.contains("bands") && j["bands"].isArray()) {
                const Json bands = j["bands"];
                vf.bands.reserve(bands.size());
                for (std::size_t bi = 0, bn = bands.size(); bi < bn; ++bi) {
                    auto jbExp = bands.at(bi);
                    if (!jbExp)
                        return std::unexpected{jbExp.error()};
                    if (jbExp->isNumber()) {
                        const int val = jbExp->getOrThrow<int>();
                        vf.bands.push_back(static_cast<std::uint8_t>(std::clamp(val, 0, 255)));
                    }
                }
            }
            auto readF = [&](const char* key, float& dst) {
                if (j.contains(key) && j[key].isNumber())
                    dst = static_cast<float>(j[key].getOrThrow<double>());
            };
            readF("bass_energy", vf.bass_energy);
            readF("bass_punch", vf.bass_punch);
            readF("mid_punch", vf.mid_punch);
            readF("high_energy", vf.high_energy);
            readF("overall_energy", vf.overall_energy);
            if (j.contains("backend") && j["backend"].isString())
                vf.backend = j["backend"].getOrThrow<std::string>();
            if (j.contains("reactivity") && j["reactivity"].isString())
                vf.reactivity = j["reactivity"].getOrThrow<std::string>();
            return Result{std::move(vf)};
        }
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "unknown Result type: " + t)};
    } catch (const std::exception& e) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt, e.what())};
    }
}

std::string toJsonString(const Result& r) {
    return toJson(r).dump(2);
}
} // namespace kanariv::ipc
