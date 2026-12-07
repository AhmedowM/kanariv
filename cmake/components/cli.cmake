# cli.cmake -- the kanariv executable (CLI11 shell).
# The shell sources compile into a static library so the declaration-vocabulary
# tripwire test can link the same declarations the binary ships (L6).

if(KANARIV_BUILD_CLI)
# Shared CLI shell: parsing policy, per-domain declarations and dispatch.
# Static (not a component): it is an internal library with no install surface.
add_library(kanariv_cli_shell STATIC
  cli/src/shell/shell.cpp
  cli/src/shell/render.cpp
  cli/src/shell/output_formatter.cpp
  cli/src/shell/commands_global.cpp
  cli/src/shell/commands_playback.cpp
  cli/src/shell/commands_queue.cpp
  cli/src/shell/commands_playlist.cpp
  cli/src/shell/commands_library.cpp
  cli/src/shell/commands_tags.cpp
  cli/src/shell/commands_history.cpp
  cli/src/shell/commands_lyrics.cpp
  cli/src/shell/commands_preview.cpp
  cli/src/shell/commands_config.cpp
  cli/src/app/lifecycle.cpp
  cli/src/app/playback.cpp
  cli/src/app/format.cpp
  cli/src/app/paths.cpp
  cli/src/app/detail.cpp
  cli/src/app/queue.cpp
  cli/src/app/playlist.cpp
  cli/src/app/library.cpp
  cli/src/app/tags.cpp
  cli/src/app/system.cpp
  cli/src/app/config.cpp
)
target_include_directories(kanariv_cli_shell PUBLIC
  cli/src
  cli/src/shell
  ${CMAKE_CURRENT_BINARY_DIR}/include
  ${CMAKE_CURRENT_SOURCE_DIR}/include)
target_include_directories(kanariv_cli_shell PRIVATE
  ${CMAKE_CURRENT_SOURCE_DIR}/src)
# Thin client: links ONLY IPC/config/utils statically — zero FFmpeg, zero
# SQLite, zero DSP, and zero kanariv.dll dependency.
target_link_libraries(kanariv_cli_shell PUBLIC
  kanariv::ipc
  kanariv::config
  kanariv::types
  kanariv::utils
  CLI11::CLI11
  Threads::Threads)
ca_set_warnings(kanariv_cli_shell)
ca_set_module_warnings(kanariv_cli_shell)
kanariv_apply_extra_flags(kanariv_cli_shell)

# kanariv executable -- main entry only; everything else comes from the shell
# library. Target is kanariv_cli (OUTPUT_NAME kanariv); the shipped binary is
# still `kanariv`/`kanariv.exe`. (No static lib owns the `kanariv` target name:
# the sqlite archive is target sqlite3, like blake3.)
add_executable(kanariv_cli
  cli/src/main.cpp
)
set_target_properties(kanariv_cli PROPERTIES
  OUTPUT_NAME kanariv
  ARCHIVE_OUTPUT_NAME kanariv_cli_exe)
target_link_libraries(kanariv_cli PRIVATE kanariv_cli_shell)
if(KANARIV_ENABLE_TUI AND NOT EMSCRIPTEN AND NOT ANDROID)
  target_compile_definitions(kanariv_cli_shell PUBLIC KANARIV_ENABLE_TUI=1)
  target_link_libraries(kanariv_cli_shell PUBLIC kanariv::tui_ffi)
endif()
# FFmpeg is not linked here: the decoding components (media) link it PRIVATE,
# so it reaches the CLI as $<LINK_ONLY:...> through app's transitive deps
# (app -> service -> media/player/engine/db).
ca_set_warnings(kanariv_cli)
if(MSVC AND KANARIV_BUILD_SHARED)
  target_compile_options(kanariv_cli PRIVATE /wd4251 /wd4275)
endif()
ca_set_module_warnings(kanariv_cli)
kanariv_apply_extra_flags(kanariv_cli)
# Needed on MinGW for template instantiation deduplication across executable + static libs.
# Scoped to Windows-GNU only: the Linux-GNU links (release intents across
# the bake-off matrix) succeed without it.
target_link_options(kanariv_cli PRIVATE $<$<AND:$<CXX_COMPILER_ID:GNU>,$<PLATFORM_ID:Windows>>:-Wl,--allow-multiple-definition>)
# Static GNU runtime for the shipped Windows executable: avoid missing
# libstdc++/libgcc DLLs on bare machines. FreeBSD keeps the shared runtime
# because its packaged GCC runtime has unresolved quad-precision symbols when
# statically linked on ARM64. libwinpthread stays shared -- a single instance
# shared with FFmpeg's own DLLs; swresample/av* stay DLL (no static FFmpeg
# build here). Skipped under sanitizers (ASan runtime interplays badly with
# static libstdc++). Replaces the old libstdc++exp workaround: no TU uses
# std::print directly anymore (see utils/print.hpp).
if(MSVC)
  target_link_options(kanariv_cli PRIVATE /INCREMENTAL:NO)
endif()
if(CMAKE_CXX_COMPILER_ID STREQUAL "GNU" AND WIN32 AND NOT KANARIV_ENABLE_SANITIZERS)
  target_link_options(kanariv_cli PRIVATE -static-libgcc -static-libstdc++)
endif()
if(KANARIV_ENABLE_SANITIZERS)
  kanariv_apply_sanitizers(kanariv_cli)
endif()

# kanarivd executable -- headless daemon hosting kanariv.dll (or static core).
add_executable(kanarivd
  cli/src/daemon/main.cpp
)
target_include_directories(kanarivd PRIVATE
  cli/src
  ${CMAKE_CURRENT_BINARY_DIR}/include
  ${CMAKE_CURRENT_SOURCE_DIR}/include)
if(KANARIV_BUILD_SHARED AND KANARIV_BUILD_COMBINED)
  target_link_libraries(kanarivd PRIVATE kanariv::combined)
else()
  target_link_libraries(kanarivd PRIVATE kanariv::service kanariv::library kanariv::storage kanariv::config kanariv::utils)
endif()
target_link_libraries(kanarivd PRIVATE CLI11::CLI11 Threads::Threads)
ca_set_warnings(kanarivd)
if(MSVC AND KANARIV_BUILD_SHARED)
  target_compile_options(kanarivd PRIVATE /wd4251 /wd4275)
endif()
ca_set_module_warnings(kanarivd)
kanariv_apply_extra_flags(kanarivd)
target_link_options(kanarivd PRIVATE $<$<AND:$<CXX_COMPILER_ID:GNU>,$<PLATFORM_ID:Windows>>:-Wl,--allow-multiple-definition>)
if(MSVC)
  target_link_options(kanarivd PRIVATE /INCREMENTAL:NO)
endif()
if(CMAKE_CXX_COMPILER_ID STREQUAL "GNU" AND WIN32 AND NOT KANARIV_ENABLE_SANITIZERS)
  target_link_options(kanarivd PRIVATE -static-libgcc -static-libstdc++)
endif()
if(KANARIV_ENABLE_SANITIZERS)
  kanariv_apply_sanitizers(kanarivd)
endif()
endif()
