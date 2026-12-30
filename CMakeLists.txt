cmake_minimum_required(VERSION 3.28)

include(cmake/Version.cmake)

project(kanariv VERSION ${PROJECT_VERSION} LANGUAGES CXX C)

# Install dirs first: KanarivHelpers forms `$<INSTALL_INTERFACE:...>` entries
# from these variables at target-declaration time (eager expansion), so they
# must exist before any component is declared -- previously masked by
# nlohmann's own include(GNUInstallDirs) running earlier via FetchContent.
include(GNUInstallDirs)

set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)
option(KANARIV_ENABLE_MODULES "build/install C++23 modules (optional, headers are canonical)" OFF)
option(KANARIV_BUILD_CLI "build the kanariv CLI and kanarivd daemon executables" ON)
option(KANARIV_ENABLE_TAG_WRITER "enable TagLib file-tag writing" ON)
option(KANARIV_ENABLE_IPC "build socket/pipe IPC server, client, and JSON wire codecs" ON)
option(KANARIV_ENABLE_DATABASE "build SQLite storage and library components" ON)
option(KANARIV_ENABLE_DSP "build DSP (FFT/cava/loudness) component" ON)
option(KANARIV_WASM_PTHREADS "enable Emscripten pthreads (-pthread) for WebAssembly" OFF)
if(EMSCRIPTEN)
  set(KANARIV_BUILD_SHARED OFF CACHE BOOL "build the shared kanariv library (OFF: static)" FORCE)
  set(KANARIV_BUILD_STATIC ON CACHE BOOL "build static component libraries" FORCE)
  set(KANARIV_ENABLE_MODULES OFF CACHE BOOL "build/install C++23 modules" FORCE)
  set(KANARIV_BUILD_CLI OFF CACHE BOOL "build the kanariv CLI and kanarivd daemon executables" FORCE)
  set(KANARIV_ENABLE_TAG_WRITER OFF CACHE BOOL "enable TagLib file-tag writing" FORCE)
  set(KANARIV_ENABLE_IPC OFF CACHE BOOL "build socket/pipe IPC server, client, and JSON wire codecs" FORCE)
  if(KANARIV_WASM_PTHREADS)
    add_compile_options(-pthread)
    add_link_options(-pthread)
  endif()
endif()
if(KANARIV_ENABLE_MODULES)
  if(CMAKE_CXX_COMPILER_ID STREQUAL "GNU" AND CMAKE_CXX_COMPILER_VERSION VERSION_LESS 15)
    message(FATAL_ERROR
      "KANARIV_ENABLE_MODULES requires GCC 15 or newer; GCC ${CMAKE_CXX_COMPILER_VERSION} "
      "is not supported (GCC 14 has a module-partition GCM bug and older GCC lacks "
      "the C++ module import-graph scanner required by CMake).")
  endif()
  set(CMAKE_CXX_SCAN_FOR_MODULES ON)
  set(KANARIV_BUILD_STATIC ON CACHE BOOL "build static component libraries" FORCE)
else()
  set(CMAKE_CXX_SCAN_FOR_MODULES OFF)
endif()
# Single compilation per C++23 module: the component target that owns the
# CXX_MODULES file set produces the BMIs, and the shared variants link the same
# PIC object files directly ($<TARGET_OBJECTS:${NAME}_objects>) -- no
# whole-archive, no re-archive. Recompiling the same sources for the DLL with
# different *_EXPORTS/PIC flags would break dependents: GCC's -fmodules-ts BMI
# CRC covers defines/flags.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Compiler policy (default-per-host selection lives in the toolchain
# dispatcher via cmake/toolchains/auto.cmake; this is the backstop for raw
# configures).
include(cmake/CompilerPolicy.cmake)

# Windows/Clang-or-MSVC: silence "unsafe CRT" deprecation noise (C4996 on
# fopen/getenv/_wfopen, -Wdeprecated-declarations under Clang). The portable
# calls are correct; the _s variants would fork the code path for
# non-shipping compilers. CI/Release is GCC-only, so this affects local
# Windows builds only.
if(MSVC OR (CMAKE_CXX_COMPILER_ID STREQUAL "Clang" AND WIN32))
  add_compile_definitions(_CRT_SECURE_NO_WARNINGS)
endif()

# Options -- FFmpeg is required primary (decoded via libavcodec/libavformat)
option(KANARIV_USE_TRIMMED_FFMPEG "build against a trimmed decode-only FFmpeg (cmake/FFmpegTrimmed.cmake whitelist)" OFF)
option(KANARIV_FETCH_FFMPEG "fetch prebuilt trimmed FFmpeg from AhmedowM/kanariv-ffmpeg if system FFmpeg is unavailable" ON)
option(KANARIV_REBUILD_FFMPEG "bypass system/prebuilt FFmpeg and build trimmed FFmpeg from source via scripts/build-ffmpeg.py" OFF)
set(KANARIV_FFMPEG_REPO "AhmedowM/kanariv-ffmpeg" CACHE STRING "GitHub repo hosting prebuilt trimmed FFmpeg releases")
option(KANARIV_ENABLE_TESTS "build tests" OFF)
option(KANARIV_ENABLE_EXAMPLES "build examples" OFF)
option(KANARIV_ENABLE_SANITIZERS "Enable ASan+UBSan (like C: -fsanitize=address,undefined)" OFF)
option(KANARIV_BUILD_DOCS "Build Doxygen documentation" OFF)
option(KANARIV_TEST_NOAUDIO "skip audio device tests (no beep) for headless CI" OFF)
option(KANARIV_ENABLE_CLANG_TIDY "enable clang-tidy checks during build" OFF)
option(KANARIV_ENABLE_CCACHE "use ccache/sccache compiler launcher if found (opt-in)" ON)
# Interactive TUI (rust/kanariv-tui): built into the standalone `kanariv` CLI
# executable (`rust/kanariv-cli`) via Cargo when KANARIV_ENABLE_TUI=ON.
option(KANARIV_ENABLE_TUI "embed the Rust TUI (kanariv tui) into the kanariv executable" ON)
# Shared mode builds the single `sdk` (`kanariv.dll` / `libkanariv`) shared library.
# KANARIV_BUILD_STATIC can be enabled to also export/install the static component archives.
option(KANARIV_BUILD_SHARED "build the shared kanariv library (OFF: static)" ON)
if(KANARIV_BUILD_SHARED)
  set(_kanariv_build_static_default OFF)
