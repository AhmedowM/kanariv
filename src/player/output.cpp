#define MINIAUDIO_IMPLEMENTATION
#include <miniaudio.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <expected>
#include <kanariv/dsp/crossfeed.hpp>
#include <kanariv/dsp/eq.hpp>
#include <kanariv/player/output.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/math.hpp>
#include <kanariv/utils/ring.hpp>
#include <kanariv/utils/status_format.hpp>
#include <memory>
#include <mutex>
#include <optional>
#include <span>
#include <string>
#include <string_view>
#include <utility>

#include "device_id.hpp"
#include "ring_fill.hpp"

namespace kanariv::player {

namespace {

/// Backend tag stored in the opaque device id. Kept short and stable: it is
/// persisted in config.json, so renaming one would orphan saved selections.
std::string_view backendTag(ma_backend backend) {
    switch (backend) {
    case ma_backend_wasapi:
        return "wasapi";
    case ma_backend_dsound:
        return "dsound";
    case ma_backend_winmm:
        return "winmm";
    case ma_backend_coreaudio:
        return "coreaudio";
    case ma_backend_sndio:
        return "sndio";
    case ma_backend_audio4:
        return "audio4";
    case ma_backend_oss:
        return "oss";
    case ma_backend_pulseaudio:
        return "pulse";
    case ma_backend_alsa:
        return "alsa";
    case ma_backend_jack:
        return "jack";
    case ma_backend_aaudio:
        return "aaudio";
    case ma_backend_opensl:
        return "opensl";
    case ma_backend_webaudio:
        return "webaudio";
    case ma_backend_null:
    case ma_backend_custom:
        break;
    }
    return "custom";
}

std::optional<ma_backend> backendFromTag(std::string_view tag) {
    // ma_backend_custom is deliberately absent: it needs caller-supplied
    // callbacks, so a persisted custom tag can never be reopened from config.
    if (tag == "wasapi")
        return ma_backend_wasapi;
    if (tag == "dsound")
        return ma_backend_dsound;
    if (tag == "winmm")
        return ma_backend_winmm;
    if (tag == "coreaudio")
        return ma_backend_coreaudio;
    if (tag == "sndio")
        return ma_backend_sndio;
    if (tag == "audio4")
        return ma_backend_audio4;
    if (tag == "oss")
        return ma_backend_oss;
    if (tag == "pulse")
        return ma_backend_pulseaudio;
    if (tag == "alsa")
        return ma_backend_alsa;
    if (tag == "jack")
        return ma_backend_jack;
    if (tag == "aaudio")
        return ma_backend_aaudio;
    if (tag == "opensl")
        return ma_backend_opensl;
    if (tag == "webaudio")
        return ma_backend_webaudio;
    return std::nullopt;
}

std::size_t stringBytes(const char* s, std::size_t cap) {
    std::size_t n = 0;
    while (n < cap && s[n] != '\0')
        ++n;
    return n;
}

/// Bytes of the union member the backend fills. Only these take part in the
/// encoded id, so zero padding and pointer members never enter a persisted
/// value.
std::size_t deviceIdBytes(ma_backend backend, const ma_device_id& id) {
    switch (backend) {
    case ma_backend_wasapi: {
        std::size_t n = 0;
        while (n < 64 && id.wasapi[n] != 0)
            ++n;
        return n * sizeof(ma_wchar_win32);
    }
    case ma_backend_dsound:
        return 16;
    case ma_backend_winmm:
        return sizeof(id.winmm);
    case ma_backend_coreaudio:
        return stringBytes(id.coreaudio, 256);
    case ma_backend_sndio:
        return stringBytes(id.sndio, 256);
    case ma_backend_audio4:
        return stringBytes(id.audio4, 256);
    case ma_backend_oss:
        return stringBytes(id.oss, 64);
    case ma_backend_pulseaudio:
        return stringBytes(id.pulse, 256);
    case ma_backend_alsa:
        return stringBytes(id.alsa, 256);
    case ma_backend_jack:
        return sizeof(id.jack);
    case ma_backend_aaudio:
        return sizeof(id.aaudio);
    case ma_backend_opensl:
        return sizeof(id.opensl);
    case ma_backend_webaudio:
        return stringBytes(id.webaudio, 32);
    case ma_backend_null:
    case ma_backend_custom:
        break;
    }
    return sizeof(ma_device_id);
}

std::string encodeDeviceId(ma_backend backend, const ma_device_id& id) {
    const std::size_t bytes = deviceIdBytes(backend, id);
    return detail::formatDeviceId(
        backendTag(backend),
        std::span<const std::uint8_t>(reinterpret_cast<const std::uint8_t*>(&id), bytes));
}

struct ResolvedDevice {
    ma_backend backend;
    ma_device_id id;
    bool matchedById{false};
};

/// Scans one context's playback devices: encoded id first, then display name,
/// then a legacy enumeration index.
std::optional<ResolvedDevice> findDevice(ma_context& context, std::string_view key,
                                         std::string_view name,
                                         std::optional<std::uint32_t> legacyIndex) {
    ma_device_info* infos = nullptr;
    ma_uint32 count = 0;
    ma_device_info* captureInfos = nullptr;
    ma_uint32 captureCount = 0;
    if (ma_context_get_devices(&context, &infos, &count, &captureInfos, &captureCount) !=
            MA_SUCCESS ||
        !infos)
        return std::nullopt;
    for (ma_uint32 i = 0; i < count; ++i) {
        if (encodeDeviceId(context.backend, infos[i].id) == key)
            return ResolvedDevice{context.backend, infos[i].id, true};
    }
    if (!name.empty()) {
        for (ma_uint32 i = 0; i < count; ++i) {
            if (name == infos[i].name)
                return ResolvedDevice{context.backend, infos[i].id, false};
        }
    }
    if (legacyIndex && *legacyIndex < count)
        return ResolvedDevice{context.backend, infos[*legacyIndex].id, false};
    return std::nullopt;
}

/// Resolves a configured device reference. A tagged id is looked up on its own
/// backend first (the default context may have picked another backend); names
/// and legacy indices use the default backend list.
std::optional<ResolvedDevice> resolveConfiguredDevice(std::string_view key, std::string_view name) {
    if (key.empty() || key == "auto")
        return std::nullopt;
    if (const auto tag = detail::deviceIdBackend(key)) {
        if (const auto backend = backendFromTag(*tag); backend && ma_is_backend_enabled(*backend)) {
            ma_context context{};
            ma_context_config contextConfig = ma_context_config_init();
            const ma_backend backends[] = {*backend};
            if (ma_context_init(backends, 1, &contextConfig, &context) == MA_SUCCESS) {
                auto found = findDevice(context, key, name, std::nullopt);
                ma_context_uninit(&context);
                if (found)
                    return found;
            }
        }
    }
    ma_context context{};
    ma_context_config contextConfig = ma_context_config_init();
    if (ma_context_init(nullptr, 0, &contextConfig, &context) != MA_SUCCESS)
        return std::nullopt;
    auto found = findDevice(context, key, name, legacyDeviceIndex(key));
    ma_context_uninit(&context);
    return found;
}

/// Gain comes from persisted per-track columns: only a finite, non-negative
/// multiplier is meaningful, anything else would mute or poison the stream.
float sanitizedGain(float g) {
    return std::isfinite(g) && g >= 0.0f ? g : 1.0f;
}

} // namespace

/// miniaudio playback device and mutable control flags, hidden from the header.
struct AudioOutput::Impl {
    AudioOutputConfig cfg;
    ma_device device{};
    /// Dedicated context for a configured backend or the silent null backend;
    /// owned contexts must be paired with ma_context_uninit().
    ma_context deviceContext{};
    bool ownsDeviceContext{false};
    /// Device handed to ma_device_init when a configured device resolved.
    ma_device_id selectedDeviceId{};
    bool hasSelectedDevice{false};
    std::atomic<float> volume{1.0f};
    std::atomic<float> sleepFadeGain{1.0f};
    /// Per-track factor (ReplayGain linear); 1.0 when neutral.
    std::atomic<float> gain{1.0f};
    std::atomic<bool> running{false};
    std::atomic<bool> initialized{false};
    /// Serializes init/start/stop/shutdown transitions. The real-time data
    /// callback never takes this mutex.
    std::mutex stateMutex;

