#include <emscripten/emscripten.h>

extern void kanariv_rs_ms_on_action(int code, double arg);

EM_JS(void, kanariv_rs_ms_set_active, (int active), {
    if (typeof navigator === 'undefined' || !navigator.mediaSession)
        return;
    const ms = navigator.mediaSession;
    const actions = [
        ['play', 0],
        ['pause', 1],
        ['stop', 2],
        ['nexttrack', 3],
        ['previoustrack', 4],
        ['seekbackward', 5],
        ['seekforward', 6],
        ['seekto', 7],
    ];
    for (const [name, code] of actions) {
        try {
            if (active) {
                ms.setActionHandler(name, (details) => {
                    let arg = 0;
                    if (details && typeof details.seekTime === 'number')
                        arg = details.seekTime;
                    else if (details && typeof details.seekOffset === 'number')
                        arg = details.seekOffset;
                    if (typeof _kanariv_rs_ms_on_action === 'function')
                        _kanariv_rs_ms_on_action(code, arg);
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

EM_JS(void, kanariv_rs_ms_set_metadata, (const char* title, const char* artist, const char* album), {
    if (typeof navigator === 'undefined' || !navigator.mediaSession ||
        typeof MediaMetadata === 'undefined')
        return;
    navigator.mediaSession.metadata = new MediaMetadata({
        title: UTF8ToString(title),
        artist: UTF8ToString(artist),
        album: UTF8ToString(album),
    });
});

EM_JS(void, kanariv_rs_ms_set_state, (int state, double pos, double dur), {
    if (typeof navigator === 'undefined' || !navigator.mediaSession)
        return;
    const ms = navigator.mediaSession;
    ms.playbackState = state === 1 ? 'playing' : (state === 2 ? 'paused' : 'none');
    if (typeof ms.setPositionState === 'function' && dur > 0 && pos >= 0 && pos <= dur) {
        try {
            ms.setPositionState({ duration: dur, playbackRate: state === 1 ? 1.0 : 0.0, position: pos });
        } catch (_e) {
        }
    }
});