else()
  set(_kanariv_build_static_default ON)
endif()
option(KANARIV_BUILD_STATIC "build static component libraries" ${_kanariv_build_static_default})
unset(_kanariv_build_static_default)
# OFF skips the whole library/executable surface (components, third-party libraries,
# CLI, install/packaging) and keeps only the documentation target. Doxygen
# reads the sources directly, so a docs-only configure needs no FFmpeg (W12).
# Enabling any buildable surface with this OFF is rejected below.
option(KANARIV_BUILD_LIBRARIES "build the library and executable targets (OFF: docs-only configure)" ON)
option(KANARIV_BUNDLE_FFMPEG_MACOS "bundle brew FFmpeg dylibs with @rpath fixup (standalone mac archives)" ON)
# Section GC for the minsize-lto presets. Apple ld rejects --gc-sections at
# compiler validation, so presets carry only the intent and the per-linker
# flags live here. GNU/Clang also need function/data sections at compile time;
# MSVC links /OPT:REF by default (/Gy only splits functions).
option(KANARIV_LINK_SECTION_GC "drop unreferenced code/data sections at link (Apple -dead_strip, otherwise --gc-sections)" OFF)
option(KANARIV_ENABLE_HEADER_SELF_CONTAINMENT "compile every public header as standalone TU" OFF)
# Extra flags appended to our own targets only (see kanariv_apply_extra_flags).
# These never replace CMAKE_CXX_FLAGS / CMAKE_C_FLAGS / CMAKE_EXE_LINKER_FLAGS
# and the empty default is a no-op. Vendor/third-party targets are unaffected.
set(KANARIV_EXTRA_CXX_FLAGS "" CACHE STRING "extra C++ compile flags for kanariv targets")
set(KANARIV_EXTRA_C_FLAGS "" CACHE STRING "extra C compile flags for kanariv targets")
set(KANARIV_EXTRA_LINK_FLAGS "" CACHE STRING "extra link flags for kanariv targets")
if(KANARIV_LINK_SECTION_GC)
  if(APPLE)
    add_link_options(-Wl,-dead_strip)
  elseif(MSVC)
    add_compile_options(/Gy)
  else()
    add_compile_options(-ffunction-sections -fdata-sections)
    add_link_options(-Wl,--gc-sections)
  endif()
endif()
# NOTE: ccache/sccache is opt-in via KANARIV_ENABLE_CCACHE; never hard-required
# so user builds don't crash when the launcher is missing.
if(KANARIV_ENABLE_CCACHE)
  foreach(_launcher ccache sccache)
    find_program(_KANARIV_LAUNCHER ${_launcher})
    if(_KANARIV_LAUNCHER)
      set(CMAKE_CXX_COMPILER_LAUNCHER ${_KANARIV_LAUNCHER})
      set(CMAKE_C_COMPILER_LAUNCHER ${_KANARIV_LAUNCHER})
      message(STATUS "Compiler launcher: ${_KANARIV_LAUNCHER}")
      break()
    endif()
  endforeach()
  if(NOT CMAKE_CXX_COMPILER_LAUNCHER)
    message(WARNING "KANARIV_ENABLE_CCACHE=ON but neither ccache nor sccache found -- compiling without launcher")
  endif()
endif()
unset(_launcher)

# clang-tidy integration (requires compile_commands.json). Applied per target
# through kanariv_apply_extra_flags (cmake/KanarivHelpers.cmake) so fetched
# third-party targets (TagLib, Catch2) are never tidied.
if(KANARIV_ENABLE_CLANG_TIDY)
  find_program(CLANG_TIDY_PROGRAM clang-tidy)
  if(CLANG_TIDY_PROGRAM)
    set(KANARIV_CLANG_TIDY_PROGRAM "${CLANG_TIDY_PROGRAM}")
    message(STATUS "clang-tidy enabled (kanariv targets only): ${CLANG_TIDY_PROGRAM}")
  else()
    message(WARNING "KANARIV_ENABLE_CLANG_TIDY=ON but clang-tidy not found")
  endif()
endif()

# Module path for FindFFmpeg
list(APPEND CMAKE_MODULE_PATH "${CMAKE_CURRENT_SOURCE_DIR}/cmake")

find_package(Threads REQUIRED)

# FFmpeg is the sole decode backend and everything above `ipc` reaches it, so
# a configure that builds code requires it. A docs-only configure
# (KANARIV_BUILD_LIBRARIES=OFF) builds no library or executable and therefore
# needs neither the headers nor the libraries (W12).
set(KANARIV_FFMPEG_SOURCE "" CACHE STRING
    "FFmpeg provider this build directory was configured with (system|trimmed); recorded automatically")