    /// Lock-free inline DSP (10-band graphic EQ + soft limiter + balance + mono).
    struct AtomicDspParams {
        std::atomic<bool> eqEnabled{false};
        std::atomic<bool> limiterEnabled{true};
        std::atomic<double> preampDb{0.0};
        std::array<std::atomic<double>, 10> gainsDb{};
        std::atomic<float> balance{0.0f};
        std::atomic<bool> mono{false};
        std::atomic<std::uint8_t> crossfeedPreset{0};
        std::atomic<std::uint64_t> version{0};
    } dspParams;
    std::uint64_t appliedDspVersion{0};
    bool appliedEqEnabled{false};
    bool appliedLimiterEnabled{true};
    float appliedBalance{0.0f};
    bool appliedMono{false};
    std::uint8_t appliedCrossfeedPreset{0};
    std::optional<kanariv::dsp::eq::GraphicEq10> graphicEq;
    std::mutex paramEqMutex;
    std::optional<kanariv::dsp::eq::ParametricEq> paramEq;
    bool paramEqEnabled{false};
    std::vector<kanariv::player::OutputParametricBand> paramEqBands;
    kanariv::dsp::eq::SoftLimiter softLimiter{};
    kanariv::dsp::crossfeed::Crossfeed crossfeed{};
    // Micro fade-in (8 ms) triggered on device start to prevent click/pop transients.
    std::atomic<std::uint32_t> fadeInTotalFrames{0};
    std::atomic<std::uint32_t> fadeInPos{0};

