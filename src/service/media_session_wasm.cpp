#include <emscripten/emscripten.h>

#include <atomic>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string>
#include <utility>

#include "media_session.hpp"

namespace kanariv::media_session {

namespace {

class WasmImpl;
std::atomic<WasmImpl*> g_activeInstance{nullptr};

// NOLINTBEGIN
EM_JS(void, kanariv_ms_set_active, (int active), {
    if (typeof navigator == = 'undefined' || !navigator.mediaSession)
        return;
    const ms = navigator.mediaSession;
    const actions = [
        [ 'play', 0 ],
        [ 'pause', 1 ],
        [ 'stop', 2 ],
        [ 'nexttrack', 3 ],
        [ 'previoustrack', 4 ],
        [ 'seekbackward', 5 ],
        [ 'seekforward', 6 ],
        [ 'seekto', 7 ],
    ];
    for (const[name, code] of actions) {
        try {
            if (active) {
                ms.setActionHandler(
                    name, (details) = > {
                        let arg = 0;
                        if (details&& typeof details.seekTime == = 'number')
                            arg = details.seekTime;
                        else if (details&& typeof details.seekOffset == = 'number')
                            arg = details.seekOffset;
                        if (typeof _kanariv_cpp_ms_on_action == = 'function')
                            _kanariv_cpp_ms_on_action(code, arg);
                    });
            } else {
                ms.setActionHandler(name, null);
            }
        } catch (_e) {
        }
    }
    if (!active) {
        ms.playbackState = 'none';
    }
});

EM_JS(void, kanariv_ms_set_metadata, (const char* title, const char* artist, const char* album), {
    if (typeof navigator == = 'undefined' || !navigator.mediaSession ||
                              typeof MediaMetadata == = 'undefined')
        return;
    navigator.mediaSession.metadata = new MediaMetadata({
        title : UTF8ToString(title),
        artist : UTF8ToString(artist),
        album : UTF8ToString(album),
    });
});

EM_JS(void, kanariv_ms_set_state, (int state, double pos, double dur), {
    if (typeof navigator == = 'undefined' || !navigator.mediaSession)
        return;
    const ms = navigator.mediaSession;
    ms.playbackState = state == = 1 ? 'playing' : (state == = 2 ? 'paused' : 'none');
    if (typeof ms.setPositionState == = 'function' && dur > 0 && pos >= 0 && pos <= dur) {
        try {
            ms.setPositionState(
                {duration : dur, playbackRate : state == = 1 ? 1.0 : 0.0, position : pos});
        } catch (_e) {
        }
    }
});
// NOLINTEND

class WasmImpl final : public Impl {
  public:
    explicit WasmImpl(bool enableMediaKeys) : enableMediaKeys_(enableMediaKeys) {}

    ~WasmImpl() override {
        (void)deactivate();
    }

    kanariv::utils::Expected<void> activate() override {
        active_ = true;
        if (enableMediaKeys_) {
            g_activeInstance.store(this, std::memory_order_release);
            kanariv_ms_set_active(1);
        }
        return {};
    }

    kanariv::utils::Expected<void> deactivate() override {
        active_ = false;
        WasmImpl* expected = this;
        (void)g_activeInstance.compare_exchange_strong(expected, nullptr,
                                                       std::memory_order_acq_rel);
        kanariv_ms_set_active(0);
        return {};
    }

    kanariv::utils::Expected<void> setMetadata(const Metadata& meta) override {
        kanariv_ms_set_metadata(meta.title.c_str(), meta.artist.c_str(),
                                meta.album ? meta.album->c_str() : "");
        return {};
    }

    kanariv::utils::Expected<void> setPlaybackState(kanariv::types::PlaybackState state,
                                                    double position, double duration) override {
        kanariv_ms_set_state(static_cast<int>(state), position, duration);
        return {};
    }

    kanariv::utils::Expected<void> setVolume(float, bool) override {
        return {};
    }

    bool active() const noexcept override {
        return active_;
    }

  private:
    bool enableMediaKeys_{true};
};

} // namespace

extern "C" {
EMSCRIPTEN_KEEPALIVE void kanariv_cpp_ms_on_action(int code, double arg) {
    WasmImpl* inst = g_activeInstance.load(std::memory_order_acquire);
    if (!inst)
        return;
    const Callbacks cb = inst->callbacks();
    switch (code) {
    case 0:
        if (cb.onPlay)
            cb.onPlay();
        break;
    case 1:
        if (cb.onPause)
            cb.onPause();
        break;
    case 2:
        if (cb.onStop)
            cb.onStop();
        break;
    case 3:
        if (cb.onNext)
            cb.onNext();
        break;
    case 4:
        if (cb.onPrev)
            cb.onPrev();
        break;
    case 5:
        if (cb.onSeek)
            cb.onSeek(-(arg > 0.0 ? arg : 10.0));
        break;
    case 6:
        if (cb.onSeek)
            cb.onSeek(arg > 0.0 ? arg : 10.0);
        break;
    case 7:
        if (cb.onSeekTo)
            cb.onSeekTo(arg);
        break;
    default:
        break;
    }
}
} // extern "C"

MediaSession::ExpectedSession createWasm(std::string appName, std::string appIcon,
                                         bool enableNotifications, bool enableMediaKeys) {
    (void)appName;
    (void)appIcon;
    (void)enableNotifications;
    return MediaSession::wrap(std::make_unique<WasmImpl>(enableMediaKeys));
}

} // namespace kanariv::media_session
