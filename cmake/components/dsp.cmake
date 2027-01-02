# dsp.cmake -- kanariv::dsp (signal processing over float sample blocks).
# KissFFT is a private implementation detail: no installed dsp header includes
# it, so the third-party include/target stays PRIVATE.
set(KANARIV_DSP_MODULE_SOURCES
  modules/kanariv/dsp.cppm
)
set(KANARIV_DSP_SOURCES
  src/dsp/analyzer.cpp
  src/dsp/autoeq_parser.cpp
  src/dsp/crossfeed.cpp
  src/dsp/eq.cpp
  src/dsp/fft.cpp
  src/dsp/loudness.cpp
  src/dsp/timestretch.cpp
  src/dsp/waveform.cpp
  src/dsp/cava_spectrum.cpp
  src/dsp/effects.cpp
  src/dsp/silence_detector.cpp
  src/dsp/visualizer.cpp
)
kanariv_add_component(dsp SOURCES ${KANARIV_DSP_SOURCES} MODULE_SOURCES ${KANARIV_DSP_MODULE_SOURCES} DEPS kanariv::utils PRIVATE_DEPS kissfft cavacore)
target_include_directories(dsp_objects SYSTEM PRIVATE $<BUILD_INTERFACE:${CMAKE_SOURCE_DIR}/third_party/signalsmith-stretch>)
target_compile_options(dsp_objects PRIVATE $<$<CONFIG:MinSizeRel>:$<IF:$<CXX_COMPILER_ID:MSVC>,/O2,-O2>>)
kanariv_set_module_warnings(dsp)