    void syncDspParams() noexcept {
        const std::uint64_t ver = dspParams.version.load(std::memory_order_acquire);
        if (ver == appliedDspVersion)
            return;
        appliedDspVersion = ver;
        appliedEqEnabled = dspParams.eqEnabled.load(std::memory_order_relaxed);
        appliedLimiterEnabled = dspParams.limiterEnabled.load(std::memory_order_relaxed);
        appliedBalance = std::clamp(dspParams.balance.load(std::memory_order_relaxed), -1.0f, 1.0f);
        appliedMono = dspParams.mono.load(std::memory_order_relaxed);
        appliedCrossfeedPreset = dspParams.crossfeedPreset.load(std::memory_order_relaxed);
        {
            using kanariv::dsp::crossfeed::CrossfeedPreset;
            const auto preset = (appliedCrossfeedPreset == 1)   ? CrossfeedPreset::Default
                                : (appliedCrossfeedPreset == 2) ? CrossfeedPreset::Cmoy
                                : (appliedCrossfeedPreset == 3) ? CrossfeedPreset::Jmeier
                                                                : CrossfeedPreset::Off;
            crossfeed.setPreset(preset);
        }
        if (graphicEq.has_value()) {
            graphicEq->setEnabled(appliedEqEnabled);
            graphicEq->setSoftLimiterEnabled(appliedLimiterEnabled);
            graphicEq->setPreampDb(dspParams.preampDb.load(std::memory_order_relaxed));
            std::array<double, kanariv::dsp::eq::kGraphicEq10BandCount> gains{};
            for (std::size_t i = 0; i < gains.size(); ++i)
                gains[i] = dspParams.gainsDb[i].load(std::memory_order_relaxed);
            (void)graphicEq->setGainsDb(gains);
        }
    }

    /// Lock-free interleaved stereo (L, R) PCM tap for spectrum visualization (written on audio thread).
    static constexpr std::size_t kTapCapacity = 8192;
    std::array<float, kTapCapacity * 2> tapRing{};
    std::atomic<std::uint64_t> tapSeq{0};
    std::atomic<std::uint64_t> tapWritePos{0};

    void pushTap(const float* interleaved, ma_uint32 frameCount, ma_uint32 channels) noexcept {
        if (!interleaved || frameCount == 0 || channels == 0)
            return;
        tapSeq.fetch_add(1, std::memory_order_release);
        std::uint64_t pos = tapWritePos.load(std::memory_order_relaxed);
        constexpr float kInvSqrt2 = 0.70710678f;
        for (ma_uint32 f = 0; f < frameCount; ++f) {
            const std::size_t base = static_cast<std::size_t>(f) * channels;
            float left = 0.0f;
            float right = 0.0f;
            if (channels == 1) {
                left = interleaved[base];
                right = left;
            } else if (channels == 2) {
                left = interleaved[base];
                right = interleaved[base + 1];
            } else {
                // Fold multi-channel (e.g. 5.1 / 7.1) cleanly into stereo L/R.
                left = interleaved[base];
                right = interleaved[base + 1];
                const float center = interleaved[base + 2] * kInvSqrt2;
                left += center;
                right += center;
                // Skip LFE at index 3 when present; fold surround pairs into L/R.
                for (ma_uint32 c = 4; c + 1 < channels; c += 2) {
                    left += interleaved[base + c] * kInvSqrt2;
                    right += interleaved[base + c + 1] * kInvSqrt2;
                }
            }
            const std::size_t slot = static_cast<std::size_t>(pos & (kTapCapacity - 1)) * 2;
            tapRing[slot] = left;
            tapRing[slot + 1] = right;
            ++pos;
        }
        tapWritePos.store(pos, std::memory_order_relaxed);
        tapSeq.fetch_add(1, std::memory_order_release);
    }

