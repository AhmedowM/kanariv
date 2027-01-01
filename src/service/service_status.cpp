#include "service_status.hpp"

#include "memory_queue.hpp"

#ifdef KANARIV_ENABLE_DATABASE
#include <kanariv/storage/storage.hpp>
#endif

#include <blake3.h>

#include <cstdint>
#include <expected>
#include <optional>
#include <string>

#ifndef _WIN32
#include <fcntl.h>
#include <sys/file.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#include <cstring>
#endif

#include <kanariv/config/config.hpp>
#include <kanariv/contracts/storage.hpp>
#include <kanariv/engine.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/ipc.hpp>
#include <kanariv/player.hpp>
#include <kanariv/utils.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/version.hpp>
#include <kanariv/windows_fwd.hpp>

namespace kanariv::service::detail {
kanariv::utils::Expected<kanariv::ipc::Status>
buildStatus(kanariv::engine::Engine& eng, const kanariv::contracts::Storage& storage) {
    kanariv::ipc::Status s{};
    s.version = std::string(kanariv::version::version());
    s.state = eng.playbackState();
    s.pos = eng.currentTrack().positionSeconds();
    s.dur = eng.currentTrack().durationSeconds();
    s.vol = eng.volume();
    s.muted = eng.volume() == 0.0f;
    s.shuffle = eng.queueManager().activeShuffle();
    s.repeat = eng.queueManager().activeRepeat();
    s.track_id = eng.currentTrack().id();
    // A storage-less service (S4) still reports usable playback state.
    if (!storage.hasQueues())
        return s;
    if (s.track_id != 0) {
        std::optional<kanariv::types::TrackRow> tr;
#ifdef KANARIV_ENABLE_DATABASE
        if (storage.hasDatabase()) {
            if (auto exp = static_cast<kanariv::storage::Storage*>(storage.database.get())
                               ->tracks()
                               .getTrack(s.track_id)) {
                tr = std::move(*exp);
            }
        } else
#endif
            if (const auto* mq = dynamic_cast<const MemoryQueueStore*>(storage.queues.get())) {
            tr = mq->findTrack(s.track_id);
        }
        if (tr) {
            s.title = tr->title;
            s.artist = tr->artist;
            s.path = tr->path;
        }
    }
    try {
        int64_t activeQ = eng.queueManager().activeQueueId();
        // O(1) size via COUNT(*) + O(log n) position lookup (C-3): the old
        // code materialized the full queue vector and scanned it linearly
        // on every status call (including --watch each second).
        if (auto cnt = storage.queues->queueCount(activeQ); cnt)
            s.q_size = *cnt;
        s.q_idx = 0;
        if (s.track_id != 0) {
            if (auto idx = storage.queues->queueIndexOf(activeQ, s.track_id); idx && *idx)
                s.q_idx = **idx;
        }
        if (auto prev = eng.peekPrev(); prev && prev->id != 0) {
            s.prev_track_id = prev->id;
            s.prev_title = prev->title;
            s.prev_artist = prev->artist;
            s.prev_album = prev->album;
            s.prev_path = prev->path;
            s.prev_dur = static_cast<double>(prev->duration);
        }
        if (auto next = eng.peekNext(); next && next->id != 0) {
            s.next_track_id = next->id;
            s.next_title = next->title;
            s.next_artist = next->artist;
            s.next_album = next->album;
            s.next_path = next->path;
            s.next_dur = static_cast<double>(next->duration);
        }
    } catch (...) {
    }
    return s;
}

} // namespace kanariv::service::detail