if(KANARIV_BUILD_LIBRARIES)
  # Provider selection is recorded and re-validated: FFmpeg_* paths are cached,
  # so flipping the provider in an existing build directory would keep linking
  # the previous tree (W18). Fail instead of silently mixing.
  set(_kanariv_ffmpeg_provider "system")
  if(KANARIV_USE_TRIMMED_FFMPEG OR KANARIV_REBUILD_FFMPEG)
    set(_kanariv_ffmpeg_provider "trimmed")
  endif()
  if(KANARIV_FFMPEG_SOURCE AND NOT KANARIV_FFMPEG_SOURCE STREQUAL _kanariv_ffmpeg_provider)
    message(FATAL_ERROR
      "FFmpeg provider changed for this build directory (${KANARIV_FFMPEG_SOURCE} -> "
      "${_kanariv_ffmpeg_provider}); cached FFmpeg_* paths would keep linking the old "
      "tree. Configure a clean build directory or reset the cache.")
  endif()

  function(kanariv_ffmpeg_fatal)
    message(FATAL_ERROR "FFmpeg is required -- install FFmpeg (tools + dev packages), set FFmpeg_ROOT, or pass -DKANARIV_REBUILD_FFMPEG=ON")
  endfunction()

  if(KANARIV_REBUILD_FFMPEG)
    include(cmake/FFmpegTrimmed.cmake)
    set(_rebuild_prefix "${CMAKE_BINARY_DIR}/ffmpeg-rebuilt")
    if(NOT EXISTS "${_rebuild_prefix}/lib")
      find_package(Python3 REQUIRED COMPONENTS Interpreter)
      set(_rebuild_cmd
        "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_SOURCE_DIR}/scripts/build-ffmpeg.py"
        --prefix "${_rebuild_prefix}"
        --ffmpeg-version "${KANARIV_FFMPEG_TRIM_VERSION}")
      if(ANDROID)
        list(APPEND _rebuild_cmd
          --android-ndk "${ANDROID_NDK}"
          --android-abi "${CMAKE_ANDROID_ARCH_ABI}"
          --android-api "${ANDROID_PLATFORM_LEVEL}")
      elseif(EMSCRIPTEN)
        list(APPEND _rebuild_cmd --emscripten)
      endif()
      message(STATUS "Rebuilding trimmed FFmpeg from source into ${_rebuild_prefix}...")
      execute_process(COMMAND ${_rebuild_cmd} RESULT_VARIABLE _rebuild_rc)
      if(NOT _rebuild_rc EQUAL 0)
        message(FATAL_ERROR "scripts/build-ffmpeg.py failed with exit code ${_rebuild_rc}")
      endif()
    endif()
    kanariv_setup_trimmed_ffmpeg("${_rebuild_prefix}")
    if(NOT FFmpeg_FOUND)
      kanariv_ffmpeg_fatal()
    endif()
    message(STATUS "FFmpeg found (rebuilt): ${FFmpeg_AVCODEC_LIBRARY}")
  elseif(KANARIV_USE_TRIMMED_FFMPEG)
    set(_trim_candidate "")
    if(FFmpeg_ROOT)
      set(_trim_candidate "${FFmpeg_ROOT}")
    elseif(DEFINED ENV{FFmpeg_ROOT})
      set(_trim_candidate "$ENV{FFmpeg_ROOT}")
    elseif(DEFINED KANARIV_TRIMMED_ROOT AND EXISTS "${KANARIV_TRIMMED_ROOT}/lib")
      set(_trim_candidate "${KANARIV_TRIMMED_ROOT}")
    elseif(DEFINED ENV{KANARIV_TRIMMED_ROOT} AND EXISTS "$ENV{KANARIV_TRIMMED_ROOT}/lib")
      set(_trim_candidate "$ENV{KANARIV_TRIMMED_ROOT}")
    elseif(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/build/ffmpeg/lib")
      set(_trim_candidate "${CMAKE_CURRENT_SOURCE_DIR}/build/ffmpeg")
    endif()
    if(NOT _trim_candidate)
      kanariv_ffmpeg_fatal()
    endif()
    message(STATUS "Trimmed FFmpeg root: ${_trim_candidate}")
    include(cmake/FFmpegTrimmed.cmake)
    kanariv_setup_trimmed_ffmpeg("${_trim_candidate}")
    if(NOT FFmpeg_FOUND)
      kanariv_ffmpeg_fatal()
    endif()
    message(STATUS "FFmpeg found (trimmed): ${FFmpeg_AVCODEC_LIBRARY}")
    unset(_trim_candidate)
  else()
    find_package(FFmpeg QUIET)
    if(FFmpeg_FOUND)
      message(STATUS "FFmpeg found (system): ${FFmpeg_AVCODEC_LIBRARY}")
    elseif(FFmpeg_ROOT OR DEFINED ENV{FFmpeg_ROOT})
      kanariv_ffmpeg_fatal()
    elseif(KANARIV_FETCH_FFMPEG)
      include(cmake/FFmpegTrimmed.cmake)
      set(_ff_fetch_dir "${CMAKE_BINARY_DIR}/_deps/ffmpeg-trimmed")
      if(NOT EXISTS "${_ff_fetch_dir}/lib")
        if(ANDROID)
          set(_ff_asset "android-${CMAKE_ANDROID_ARCH_ABI}")
        elseif(EMSCRIPTEN)
          set(_ff_asset "wasm")
        elseif(WIN32)
          if(CMAKE_SYSTEM_PROCESSOR MATCHES "ARM64|aarch64|arm64")
            set(_ff_asset "windows-arm64")
          else()
            set(_ff_asset "windows-x86_64")
          endif()
        elseif(APPLE)
          if(CMAKE_SYSTEM_PROCESSOR MATCHES "arm64|aarch64|ARM64")
            set(_ff_asset "macos-arm64")
          else()
            set(_ff_asset "macos-x86_64")
          endif()
        else()
          if(CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64|ARM64")
            set(_ff_asset "linux-arm64")
          else()
            set(_ff_asset "linux-x86_64")
          endif()
        endif()
        set(_ff_archive "${CMAKE_BINARY_DIR}/_deps/ffmpeg-trimmed-${KANARIV_FFMPEG_TRIM_VERSION}-${_ff_asset}.tar.gz")
        set(_ff_url "https://github.com/${KANARIV_FFMPEG_REPO}/releases/download/ffmpeg-trimmed-${KANARIV_FFMPEG_TRIM_VERSION}/ffmpeg-trimmed-${KANARIV_FFMPEG_TRIM_VERSION}-${_ff_asset}.tar.gz")
        message(STATUS "System FFmpeg not found; fetching ${_ff_url}")
        file(MAKE_DIRECTORY "${CMAKE_BINARY_DIR}/_deps")
        file(DOWNLOAD "${_ff_url}" "${_ff_archive}" STATUS _dl_status SHOW_PROGRESS)
        list(GET _dl_status 0 _dl_code)
        if(NOT _dl_code EQUAL 0)
          list(GET _dl_status 1 _dl_msg)
          message(WARNING "Failed to download FFmpeg from ${_ff_url}: ${_dl_msg}")
          file(REMOVE "${_ff_archive}")
          kanariv_ffmpeg_fatal()
        endif()
        file(MAKE_DIRECTORY "${_ff_fetch_dir}")
        file(ARCHIVE_EXTRACT INPUT "${_ff_archive}" DESTINATION "${_ff_fetch_dir}")
      endif()
      kanariv_setup_trimmed_ffmpeg("${_ff_fetch_dir}")
      if(NOT FFmpeg_FOUND)
        kanariv_ffmpeg_fatal()
      endif()
      set(_kanariv_ffmpeg_provider "trimmed")
      message(STATUS "FFmpeg found (fetched ${KANARIV_FFMPEG_REPO}): ${FFmpeg_AVCODEC_LIBRARY}")
    else()
      kanariv_ffmpeg_fatal()
    endif()
  endif()
  set(KANARIV_FFMPEG_SOURCE "${_kanariv_ffmpeg_provider}" CACHE STRING
      "FFmpeg provider this build directory was configured with (system|trimmed); recorded automatically" FORCE)
  unset(_kanariv_ffmpeg_provider)

  # Record the ABI floor for the installed config so downstream consumers link
  # against the same FFmpeg major instead of silently re-finding another one.
  function(kanariv_detect_ffmpeg_avcodec_major out)
    set(_header "${FFmpeg_AVCODEC_INCLUDE_DIR}/libavcodec/version_major.h")
    if(NOT EXISTS "${_header}")
      set(_header "${FFmpeg_AVCODEC_INCLUDE_DIR}/libavcodec/version.h")
    endif()
    set(_major "")
    if(EXISTS "${_header}")
      file(STRINGS "${_header}" _line REGEX "^#define[ \t]+LIBAVCODEC_VERSION_MAJOR[ \t]+[0-9]+")
      string(REGEX MATCH "[0-9]+" _major "${_line}")
    endif()
    set(${out} "${_major}" PARENT_SCOPE)
  endfunction()
  kanariv_detect_ffmpeg_avcodec_major(KANARIV_FFMPEG_AVCODEC_MAJOR)
  # W13: the installed config accepts this ABI generation and the next one, not
  # an EXACT major -- a routine FFmpeg upgrade must not break find_package.
  if(KANARIV_FFMPEG_AVCODEC_MAJOR)
    math(EXPR KANARIV_FFMPEG_AVCODEC_MAJOR_MAX "${KANARIV_FFMPEG_AVCODEC_MAJOR} + 2")
  endif()
endif()

function(kanariv_apply_sanitizers tgt)
  if(MSVC)
    target_compile_options(${tgt} PRIVATE /fsanitize=address)
    target_link_options(${tgt} PRIVATE /fsanitize=address)
  else()
    target_compile_options(${tgt} PRIVATE -fsanitize=address,undefined -fno-omit-frame-pointer -g -O0)
    target_link_options(${tgt} PRIVATE -fsanitize=address,undefined)
  endif()
endfunction()

if(KANARIV_ENABLE_SANITIZERS)
  if(WIN32 AND NOT MSVC)
    message(FATAL_ERROR "KANARIV_ENABLE_SANITIZERS is not supported with ${CMAKE_CXX_COMPILER_ID} on Windows (MinGW has no working ASan/UBSan runtime). Use Linux, or MSVC for ASan only.")
  elseif(MSVC)
    message(STATUS "Sanitizers enabled: MSVC ASan (/fsanitize=address)")
  else()
    message(STATUS "Sanitizers enabled: ASan+UBSan")
  endif()
endif()

set(KANARIV_BUILD_BACKEND "cpp")
if(KANARIV_BUILD_SHARED)
  set(KANARIV_BUILD_LINKAGE "dynamic")
else()
  set(KANARIV_BUILD_LINKAGE "static")
endif()

# Collect C++ library versions for kanariv_build_info_json().
set(_kanariv_libs "")
if(KANARIV_USE_TRIMMED_FFMPEG AND DEFINED KANARIV_FFMPEG_TRIM_VERSION AND NOT KANARIV_FFMPEG_TRIM_VERSION STREQUAL "")
  list(APPEND _kanariv_libs "FFmpeg ${KANARIV_FFMPEG_TRIM_VERSION} (trimmed)")
elseif(DEFINED FFmpeg_VERSION AND NOT FFmpeg_VERSION STREQUAL "")
  list(APPEND _kanariv_libs "FFmpeg ${FFmpeg_VERSION}")
endif()
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/sqlite3.h")
  file(STRINGS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/sqlite3.h" _sqlite_line REGEX "^#define[ \t]+SQLITE_VERSION[ \t]+\"")
  if(_sqlite_line MATCHES "\"([^\"]+)\"")
    list(APPEND _kanariv_libs "SQLite ${CMAKE_MATCH_1}")
  endif()
endif()
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/miniaudio.h")
  file(STRINGS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/miniaudio.h" _ma_maj REGEX "^#define[ \t]+MA_VERSION_MAJOR[ \t]+[0-9]+")
  file(STRINGS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/miniaudio.h" _ma_min REGEX "^#define[ \t]+MA_VERSION_MINOR[ \t]+[0-9]+")
  file(STRINGS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/miniaudio.h" _ma_rev REGEX "^#define[ \t]+MA_VERSION_REVISION[ \t]+[0-9]+")
  string(REGEX MATCH "[0-9]+" _ma_maj_n "${_ma_maj}")
  string(REGEX MATCH "[0-9]+" _ma_min_n "${_ma_min}")
  string(REGEX MATCH "[0-9]+" _ma_rev_n "${_ma_rev}")
  if(_ma_maj_n)
    list(APPEND _kanariv_libs "miniaudio ${_ma_maj_n}.${_ma_min_n}.${_ma_rev_n}")
  endif()
endif()
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/blake3.h")
  file(STRINGS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/blake3.h" _b3_line REGEX "^#define[ \t]+BLAKE3_VERSION_STRING[ \t]+\"")
  if(_b3_line MATCHES "\"([^\"]+)\"")
    list(APPEND _kanariv_libs "BLAKE3 ${CMAKE_MATCH_1}")
  endif()
endif()
list(APPEND _kanariv_libs "TagLib 2.3.2" "Glaze 43b175e" "KissFFT" "cava 1.0.0" "signalsmith-stretch 88061fd")
string(JOIN ", " KANARIV_CXX_LIBS ${_kanariv_libs})

# Configure version header (template lives in cmake/ -- canonical for CMake @ONLY files)
configure_file(
  ${CMAKE_CURRENT_SOURCE_DIR}/cmake/version.hpp.in
  ${CMAKE_CURRENT_BINARY_DIR}/include/kanariv/version_config.hpp
  @ONLY
)

# Declared outside the library gate so docs-only configures validate it too.
# (Options and EMSCRIPTEN overrides are declared near the top before module/version setup.)
# KANARIV_BUILD_LIBRARIES exists only for docs-only configures: any surface that
# needs a compiled target contradicts it, and a configure that creates no target
# at all is a mistake.
if(NOT KANARIV_BUILD_LIBRARIES)
  if(KANARIV_BUILD_CLI OR KANARIV_ENABLE_TESTS OR KANARIV_ENABLE_EXAMPLES OR KANARIV_ENABLE_MODULES)
    message(FATAL_ERROR
      "KANARIV_BUILD_LIBRARIES=OFF configures the documentation target only; "
      "KANARIV_BUILD_CLI, KANARIV_ENABLE_TESTS, KANARIV_ENABLE_EXAMPLES and "
      "KANARIV_ENABLE_MODULES must be OFF")
  endif()
  if(NOT KANARIV_BUILD_DOCS)
    message(FATAL_ERROR
      "KANARIV_BUILD_LIBRARIES=OFF without KANARIV_BUILD_DOCS=ON would create no targets")
  endif()
endif()

# Documentation (Doxygen) -- see cmake/Docs.cmake. Deliberately outside the
# library gate: Doxygen reads include/ and src/, so docs-only configures work.
if(KANARIV_BUILD_DOCS)
  include(cmake/Docs.cmake)
  kanariv_add_docs()
endif()

# ---------------------------------------------------------------------------
# Everything below builds and installs the library surface: third-party libraries,
# fetched dependencies, components, install/packaging and examples. A docs-only
# configure (KANARIV_BUILD_LIBRARIES=OFF) skips it wholesale -- Doxygen reads
# the sources directly, so it needs neither FFmpeg nor the fetched deps (W12).
# ---------------------------------------------------------------------------
if(KANARIV_BUILD_LIBRARIES)

if(KANARIV_ENABLE_DATABASE)
# Third-party: sqlite3 (sqlite3 amalgamation, SQLITE_ENABLE_FTS5=1). Always STATIC:
# in shared mode it is linked into the single `sdk` (`kanariv.dll`)
# umbrella so the process has exactly one SQLite copy.
add_library(sqlite3 STATIC third_party/sqlite3.c)
add_library(kanariv::sqlite3 ALIAS sqlite3)
target_include_directories(sqlite3 SYSTEM PRIVATE third_party)
# BUILD_INTERFACE only: third-party headers are NOT installed (nothing installed
# references them), so no INSTALL_INTERFACE -- a dangling install path breaks
# downstream configure with "non-existent path" errors.
# SYSTEM: vendored amalgamation -- dependents (storage/*.cpp include sqlite3.h)
# must not inherit its extension-token noise under Clang. Propagates.
# PRIVATE (W15): these configure the amalgamation TU only. sqlite3 is installed
# and exported, and no installed header includes sqlite3.h (fwd.hpp only
# forward-declares `struct sqlite3`), so consumers must not inherit them.
target_compile_definitions(sqlite3 PRIVATE SQLITE_ENABLE_FTS5=1)
target_compile_options(sqlite3 PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/W0> $<$<NOT:$<CXX_COMPILER_ID:MSVC>>:-w> $<$<CONFIG:MinSizeRel>:$<IF:$<C_COMPILER_ID:MSVC>,/O2,-O2>>)
# Trimmed amalgamation: only the API surface
# in use (prepare/bind/step/column/finalize, exec, open_v2, WAL + foreign_keys
# + FTS5). OMIT_LOAD_EXTENSION is also hardening. None of the omitted areas
# (JSON1 SQL, authorizer, progress callbacks, get_table, loadable extensions,
# deprecated spellings) is referenced anywhere in src/tests/examples/daemon.
target_compile_definitions(sqlite3 PRIVATE
  SQLITE_OMIT_LOAD_EXTENSION=1
  SQLITE_OMIT_DEPRECATED=1
  SQLITE_OMIT_AUTHORIZER=1
  SQLITE_OMIT_PROGRESS_CALLBACK=1
  SQLITE_OMIT_GET_TABLE=1
  SQLITE_OMIT_JSON=1
  SQLITE_OMIT_UTF16=1
  SQLITE_OMIT_EXPLAIN=1
  SQLITE_OMIT_TCL_VARIABLE=1
  SQLITE_OMIT_TRACE=1
  SQLITE_OMIT_SHARED_CACHE=1
  SQLITE_OMIT_COMPILEOPTION_DIAGS=1
)
endif() # KANARIV_ENABLE_DATABASE

# Third-party: BLAKE3 C core (portable only - no AVX/SSE/NEON). Always STATIC:
# linked into `sdk` (`kanariv.dll`) in C++ shared mode and into Rust.
add_library(blake3 STATIC third_party/blake3.c third_party/blake3_dispatch.c third_party/blake3_portable.c)
target_include_directories(blake3 SYSTEM PUBLIC $<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/third_party>)
target_compile_definitions(blake3 PRIVATE BLAKE3_NO_AVX512 BLAKE3_NO_AVX2 BLAKE3_NO_SSE41 BLAKE3_NO_SSE2 BLAKE3_USE_NEON=0)
target_compile_options(blake3 PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/W0> $<$<NOT:$<CXX_COMPILER_ID:MSVC>>:-w> $<$<CONFIG:MinSizeRel>:$<IF:$<C_COMPILER_ID:MSVC>,/O2,-O2>>)

if(KANARIV_ENABLE_DSP)
# Third-party: KissFFT kernels for kanariv::dsp. Always STATIC:
# it keeps no process-global state (twiddles live in each plan), so embedding it
# in dsp and sdk is harmless and avoids an extra DLL export table.
# C_VISIBILITY_PRESET hidden keeps kiss_* symbols private.
add_library(kissfft STATIC third_party/kissfft/kiss_fft.c third_party/kissfft/kiss_fftr.c)
add_library(kanariv::kissfft ALIAS kissfft)
target_include_directories(kissfft SYSTEM PUBLIC $<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/third_party/kissfft>)
target_compile_options(kissfft PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/W0> $<$<NOT:$<CXX_COMPILER_ID:MSVC>>:-w>)
set_target_properties(kissfft PROPERTIES C_VISIBILITY_PRESET hidden)
endif() # KANARIV_ENABLE_DSP

# FetchContent deps needed before components. Catch2 is lazy: prefer a
# system/vcpkg/Conan package first so plain configures don't pay for a git
# clone; fetch only as fallback. Glaze is header-only and PRIVATE (backend
# for src/utils/json.cpp only) -- its headers never enter installed headers.
include(FetchContent)

# FetchContent dependencies are pinned to commits, not tags, so a moved tag
# cannot change what a build produces (W20). GIT_SHALLOW is incompatible with an
# arbitrary SHA, hence the full clones. For offline builds configure once, then
# pass -DFETCHCONTENT_FULLY_DISCONNECTED=ON to reuse _deps without network.

# Header-only JSON backend (stephenberry/glaze v9.1.0, MIT) scoped privately to
# src/utils/json.cpp only -- headers never enter public/installed headers.
FetchContent_Declare(
  glaze
  GIT_REPOSITORY https://github.com/stephenberry/glaze.git
  GIT_TAG        43b175e7446862b84ed07b2e5f5138433777680e
  SOURCE_SUBDIR  _kanariv_no_cmake
)
FetchContent_MakeAvailable(glaze)
set(KANARIV_JSON_PRIVATE_INCLUDE "${glaze_SOURCE_DIR}/include")

if(KANARIV_ENABLE_DSP)
if(KANARIV_ENABLE_TAG_WRITER)
  FetchContent_Declare(
    TagLib
    GIT_REPOSITORY https://github.com/taglib/taglib.git
    GIT_TAG deadc2990767dfbda0701e0ab35fdeea653db08f # v2.3.2
  )
  set(BUILD_TESTS OFF)
  set(BUILD_EXAMPLES OFF)
  set(BUILD_BINDINGS OFF)
  set(BUILD_TESTING OFF)
  set(CMAKE_DISABLE_FIND_PACKAGE_CppUnit TRUE)
  set(WITH_ZLIB OFF)
  set(_kanariv_saved_build_shared_libs "${BUILD_SHARED_LIBS}")
  set(BUILD_SHARED_LIBS OFF)
  FetchContent_MakeAvailable(TagLib)
  set(BUILD_SHARED_LIBS "${_kanariv_saved_build_shared_libs}")
  unset(_kanariv_saved_build_shared_libs)
  message(STATUS "TagLib fetched (v2.3.2): file tag writing enabled")
  unset(BUILD_TESTS)
  unset(BUILD_EXAMPLES)
  unset(BUILD_BINDINGS)
  unset(BUILD_TESTING)
  unset(CMAKE_DISABLE_FIND_PACKAGE_CppUnit)
  unset(WITH_ZLIB)
  set_target_properties(tag PROPERTIES PUBLIC_HEADER "")
  add_library(kanariv::tag ALIAS tag)
  target_compile_definitions(tag PRIVATE TAGLIB_STATIC)
  target_compile_options(tag PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/W0> $<$<NOT:$<CXX_COMPILER_ID:MSVC>>:-w>)
  file(GLOB_RECURSE _taglib_hdrs "${taglib_SOURCE_DIR}/taglib/*.h")
  set(KANARIV_TAGLIB_BUILD_INCLUDES "${taglib_SOURCE_DIR}" "${taglib_BINARY_DIR}")
  foreach(_h IN LISTS _taglib_hdrs)
    get_filename_component(_d "${_h}" DIRECTORY)
    list(APPEND KANARIV_TAGLIB_BUILD_INCLUDES "${_d}")
  endforeach()
  list(REMOVE_DUPLICATES KANARIV_TAGLIB_BUILD_INCLUDES)
  unset(_taglib_hdrs)
  unset(_d)
endif()

# Native cavacore DSP engine (karlstav/cava, MIT) compiled from source via
# FetchContent, backed by kanariv's KissFFT-based fftw3 shim (no external binary).
FetchContent_Declare(
  cava
  GIT_REPOSITORY https://github.com/karlstav/cava.git
  GIT_TAG        73496b1f5fc67dbfced5da278e685fc7991226d9
  SOURCE_SUBDIR  _kanariv_no_cmake
)
FetchContent_MakeAvailable(cava)
add_library(cavacore STATIC
  "${cava_SOURCE_DIR}/cavacore.c"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/dsp/cava_fftw_shim.cpp"
)
target_include_directories(cavacore
  PUBLIC  $<BUILD_INTERFACE:${cava_SOURCE_DIR}>
          $<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/src/dsp/cava_fftw_shim>
)
target_link_libraries(cavacore PRIVATE kissfft)
target_compile_options(cavacore PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/W0> $<$<NOT:$<CXX_COMPILER_ID:MSVC>>:-w>)
set_target_properties(cavacore PROPERTIES C_VISIBILITY_PRESET hidden CXX_VISIBILITY_PRESET hidden)
message(STATUS "cavacore fetched (73496b1): native Cava DSP enabled")

# Header-only signalsmith-stretch (MIT) + signalsmith-linear (MIT) for
# phase-vocoder, transient-preserving time-stretching in kanariv::dsp.
FetchContent_Declare(
  signalsmith_linear
  GIT_REPOSITORY https://github.com/Signalsmith-Audio/linear.git
  GIT_TAG        7bb1c8f36794d6980080ce817c91f8da8fe56a66
  SOURCE_SUBDIR  _kanariv_no_cmake
)
FetchContent_Declare(
  signalsmith_stretch
  GIT_REPOSITORY https://github.com/Signalsmith-Audio/signalsmith-stretch.git
  GIT_TAG        88061fd4eda56a2353c5d65c74aa3f4ccf76f9da
  SOURCE_SUBDIR  _kanariv_no_cmake
)
FetchContent_MakeAvailable(signalsmith_linear signalsmith_stretch)
add_library(signalsmith_stretch INTERFACE)
target_include_directories(signalsmith_stretch SYSTEM INTERFACE
  $<BUILD_INTERFACE:${signalsmith_stretch_SOURCE_DIR}>
  $<BUILD_INTERFACE:${signalsmith_linear_SOURCE_DIR}/include>
)
message(STATUS "signalsmith-stretch fetched (88061fd): MIT phase-vocoder stretcher enabled")
endif() # KANARIV_ENABLE_DSP
include(cmake/KanarivHelpers.cmake)
# Component includes in dependency order. Each component's .cmake registers
# its target via kanariv_add_component; including them here builds the surface.
set(KANARIV_COMPONENTS
  types
  utils
  contracts
  config
)
if(KANARIV_ENABLE_DSP)
  list(APPEND KANARIV_COMPONENTS dsp)
endif()
list(APPEND KANARIV_COMPONENTS
  media
  player
)
if(KANARIV_ENABLE_DATABASE)
  list(APPEND KANARIV_COMPONENTS
    storage
    library
  )
endif()
list(APPEND KANARIV_COMPONENTS
  engine
)
if(KANARIV_ENABLE_IPC)
  list(APPEND KANARIV_COMPONENTS ipc)
endif()
list(APPEND KANARIV_COMPONENTS service)
if(NOT EMSCRIPTEN)
  list(APPEND KANARIV_COMPONENTS
    sdk
    daemon
  )
endif()
foreach(_comp IN LISTS KANARIV_COMPONENTS)
  include(cmake/components/${_comp}.cmake)
endforeach()
unset(_comp)

if(NOT EMSCRIPTEN)
  # AR-01.3: fail the configure when a component names a header of a component it
  # does not declare. Runs after every component registered its file list.
  kanariv_check_component_includes()

  # AR-03: the same include root also exposes every component's private src/
  # headers. Fail the configure when one component reaches into another's
  # internals without a recorded exception.
  kanariv_check_src_boundaries()
endif()

# D-4 header self-containment gate: compiles every public header as a
# standalone TU (compile-only, nothing is linked, no Catch2 involved). It is
# gated on its own option and deliberately lives outside cmake/Tests.cmake so
# it also runs with KANARIV_ENABLE_TESTS=OFF; the `ci` preset turns it on.
if(KANARIV_ENABLE_HEADER_SELF_CONTAINMENT)
  kanariv_add_header_self_containment()
endif()

# Umbrella module (optional, headers are canonical)
if(KANARIV_ENABLE_MODULES)
  add_library(kanariv_umbrella STATIC)
  target_sources(kanariv_umbrella PUBLIC FILE_SET CXX_MODULES TYPE CXX_MODULES BASE_DIRS ${CMAKE_CURRENT_SOURCE_DIR}/modules FILES modules/kanariv.cppm)
  target_include_directories(kanariv_umbrella PUBLIC $<BUILD_INTERFACE:${CMAKE_CURRENT_BINARY_DIR}/include>)
  target_link_libraries(kanariv_umbrella PUBLIC kanariv::types kanariv::utils kanariv::contracts kanariv::config kanariv::dsp kanariv::media kanariv::player kanariv::storage kanariv::library kanariv::engine kanariv::ipc kanariv::service)
  kanariv_set_warnings(kanariv_umbrella)
  kanariv_set_module_warnings(kanariv_umbrella)
  kanariv_apply_extra_flags(kanariv_umbrella)
  if(KANARIV_ENABLE_SANITIZERS)
    kanariv_apply_sanitizers(kanariv_umbrella)
  endif()
endif()

include(CMakePackageConfigHelpers)
# W5/W13: component vocabulary advertised by the installed config. Everything
# in KANARIV_COMPONENTS is exported except daemon (an executable, not a library).
set(KANARIV_EXPORTED_COMPONENTS ${KANARIV_COMPONENTS})
list(REMOVE_ITEM KANARIV_EXPORTED_COMPONENTS daemon)
configure_package_config_file(
  "${CMAKE_CURRENT_SOURCE_DIR}/cmake/kanarivConfig.cmake.in"
  "${CMAKE_CURRENT_BINARY_DIR}/kanarivConfig.cmake"
  INSTALL_DESTINATION ${CMAKE_INSTALL_LIBDIR}/cmake/kanariv
)
write_basic_package_version_file(
  "${CMAKE_CURRENT_BINARY_DIR}/kanarivConfigVersion.cmake"
  VERSION ${PROJECT_VERSION}
  COMPATIBILITY SameMinorVersion
)
install(FILES
  "${CMAKE_CURRENT_BINARY_DIR}/kanarivConfig.cmake"
  "${CMAKE_CURRENT_BINARY_DIR}/kanarivConfigVersion.cmake"
  DESTINATION ${CMAKE_INSTALL_LIBDIR}/cmake/kanariv
  COMPONENT dev
)

# Install targets, exports, docs, man page, license, systemd service.
include(cmake/Install.cmake)

# Examples (C parity: mini + player_storage_demo + engine_demo)
if(KANARIV_ENABLE_EXAMPLES)
  kanariv_add_example(kanariv_mini examples/mini_cpp.cpp LIBS kanariv::player kanariv::utils)
  kanariv_add_example(kanariv_player_storage_demo examples/player_storage_demo.cpp LIBS kanariv::player kanariv::storage kanariv::utils)
  kanariv_add_example(kanariv_engine_demo examples/engine_demo.cpp LIBS kanariv::engine kanariv::storage kanariv::player kanariv::utils)
endif()

# Modules-only consumer check: same program as mini_cpp, but importing
# modules instead of including headers. Modules build only.
if(KANARIV_ENABLE_EXAMPLES AND KANARIV_ENABLE_MODULES)
  add_executable(kanariv_mini_mod examples/mini_mod.cpp)
  target_link_libraries(kanariv_mini_mod PRIVATE kanariv::player kanariv::utils)
  target_compile_features(kanariv_mini_mod PRIVATE cxx_std_23)
  kanariv_apply_extra_flags(kanariv_mini_mod)
  if(KANARIV_ENABLE_SANITIZERS)
    kanariv_apply_sanitizers(kanariv_mini_mod)
  endif()
endif()

# Rust CLI/TUI executable. Isolated under rust/ (declared before Tests.cmake so
# test_cli_golden can depend on kanariv_rust_cli).
if(KANARIV_BUILD_CLI AND NOT EMSCRIPTEN AND NOT ANDROID)
  add_subdirectory(rust)
endif()

include(cmake/Tests.cmake)

if(EMSCRIPTEN)
  add_subdirectory(src/wasm)
endif()

# Bundle FFmpeg runtime DLLs/dylibs and run Apple fixups after all install
# rules so the executable and shared library exist in the staged install tree.
include(cmake/BundleFFmpeg.cmake)

# CPack packaging configuration.
include(cmake/Packaging.cmake)

endif() # KANARIV_BUILD_LIBRARIES