    /// Audio-thread entry point (backend trampoline).
    static void dataCallback(ma_device* pDevice, void* pOutput, const void* pInput,
                             ma_uint32 frameCount);
};

std::optional<std::uint32_t> legacyDeviceIndex(std::string_view id) {
    if (id.empty() || id.size() > 10)
        return std::nullopt;
    std::uint64_t value = 0;
    for (const char c : id) {
        if (c < '0' || c > '9')
            return std::nullopt;
        value = value * 10 + static_cast<std::uint64_t>(c - '0');
        if (value > 0xffffffffULL)
            return std::nullopt;
    }
    return static_cast<std::uint32_t>(value);
}

kanariv::types::DeviceList enumerateDevices() {
    kanariv::types::DeviceList list;
    ma_context context;
    ma_context_config ctxConfig = ma_context_config_init();
    ma_result res = ma_context_init(nullptr, 0, &ctxConfig, &context);
    if (res != MA_SUCCESS) {
        return list;
    }

    ma_device_info* pPlaybackInfos = nullptr;
    ma_uint32 playbackCount = 0;
    ma_device_info* pCaptureInfos = nullptr;
    ma_uint32 captureCount = 0;

    res = ma_context_get_devices(&context, &pPlaybackInfos, &playbackCount, &pCaptureInfos,
                                 &captureCount);
    if (res == MA_SUCCESS && pPlaybackInfos && playbackCount > 0) {
        list.devices.reserve(playbackCount);
        for (ma_uint32 i = 0; i < playbackCount; ++i) {
            const auto& info = pPlaybackInfos[i];
            kanariv::types::DeviceInfo di;
            di.name = info.name;
            di.isDefault = info.isDefault;
            di.id = encodeDeviceId(context.backend, info.id);
            list.devices.push_back(std::move(di));
        }
    }

    ma_context_uninit(&context);
    return list;
}

AudioOutput::AudioOutput() : impl_(std::make_unique<Impl>()) {}

AudioOutput::~AudioOutput() {
    shutdown();
}

AudioOutput::Expected AudioOutput::create(const AudioOutputConfig& cfg) {
    auto out = std::make_unique<AudioOutput>();
    if (auto initResult = out->init(cfg); !initResult) {
        return std::unexpected(initResult.error());
    }
    if (cfg.logger)
        cfg.logger->debug("audio output opened rate={} channels={}", cfg.sampleRate, cfg.channels);
    return out;
}

void AudioOutput::setVolume(float vol) {
    impl_->volume.store(kanariv::utils::clampVolume(vol), std::memory_order_relaxed);
}

float AudioOutput::volume() const noexcept {
    return impl_->volume.load(std::memory_order_relaxed);
}

void AudioOutput::setSleepFadeGain(float gain) noexcept {
    const float clamped = std::isfinite(gain) ? std::clamp(gain, 0.0f, 1.0f) : 1.0f;
    impl_->sleepFadeGain.store(clamped, std::memory_order_relaxed);
}

float AudioOutput::sleepFadeGain() const noexcept {
    return impl_->sleepFadeGain.load(std::memory_order_relaxed);
}

void AudioOutput::setGain(float g) {
    impl_->gain.store(sanitizedGain(g), std::memory_order_relaxed);
}

float AudioOutput::gain() const noexcept {
    return impl_->gain.load(std::memory_order_relaxed);
}

AudioOutput::ExpectedVoid AudioOutput::start() {
    std::lock_guard<std::mutex> lk(impl_->stateMutex);
    if (!impl_->initialized.load(std::memory_order_acquire)) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::State, std::string_view("audio output not initialized")));
    }
    if (impl_->running.load(std::memory_order_acquire)) {
        return {};
    }
    // Backend first: the flag is committed only after the device actually
    // starts, so a failure cannot leave a stale "playing" state (P3).
    // Arm 8 ms micro fade-in ramp before starting the backend callback.
    const auto fadeFrames = static_cast<std::uint32_t>(
        std::clamp<std::uint32_t>(impl_->cfg.sampleRate / 125U, 64U, 4096U));
    impl_->fadeInPos.store(0, std::memory_order_relaxed);
    impl_->fadeInTotalFrames.store(fadeFrames, std::memory_order_release);

    ma_result res = ma_device_start(&impl_->device);
    if (res != MA_SUCCESS && !impl_->cfg.useNullBackend) {
        // On Android (AAudio) or desktop route switches, a paused device's
        // underlying audio stream can be reclaimed or disconnected by the OS.
        // Tear down and re-init the device once with the same config and retry.
        if (impl_->cfg.logger)
            impl_->cfg.logger->warn(
                "audio output start failed ({}); reinitializing device and retrying",
                ma_result_description(res));
        ma_device_uninit(&impl_->device);
        impl_->initialized.store(false, std::memory_order_release);

        ma_context* pContext = impl_->ownsDeviceContext ? &impl_->deviceContext : nullptr;
        ma_device_config deviceConfig = ma_device_config_init(ma_device_type_playback);
        deviceConfig.playback.format = ma_format_f32;
        deviceConfig.playback.channels = impl_->cfg.channels;
        deviceConfig.sampleRate = impl_->cfg.sampleRate;
        deviceConfig.dataCallback = &Impl::dataCallback;
        deviceConfig.pUserData = impl_.get();
        if (impl_->hasSelectedDevice)
            deviceConfig.playback.pDeviceID = &impl_->selectedDeviceId;

        ma_result initRes = ma_device_init(pContext, &deviceConfig, &impl_->device);
        if (initRes != MA_SUCCESS && impl_->hasSelectedDevice) {
            impl_->hasSelectedDevice = false;
            if (impl_->ownsDeviceContext) {
                ma_context_uninit(&impl_->deviceContext);
                impl_->ownsDeviceContext = false;
            }
            deviceConfig.playback.pDeviceID = nullptr;
            initRes = ma_device_init(nullptr, &deviceConfig, &impl_->device);
        }
        if (initRes == MA_SUCCESS) {
            impl_->initialized.store(true, std::memory_order_release);
            impl_->fadeInPos.store(0, std::memory_order_relaxed);
            res = ma_device_start(&impl_->device);
        } else {
            res = initRes;
        }
    }
    if (res != MA_SUCCESS) {
        impl_->running.store(false, std::memory_order_release);
        const std::string msg =
            std::string("ma_device_start failed: ") + ma_result_description(res);
        if (impl_->cfg.logger)
            impl_->cfg.logger->warn("audio output start failed: {}", msg);
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::Device, std::string_view(msg)));
    }
    impl_->running.store(true, std::memory_order_release);
    return {};
}

