# media.cmake -- kanariv::media (reader/decoder/FFmpeg metadata/scan discovery).
set(KANARIV_MEDIA_MODULE_SOURCES
  modules/kanariv/media.cppm
  modules/kanariv/media/reader.cppm
  modules/kanariv/media/source.cppm
  modules/kanariv/media/decoder.cppm
  modules/kanariv/media/audio_ext.cppm
  modules/kanariv/media/scan.cppm
)
set(KANARIV_MEDIA_SOURCES
  src/media/reader.cpp
  src/media/source.cpp
  src/media/ffmpeg_decoder.cpp
  src/media/scan.cpp
  src/media/fingerprint.cpp
  src/media/filename_pattern.cpp
  src/media/cue_parser.cpp
  src/media/lrc_parser.cpp
  src/media/transcoder.cpp
)
# INCLUDES third_party/blake3: src/media/scan.cpp and fingerprint.cpp include <blake3.h>.
# PRIVATE_DEPS carries the decode backend (FFmpeg, used only by
# src/media/ffmpeg_decoder.cpp) and
# BLAKE3 (scan discovery hash + sampled fingerprint). The helper forwards them
# to the object library for compile-time includes and to both flavours for
# linking; include dirs of imported targets are treated as SYSTEM, so FFmpeg
# headers stay exempt from our warning policy.
kanariv_add_component(media SOURCES ${KANARIV_MEDIA_SOURCES} MODULE_SOURCES ${KANARIV_MEDIA_MODULE_SOURCES} DEPS kanariv::utils kanariv::types PRIVATE_DEPS FFmpeg::avcodec FFmpeg::avformat FFmpeg::avutil FFmpeg::swresample blake3 INCLUDES third_party/blake3)
target_compile_options(media_objects PRIVATE $<$<CONFIG:MinSizeRel>:$<IF:$<CXX_COMPILER_ID:MSVC>,/O2,-O2>>)
kanariv_set_module_warnings(media)

