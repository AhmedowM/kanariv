module;
#include <kanariv/dsp.hpp>

export module kanariv.dsp;

export namespace kanariv::dsp::fft {
using ::kanariv::dsp::fft::computeSpectrumBands;
using ::kanariv::dsp::fft::FftPlan;
using ::kanariv::dsp::fft::fftReal;
using ::kanariv::dsp::fft::ifftReal;
} // namespace kanariv::dsp::fft

export namespace kanariv::dsp::fft::window {
using ::kanariv::dsp::fft::window::applyInPlace;
using ::kanariv::dsp::fft::window::hamming;
using ::kanariv::dsp::fft::window::hann;
} // namespace kanariv::dsp::fft::window

export namespace kanariv::dsp::analyzer {
using ::kanariv::dsp::analyzer::AnalyzerConfig;
using ::kanariv::dsp::analyzer::AudioAnalyzer;
using ::kanariv::dsp::analyzer::AudioFeatures;
using ::kanariv::dsp::analyzer::BandId;
using ::kanariv::dsp::analyzer::BandValues;
using ::kanariv::dsp::analyzer::BeatState;
using ::kanariv::dsp::analyzer::kBandCount;
using ::kanariv::dsp::analyzer::OnsetEvent;
using ::kanariv::dsp::analyzer::OnsetSet;
using ::kanariv::dsp::analyzer::SpectralDescriptors;
using ::kanariv::dsp::analyzer::SpectrumAnalyzer;
} // namespace kanariv::dsp::analyzer

export namespace kanariv::dsp::eq {
using ::kanariv::dsp::eq::AutoEqProfile;
using ::kanariv::dsp::eq::BiquadCoeffs;
using ::kanariv::dsp::eq::parseAutoEqText;
using ::kanariv::dsp::eq::BiquadFilter;
using ::kanariv::dsp::eq::BiquadParams;
using ::kanariv::dsp::eq::BiquadType;
using ::kanariv::dsp::eq::designBiquad;
using ::kanariv::dsp::eq::EqBand;
using ::kanariv::dsp::eq::GraphicEq10;
using ::kanariv::dsp::eq::kGraphicEq10BandCount;
using ::kanariv::dsp::eq::kGraphicEq10Frequencies;
using ::kanariv::dsp::eq::ParametricEq;
using ::kanariv::dsp::eq::SoftLimiter;
} // namespace kanariv::dsp::eq

export namespace kanariv::dsp::crossfeed {
using ::kanariv::dsp::crossfeed::Crossfeed;
using ::kanariv::dsp::crossfeed::CrossfeedConfig;
using ::kanariv::dsp::crossfeed::CrossfeedPreset;
using ::kanariv::dsp::crossfeed::presetConfig;
} // namespace kanariv::dsp::crossfeed

export namespace kanariv::dsp::timestretch {
using ::kanariv::dsp::timestretch::TimeStretcher;
} // namespace kanariv::dsp::timestretch

export namespace kanariv::dsp::visualizer {
using ::kanariv::dsp::visualizer::parseReactivityPreset;
using ::kanariv::dsp::visualizer::parseVisualizerBackend;
using ::kanariv::dsp::visualizer::ReactivityPreset;
using ::kanariv::dsp::visualizer::SpectrumVisualizer;
using ::kanariv::dsp::visualizer::toString;
using ::kanariv::dsp::visualizer::VisualizerBackend;
using ::kanariv::dsp::visualizer::VisualizerSignals;
using ::kanariv::dsp::visualizer::VisualizerTracker;
} // namespace kanariv::dsp::visualizer

export namespace kanariv::dsp::waveform {
using ::kanariv::dsp::waveform::computeOverview;
using ::kanariv::dsp::waveform::WaveformBucket;
using ::kanariv::dsp::waveform::WaveformOverview;
} // namespace kanariv::dsp::waveform

export namespace kanariv::dsp::loudness {
using ::kanariv::dsp::loudness::integratedLoudness;
using ::kanariv::dsp::loudness::kReplayGain2ReferenceLufs;
using ::kanariv::dsp::loudness::linearToDbtp;
using ::kanariv::dsp::loudness::LoudnessMeter;
using ::kanariv::dsp::loudness::LoudnessResult;
using ::kanariv::dsp::loudness::replayGainDb;
} // namespace kanariv::dsp::loudness

export namespace kanariv::dsp::silence {
using ::kanariv::dsp::silence::SilenceConfig;
using ::kanariv::dsp::silence::SilenceDetector;
} // namespace kanariv::dsp::silence

export namespace kanariv::dsp::effects {
using ::kanariv::dsp::effects::AutoPanner;
using ::kanariv::dsp::effects::BassBoost;
using ::kanariv::dsp::effects::Reverb;
using ::kanariv::dsp::effects::StereoWidener;
} // namespace kanariv::dsp::effects