AudioOutput::ExpectedVoid AudioOutput::stop() {
    std::lock_guard<std::mutex> lk(impl_->stateMutex);
    if (!impl_->running.load(std::memory_order_acquire)) {
        return {};
    }
    const ma_result res = ma_device_stop(&impl_->device);
    // Always clear the logical running state: callers must not observe a
    // "playing" device after a stop request, even if the backend complained.
    impl_->running.store(false, std::memory_order_release);
    if (res != MA_SUCCESS) {
        const std::string msg = std::string("ma_device_stop failed: ") + ma_result_description(res);
        if (impl_->cfg.logger)
            impl_->cfg.logger->warn("audio output stop failed: {}", msg);
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::Device, std::string_view(msg)));
    }
    return {};
}

void AudioOutput::shutdown() noexcept {
    std::lock_guard<std::mutex> lk(impl_->stateMutex);
    if (impl_->running.load(std::memory_order_acquire)) {
        (void)ma_device_stop(&impl_->device);
        impl_->running.store(false, std::memory_order_release);
    }
    if (impl_->initialized.exchange(false, std::memory_order_acq_rel)) {
        ma_device_uninit(&impl_->device);
    }
    impl_->hasSelectedDevice = false;
    if (impl_->ownsDeviceContext) {
        ma_context_uninit(&impl_->deviceContext);
        impl_->ownsDeviceContext = false;
    }
}

AudioOutput::ExpectedVoid AudioOutput::init(const AudioOutputConfig& cfg) {
    std::lock_guard<std::mutex> lk(impl_->stateMutex);
    // Validate the documented preconditions instead of silently accepting a
    // config the callback cannot serve (P4).
    if (impl_->initialized.load(std::memory_order_acquire)) {
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                      std::string_view("audio output already initialized")));
    }
    if (cfg.ring == nullptr) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg, std::string_view("ring must not be null")));
    }
    if (cfg.sampleRate == 0) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg, std::string_view("sampleRate must be > 0")));
    }
    if (cfg.channels == 0) {
        return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         std::string_view("channels must be > 0")));
    }
    if (cfg.channels > 32) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::Unsupported, std::string_view("channels must be <= 32")));
    }

    impl_->cfg = cfg;
    impl_->volume.store(kanariv::utils::clampVolume(cfg.volume), std::memory_order_relaxed);
    impl_->gain.store(sanitizedGain(cfg.gain), std::memory_order_relaxed);
    if (cfg.channels <= 8 && cfg.sampleRate >= 8000 && cfg.sampleRate <= 384000) {
        if (auto eqRes = kanariv::dsp::eq::GraphicEq10::create(
                static_cast<double>(cfg.sampleRate), cfg.channels)) {
            impl_->graphicEq = std::move(*eqRes);
            impl_->appliedDspVersion = 0; // force initial sync on first callback
        }
        if (auto cfRes = kanariv::dsp::crossfeed::Crossfeed::create(
                static_cast<double>(cfg.sampleRate), kanariv::dsp::crossfeed::CrossfeedPreset::Off)) {
            impl_->crossfeed = std::move(*cfRes);
        }
    }

    // Resolve the configured device (id, then name, then legacy index) on an
    // owned context bound to its backend; a reference that no longer resolves
    // falls back to the default device with a warning instead of failing playback.
    ma_context* pContext = nullptr;
    if (cfg.useNullBackend) {
        const ma_backend backends[] = {ma_backend_null};
        ma_context_config ctxConfig = ma_context_config_init();
        const ma_result ctxRes = ma_context_init(backends, 1, &ctxConfig, &impl_->deviceContext);
        if (ctxRes == MA_SUCCESS) {
            impl_->ownsDeviceContext = true;
            pContext = &impl_->deviceContext;
        } else {
            const std::string msg =
                std::string("ma_context_init(null) failed: ") + ma_result_description(ctxRes);
            if (cfg.logger)
                cfg.logger->warn("audio output init failed: {}", msg);
            return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::Device,
                                                             std::string_view(msg)));
        }
    } else if (const auto resolved = resolveConfiguredDevice(cfg.deviceId, cfg.deviceName)) {
        const ma_backend backends[] = {resolved->backend};
        ma_context_config ctxConfig = ma_context_config_init();
        const ma_result ctxRes = ma_context_init(backends, 1, &ctxConfig, &impl_->deviceContext);
        if (ctxRes == MA_SUCCESS) {
            impl_->ownsDeviceContext = true;
            impl_->selectedDeviceId = resolved->id;
            impl_->hasSelectedDevice = true;
            pContext = &impl_->deviceContext;
            if (cfg.logger && !resolved->matchedById)
                cfg.logger->debug("audio device '{}' matched by name", cfg.deviceName);
        } else if (cfg.logger) {
            cfg.logger->warn("audio device '{}' context unavailable: {}; using the default device",
                             cfg.deviceId, ma_result_description(ctxRes));
        }
    } else if (!cfg.deviceId.empty() && cfg.deviceId != "auto" && cfg.logger) {
        cfg.logger->warn("audio device '{}' is not available; using the default device",
                         cfg.deviceId);
    }

    ma_device_config deviceConfig = ma_device_config_init(ma_device_type_playback);
    deviceConfig.playback.format = ma_format_f32;
    deviceConfig.playback.channels = cfg.channels;
    deviceConfig.sampleRate = cfg.sampleRate;
    deviceConfig.dataCallback = &Impl::dataCallback;
    deviceConfig.pUserData = impl_.get();
    if (impl_->hasSelectedDevice)
        deviceConfig.playback.pDeviceID = &impl_->selectedDeviceId;
    if (cfg.exclusiveMode && !cfg.useNullBackend) {
        deviceConfig.playback.shareMode = ma_share_mode_exclusive;
        deviceConfig.aaudio.usage = ma_aaudio_usage_media;
    }

    ma_result res = ma_device_init(pContext, &deviceConfig, &impl_->device);
    if (res != MA_SUCCESS && cfg.exclusiveMode && !cfg.useNullBackend) {
        if (cfg.logger)
            cfg.logger->warn("exclusive audio mode unavailable ({}); falling back to shared mode",
                             ma_result_description(res));
        deviceConfig.playback.shareMode = ma_share_mode_shared;
        res = ma_device_init(pContext, &deviceConfig, &impl_->device);
    }
    if (res != MA_SUCCESS) {
        impl_->hasSelectedDevice = false;
        if (impl_->ownsDeviceContext) {
            ma_context_uninit(&impl_->deviceContext);
            impl_->ownsDeviceContext = false;
        }
        const std::string msg = std::string("ma_device_init failed: ") + ma_result_description(res);
        if (cfg.logger)
            cfg.logger->warn("audio output init failed: {}", msg);
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::Device, std::string_view(msg)));
    }
    impl_->initialized.store(true, std::memory_order_release);

    // @pre caller must start() after preroll, cap/2 frames
    impl_->running.store(false, std::memory_order_release);

    return {};
}

void AudioOutput::Impl::dataCallback(ma_device* pDevice, void* pOutput, const void* pInput,
                                     ma_uint32 frameCount) {
    (void)pInput;
    auto* self = static_cast<Impl*>(pDevice->pUserData);
    if (!self)
        return;

    float* output = static_cast<float*>(pOutput);
    ma_uint32 channels = pDevice->playback.channels;
    ma_uint32 totalSamples = frameCount * channels;
    float vol = self->volume.load(std::memory_order_relaxed) *
                self->sleepFadeGain.load(std::memory_order_relaxed);
    float gain = self->gain.load(std::memory_order_relaxed);
    // lock-free, no allocation: tap pre-volume PCM so muted/low-volume playback still feeds
    // visualizers
    const std::span<float> samples(output, totalSamples);
    detail::fillFromRing(samples, self->cfg.ring, channels, 1.0f);
    self->pushTap(output, frameCount, channels);

    // Inline DSP: per-track ReplayGain -> EQ + soft limiter -> mono/balance -> user volume.
    // Bypassed completely in bit-perfect mode.
    if (!self->cfg.bitPerfectBypass) {
        self->syncDspParams();
        if (gain != 1.0f) {
            for (float& s : samples)
                s *= gain;
        }
        if (self->appliedEqEnabled && self->graphicEq.has_value()) {
            self->graphicEq->processInterleaved(samples);
        } else if (self->appliedLimiterEnabled && gain > 1.0f) {
            self->softLimiter.processInPlace(samples);
        }
        if (std::unique_lock<std::mutex> lk(self->paramEqMutex, std::try_to_lock); lk.owns_lock()) {
            if (self->paramEqEnabled && self->paramEq.has_value()) {
                self->paramEq->processInterleaved(samples);
            }
        }
        if (self->appliedCrossfeedPreset != 0 && channels == 2 && !self->appliedMono) {
            self->crossfeed.processInterleaved(samples, channels);
        }
        if (self->appliedMono && channels > 1) {
            const float invCh = 1.0f / static_cast<float>(channels);
            for (ma_uint32 f = 0; f < frameCount; ++f) {
                const std::size_t base = static_cast<std::size_t>(f) * channels;
                float sum = 0.0f;
                for (ma_uint32 c = 0; c < channels; ++c)
                    sum += samples[base + c];
                const float avg = sum * invCh;
                for (ma_uint32 c = 0; c < channels; ++c)
                    samples[base + c] = avg;
            }
        }
        if (self->appliedBalance != 0.0f && channels == 2) {
            const float leftGain = (self->appliedBalance > 0.0f) ? (1.0f - self->appliedBalance) : 1.0f;
            const float rightGain = (self->appliedBalance < 0.0f) ? (1.0f + self->appliedBalance) : 1.0f;
            for (ma_uint32 f = 0; f < frameCount; ++f) {
                const std::size_t base = static_cast<std::size_t>(f) * 2;
                samples[base] *= leftGain;
                samples[base + 1] *= rightGain;
            }
        }
    }
    if (vol != 1.0f) {
        for (float& s : samples)
            s *= vol;
    }
    // Micro fade-in ramp on start/resume to eliminate click transients.
    const std::uint32_t fadeTotal = self->fadeInTotalFrames.load(std::memory_order_acquire);
    std::uint32_t fadePos = self->fadeInPos.load(std::memory_order_relaxed);
    if (fadePos < fadeTotal && fadeTotal > 0) {
        for (ma_uint32 f = 0; f < frameCount && fadePos < fadeTotal; ++f, ++fadePos) {
            const float ramp = static_cast<float>(fadePos) / static_cast<float>(fadeTotal);
            const std::size_t base = static_cast<std::size_t>(f) * channels;
            for (ma_uint32 c = 0; c < channels; ++c)
                samples[base + c] *= ramp;
        }
        self->fadeInPos.store(fadePos, std::memory_order_relaxed);
    }
}

void AudioOutput::setDspSettings(const OutputDspSettings& settings) noexcept {
    impl_->dspParams.eqEnabled.store(settings.eqEnabled, std::memory_order_relaxed);
    impl_->dspParams.limiterEnabled.store(settings.limiterEnabled, std::memory_order_relaxed);
    impl_->dspParams.preampDb.store(settings.preampDb, std::memory_order_relaxed);
    for (std::size_t i = 0; i < settings.gainsDb.size(); ++i)
        impl_->dspParams.gainsDb[i].store(settings.gainsDb[i], std::memory_order_relaxed);
    impl_->dspParams.balance.store(std::clamp(settings.balance, -1.0f, 1.0f),
                                   std::memory_order_relaxed);
    impl_->dspParams.mono.store(settings.mono, std::memory_order_relaxed);
    impl_->dspParams.crossfeedPreset.store(settings.crossfeedPreset, std::memory_order_relaxed);
    impl_->dspParams.version.fetch_add(1, std::memory_order_release);

    // Rebuild series ParametricEq on the control thread (never allocates on RT callback).
    auto parseType = [](std::string_view name) {
        using kanariv::dsp::eq::BiquadType;
        if (name == "lowpass")
            return BiquadType::LowPass;
        if (name == "highpass")
            return BiquadType::HighPass;
        if (name == "bandpass")
            return BiquadType::BandPass;
        if (name == "notch")
            return BiquadType::Notch;
        if (name == "lowshelf")
            return BiquadType::LowShelf;
        if (name == "highshelf")
            return BiquadType::HighShelf;
        return BiquadType::Peaking;
    };
    std::lock_guard<std::mutex> lk(impl_->paramEqMutex);
    impl_->paramEqEnabled = settings.parametricEnabled;
    impl_->paramEqBands = settings.parametricBands;
    if (settings.parametricEnabled && !settings.parametricBands.empty() &&
        impl_->cfg.channels >= 1 && impl_->cfg.channels <= 8 && impl_->cfg.sampleRate >= 8000 &&
        impl_->cfg.sampleRate <= 384000) {
        std::vector<kanariv::dsp::eq::EqBand> bands;
        bands.reserve(settings.parametricBands.size());
        for (const auto& b : settings.parametricBands) {
            bands.push_back(kanariv::dsp::eq::EqBand{
                .params = {.type = parseType(b.type),
                           .frequencyHz = b.frequencyHz,
                           .q = b.q,
                           .gainDb = b.gainDb},
                .enabled = b.enabled,
            });
        }
        if (auto peq = kanariv::dsp::eq::ParametricEq::create(
                static_cast<double>(impl_->cfg.sampleRate), impl_->cfg.channels, bands)) {
            peq->setSoftLimiterEnabled(settings.limiterEnabled);
            impl_->paramEq = std::move(*peq);
        }
    } else {
        impl_->paramEq.reset();
    }
}

OutputDspSettings AudioOutput::dspSettings() const noexcept {
    OutputDspSettings out{};
    out.eqEnabled = impl_->dspParams.eqEnabled.load(std::memory_order_relaxed);
    out.limiterEnabled = impl_->dspParams.limiterEnabled.load(std::memory_order_relaxed);
    out.preampDb = impl_->dspParams.preampDb.load(std::memory_order_relaxed);
    for (std::size_t i = 0; i < out.gainsDb.size(); ++i)
        out.gainsDb[i] = impl_->dspParams.gainsDb[i].load(std::memory_order_relaxed);
    out.balance = impl_->dspParams.balance.load(std::memory_order_relaxed);
    out.mono = impl_->dspParams.mono.load(std::memory_order_relaxed);
    out.crossfeedPreset = impl_->dspParams.crossfeedPreset.load(std::memory_order_relaxed);
    std::lock_guard<std::mutex> lk(const_cast<std::mutex&>(impl_->paramEqMutex));
    out.parametricEnabled = impl_->paramEqEnabled;
    out.parametricBands = impl_->paramEqBands;
    return out;
}

bool AudioOutput::copyRecentPcm(std::span<float> out, std::uint32_t& sampleRateOut) const noexcept {
    if (out.empty() || !impl_->running.load(std::memory_order_acquire))
        return false;
    const std::size_t count = (std::min)(out.size(), Impl::kTapCapacity);
    for (int attempt = 0; attempt < 4; ++attempt) {
        const std::uint64_t s1 = impl_->tapSeq.load(std::memory_order_acquire);
        if ((s1 & 1u) != 0)
            continue;
        const std::uint64_t end = impl_->tapWritePos.load(std::memory_order_relaxed);
        if (end == 0)
            return false;
        const std::uint64_t avail = (std::min)(end, static_cast<std::uint64_t>(count));
        const std::uint64_t start = end - avail;
        const std::size_t pad = count - static_cast<std::size_t>(avail);
        for (std::size_t i = 0; i < pad; ++i)
            out[i] = 0.0f;
        for (std::size_t i = 0; i < static_cast<std::size_t>(avail); ++i) {
            const std::size_t slot =
                static_cast<std::size_t>((start + i) & (Impl::kTapCapacity - 1)) * 2;
            out[pad + i] = 0.5f * (impl_->tapRing[slot] + impl_->tapRing[slot + 1]);
        }
        std::atomic_thread_fence(std::memory_order_acquire);
        const std::uint64_t s2 = impl_->tapSeq.load(std::memory_order_acquire);
        if (s1 == s2) {
            sampleRateOut = impl_->cfg.sampleRate;
            return true;
        }
    }
    return false;
}

bool AudioOutput::copyPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                               std::uint64_t& cursor, std::size_t& countOut) const noexcept {
    countOut = 0;
    if (out.empty() || !impl_->running.load(std::memory_order_acquire))
        return false;
    for (int attempt = 0; attempt < 4; ++attempt) {
        const std::uint64_t s1 = impl_->tapSeq.load(std::memory_order_acquire);
        if ((s1 & 1u) != 0)
            continue;
        const std::uint64_t end = impl_->tapWritePos.load(std::memory_order_relaxed);
        if (end == 0)
            return false;
        const std::uint64_t oldest = end > Impl::kTapCapacity ? end - Impl::kTapCapacity : 0;
        const std::uint64_t start = (cursor > end || cursor < oldest) ? oldest : cursor;
        const std::size_t avail = static_cast<std::size_t>(
            (std::min)(end - start, static_cast<std::uint64_t>(out.size())));
        const std::uint64_t readStart = end - avail;
        for (std::size_t i = 0; i < avail; ++i) {
            const std::size_t slot =
                static_cast<std::size_t>((readStart + i) & (Impl::kTapCapacity - 1)) * 2;
            out[i] = 0.5f * (impl_->tapRing[slot] + impl_->tapRing[slot + 1]);
        }
        std::atomic_thread_fence(std::memory_order_acquire);
        const std::uint64_t s2 = impl_->tapSeq.load(std::memory_order_acquire);
        if (s1 == s2) {
            cursor = end;
            countOut = avail;
            sampleRateOut = impl_->cfg.sampleRate;
            return true;
        }
    }
    return false;
}

bool AudioOutput::copyStereoPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                                     std::uint64_t& cursor, std::size_t& framesOut) const noexcept {
    framesOut = 0;
    const std::size_t maxFrames = out.size() / 2;
    if (maxFrames == 0 || !impl_->running.load(std::memory_order_acquire))
        return false;
    for (int attempt = 0; attempt < 4; ++attempt) {
        const std::uint64_t s1 = impl_->tapSeq.load(std::memory_order_acquire);
        if ((s1 & 1u) != 0)
            continue;
        const std::uint64_t end = impl_->tapWritePos.load(std::memory_order_relaxed);
        if (end == 0)
            return false;
        const std::uint64_t oldest = end > Impl::kTapCapacity ? end - Impl::kTapCapacity : 0;
        const std::uint64_t start = (cursor > end || cursor < oldest) ? oldest : cursor;
        const std::size_t avail = static_cast<std::size_t>(
            (std::min)(end - start, static_cast<std::uint64_t>(maxFrames)));
        const std::uint64_t readStart = end - avail;
        for (std::size_t i = 0; i < avail; ++i) {
            const std::size_t slot =
                static_cast<std::size_t>((readStart + i) & (Impl::kTapCapacity - 1)) * 2;
            out[i * 2] = impl_->tapRing[slot];
            out[i * 2 + 1] = impl_->tapRing[slot + 1];
        }
        std::atomic_thread_fence(std::memory_order_acquire);
        const std::uint64_t s2 = impl_->tapSeq.load(std::memory_order_acquire);
        if (s1 == s2) {
            cursor = end;
            framesOut = avail;
            sampleRateOut = impl_->cfg.sampleRate;
            return true;
        }
    }
    return false;
}

} // namespace kanariv::player
