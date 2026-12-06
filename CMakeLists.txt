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
option(KANARIV_BUILD_CLI "build the kanariv executable (requires CLI11)" ON)
option(KANARIV_ENABLE_TAG_WRITER "enable TagLib file-tag writing" ON)
option(KANARIV_WASM_PTHREADS "enable Emscripten pthreads (-pthread) for WebAssembly" OFF)
if(EMSCRIPTEN)
  set(KANARIV_BUILD_SHARED OFF CACHE BOOL "build per-component shared libraries" FORCE)
  set(KANARIV_BUILD_STATIC ON CACHE BOOL "build static component libraries" FORCE)
  set(KANARIV_BUILD_COMBINED OFF CACHE BOOL "build the combined libkanariv umbrella library" FORCE)
  set(KANARIV_ENABLE_MODULES OFF CACHE BOOL "build/install C++23 modules" FORCE)
  set(KANARIV_BUILD_CLI OFF CACHE BOOL "build the kanariv executable (requires CLI11)" FORCE)
  set(KANARIV_ENABLE_TAG_WRITER OFF CACHE BOOL "enable TagLib file-tag writing" FORCE)
  if(KANARIV_WASM_PTHREADS AND NOT KANARIV_USE_RUST_BACKEND)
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

# Options -- FFmpeg is required primary (dr_* deleted, vendor cleaned)
option(KANARIV_USE_TRIMMED_FFMPEG "build against a trimmed decode-only FFmpeg (cmake/FFmpegTrimmed.cmake whitelist)" OFF)
option(KANARIV_ENABLE_TESTS "build tests" OFF)
option(KANARIV_ENABLE_EXAMPLES "build examples" OFF)
option(KANARIV_ENABLE_SANITIZERS "Enable ASan+UBSan (like C: -fsanitize=address,undefined)" OFF)
option(KANARIV_BUILD_DOCS "Build Doxygen documentation" OFF)
option(KANARIV_TEST_NOAUDIO "skip audio device tests (no beep) for headless CI" OFF)
option(KANARIV_ENABLE_CLANG_TIDY "enable clang-tidy checks during build" OFF)
option(KANARIV_ENABLE_CCACHE "use ccache/sccache compiler launcher if found (opt-in)" ON)
# Experimental phase-1 Rust frontend (rust/, binary `kanariv-rs`). Built via
# cargo, speaks the IPC wire to the C++ daemon, links nothing from C++, and
# never replaces the C++ `kanariv` target. See rust/README.md.
option(KANARIV_ENABLE_RUST_CLI "build the experimental Rust CLI (kanariv-rs, optional)" OFF)
# Experimental phase-3 Rust database crate (rust/kanariv-db). Cargo-only and
# not linked into the daemon; it exists to measure parity with the C++ SQLite
# layer. Enabling it only adds a `kanariv_db_check` quality-gate target.
option(KANARIV_ENABLE_RUST_DB "build/check the experimental Rust DB crate (optional)" OFF)
# Unified Rust backend: produces `kanariv` executable and `kanariv.dll`/`.so`/`.dylib`
# via Cargo while linking only the C++ audio/media core (`utils..engine`).
option(KANARIV_USE_RUST_BACKEND "build kanariv executable and shared library with the Rust backend" OFF)
# Interactive TUI (rust/kanariv-tui): embedded into the single `kanariv` binary
# via `kanariv-tui-ffi` staticlib when using the C++ backend, or via Cargo when
# KANARIV_USE_RUST_BACKEND=ON.
option(KANARIV_ENABLE_TUI "embed the Rust TUI (kanariv tui) into the kanariv executable" OFF)
# Shared mode builds per-component DLLs/import libraries by default.
# KANARIV_BUILD_STATIC can be enabled to build the static component libraries too.
option(KANARIV_BUILD_SHARED "build per-component shared libraries" ON)
if(KANARIV_BUILD_SHARED)
  set(_kanariv_build_static_default OFF)
else()
  set(_kanariv_build_static_default ON)
endif()
option(KANARIV_BUILD_STATIC "build static component libraries" ${_kanariv_build_static_default})
unset(_kanariv_build_static_default)
if(KANARIV_USE_RUST_BACKEND)
  # The Rust backend links the C++ core components (`utils..engine`) statically
  # into `kanariv.dll` (or directly into `kanariv` in static builds).
  if(NOT KANARIV_BUILD_STATIC)
    set(KANARIV_BUILD_STATIC ON CACHE BOOL "build static component libraries" FORCE)
    message(STATUS "Rust backend enabled: KANARIV_BUILD_STATIC forced ON (core libs linked into Rust)")
  endif()
  if(WIN32)
    # `rustc` links prebuilt libstd against the release MSVC CRT (/MD) in all
    # profiles. Using MultiThreadedDLL here keeps full Debug flags (-O0 -g) on
    # C++ core objects while avoiding LNK2038 (_ITERATOR_DEBUG_LEVEL) mismatches.
    set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreadedDLL")
  endif()
endif()
# The `combined` umbrella (libkanariv): every component in one shared library.
# Default ON keeps the shipped SDK shape; OFF builds only the per-component
# shared libraries.
option(KANARIV_BUILD_COMBINED "build the combined libkanariv umbrella library" ON)
# OFF skips the whole library/executable surface (components, vendor libraries,
# CLI, install/packaging) and keeps only the documentation target. Doxygen
# reads the sources directly, so a docs-only configure needs no FFmpeg (W12).
# Enabling any buildable surface with this OFF is rejected below.
option(KANARIV_BUILD_LIBRARIES "build the library and executable targets (OFF: docs-only configure)" ON)
# White-box tests include src/ headers, so they need symbols that are not part
# of the DLL ABI. They link the static component flavour; the CLI and daemon
# link the shared one, so both paths are exercised. Forced rather than
# inherited: a shared-only build must not silently lose white-box coverage.
if(KANARIV_BUILD_SHARED AND KANARIV_ENABLE_TESTS AND NOT KANARIV_BUILD_STATIC)
  set(KANARIV_BUILD_STATIC ON CACHE BOOL "build static component libraries" FORCE)
  message(STATUS "Tests enabled: KANARIV_BUILD_STATIC forced ON (tests link static libs)")
endif()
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
# third-party targets (TagLib, Catch2, CLI11) are never tidied.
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
  if(KANARIV_USE_TRIMMED_FFMPEG)
    set(_kanariv_ffmpeg_provider "trimmed")
  endif()
  if(KANARIV_FFMPEG_SOURCE AND NOT KANARIV_FFMPEG_SOURCE STREQUAL _kanariv_ffmpeg_provider)
    message(FATAL_ERROR
      "FFmpeg provider changed for this build directory (${KANARIV_FFMPEG_SOURCE} -> "
      "${_kanariv_ffmpeg_provider}); cached FFmpeg_* paths would keep linking the old "
      "tree. Configure a clean build directory or reset the cache.")
  endif()

  function(kanariv_ffmpeg_fatal)
    message(FATAL_ERROR "FFmpeg is required -- install FFmpeg (tools + dev packages) or set FFmpeg_ROOT")
  endfunction()

  # Trimmed provider: FFmpeg_ROOT (cache or env) takes precedence, then
  # KANARIV_TRIMMED_ROOT, then the default ./build/ffmpeg. The resolved root is
  # a normal variable for this configure only -- the user's FFmpeg_ROOT cache
  # entry is theirs (W18). CMake never builds FFmpeg itself:
  # scripts/build-ffmpeg.py produces the trimmed tree out of tree.
  if(KANARIV_USE_TRIMMED_FFMPEG)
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
    if(NOT FFmpeg_FOUND)
      kanariv_ffmpeg_fatal()
    endif()
    message(STATUS "FFmpeg found (system): ${FFmpeg_AVCODEC_LIBRARY}")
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

if(KANARIV_USE_RUST_BACKEND)
  set(KANARIV_BUILD_BACKEND "rust")
else()
  set(KANARIV_BUILD_BACKEND "cpp")
endif()
if(KANARIV_BUILD_SHARED)
  set(KANARIV_BUILD_LINKAGE "dynamic")
else()
  set(KANARIV_BUILD_LINKAGE "static")
endif()

# Configure version header (template lives in cmake/ -- canonical for CMake @ONLY files)
configure_file(
  ${CMAKE_CURRENT_SOURCE_DIR}/cmake/version.hpp.in
  ${CMAKE_CURRENT_BINARY_DIR}/include/kanariv/version_config.hpp
  @ONLY
)

# CLI11 is private to the kanariv executable: skip entirely with KANARIV_BUILD_CLI=OFF.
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
# Everything below builds and installs the library surface: vendor libraries,
# fetched dependencies, components, install/packaging and examples. A docs-only
# configure (KANARIV_BUILD_LIBRARIES=OFF) skips it wholesale -- Doxygen reads
# the sources directly, so it needs neither FFmpeg nor the fetched deps (W12).
# ---------------------------------------------------------------------------
if(KANARIV_BUILD_LIBRARIES)

if(NOT KANARIV_USE_RUST_BACKEND)
# Vendor: sqlite3 (sqlite3 amalgamation, SQLITE_ENABLE_FTS5=1). Built STATIC
# for static builds; in shared mode it is a DLL so the process has exactly one
# SQLite copy (two static copies -- one per component DLL -- corrupt handles:
# each copy has its own sqlite3GlobalConfig and mutex table).
# Content-named like blake3 below; the only artifact called "kanariv" is the
# `combined` umbrella (libkanariv, KANARIV_BUILD_COMBINED, default ON).
if(KANARIV_BUILD_SHARED)
  add_library(sqlite3 SHARED vendor/sqlite3.c)
  # WINDOWS_EXPORT_ALL_SYMBOLS makes CMake scan the object file with
  # __create_def to build the export table. __create_def can't parse /GL
  # bitcode objects, so exempt sqlite3 from LTCG while keeping interprocedural
  # optimization on for all kanariv code (the release-lto/minsize-lto presets
  # still exercise LTO where it matters).
  set_target_properties(sqlite3 PROPERTIES
    WINDOWS_EXPORT_ALL_SYMBOLS ON
    INTERPROCEDURAL_OPTIMIZATION OFF
  )
else()
  add_library(sqlite3 STATIC vendor/sqlite3.c)
endif()
add_library(kanariv::sqlite3 ALIAS sqlite3)
target_include_directories(sqlite3 SYSTEM PRIVATE vendor)
# BUILD_INTERFACE only: vendor headers are NOT installed (nothing installed
# references them), so no INSTALL_INTERFACE -- a dangling install path breaks
# downstream configure with "non-existent path" errors.
# SYSTEM: vendored amalgamation -- dependents (db/*.cpp include sqlite3.h)
# must not inherit its extension-token noise under Clang. Propagates.
# PRIVATE (W15): these configure the amalgamation TU only. sqlite3 is installed
# and exported, and no installed header includes sqlite3.h (fwd.hpp only
# forward-declares `struct sqlite3`), so consumers must not inherit them.
target_compile_definitions(sqlite3 PRIVATE SQLITE_ENABLE_FTS5=1)
target_compile_options(sqlite3 PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/W0> $<$<NOT:$<CXX_COMPILER_ID:MSVC>>:-w>)
# Trimmed amalgamation: only the API surface
# in use (prepare/bind/step/column/finalize, exec, open_v2, WAL + foreign_keys
# + FTS5). OMIT_LOAD_EXTENSION is also hardening. None of the omitted areas
# (JSON1 SQL, authorizer, progress callbacks, get_table, loadable extensions,
# deprecated spellings) is referenced anywhere in src/tests/examples/cli.
target_compile_definitions(sqlite3 PRIVATE
  SQLITE_OMIT_LOAD_EXTENSION=1
  SQLITE_OMIT_DEPRECATED=1
  SQLITE_OMIT_AUTHORIZER=1
  SQLITE_OMIT_PROGRESS_CALLBACK=1
  SQLITE_OMIT_GET_TABLE=1
  SQLITE_OMIT_JSON=1
)
endif() # NOT KANARIV_USE_RUST_BACKEND

# Vendor: BLAKE3 C core (portable only - no AVX/SSE/NEON). Shared alongside
# the components in C++ shared mode; always STATIC when linking into Rust.
# vendor/blake3.h already carries the BLAKE3_DLL/BLAKE3_DLL_EXPORTS switch.
if(KANARIV_BUILD_SHARED AND NOT KANARIV_USE_RUST_BACKEND)
  add_library(blake3 SHARED vendor/blake3.c vendor/blake3_portable.c)
  if(WIN32)
    target_compile_definitions(blake3 PRIVATE BLAKE3_DLL BLAKE3_DLL_EXPORTS)
    target_compile_definitions(blake3 INTERFACE BLAKE3_DLL)
  endif()
else()
  add_library(blake3 STATIC vendor/blake3.c vendor/blake3_portable.c)
endif()
target_include_directories(blake3 SYSTEM PUBLIC $<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/vendor>)
target_compile_definitions(blake3 PRIVATE BLAKE3_NO_AVX512 BLAKE3_NO_AVX2 BLAKE3_NO_SSE41 BLAKE3_NO_SSE2 BLAKE3_USE_NEON=0)
target_compile_options(blake3 PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/W0> $<$<NOT:$<CXX_COMPILER_ID:MSVC>>:-w>)

# Vendor: KissFFT kernels for kanariv::dsp. Always STATIC, unlike sqlite3/tag:
# it keeps no process-global state (twiddles live in each plan), so a shared
# build embedding a copy in dsp and combined is harmless and avoids a fifth
# DLL with its own export table. C_VISIBILITY_PRESET hidden keeps kiss_*
# symbols out of the component shared objects' dynamic symbol tables.
add_library(kissfft STATIC vendor/kissfft/kiss_fft.c vendor/kissfft/kiss_fftr.c)
add_library(kanariv::kissfft ALIAS kissfft)
target_include_directories(kissfft SYSTEM PUBLIC $<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/vendor/kissfft>)
target_compile_options(kissfft PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/W0> $<$<NOT:$<CXX_COMPILER_ID:MSVC>>:-w>)
set_target_properties(kissfft PROPERTIES C_VISIBILITY_PRESET hidden)

# FetchContent deps needed before components. CLI11/Catch2 are lazy: prefer
# a system/vcpkg/Conan package first so plain configures don't pay for a git
# clone; fetch only as fallback. nlohmann_json is vendored instead
# (vendor/nlohmann/, see vendor/README.md): it is PRIVATE (backend for
# src/utils/json.cpp only) -- its headers never enter installed headers, so
# no JSON_Install and no find_dependency downstream. Components get vendor/
# only through their own INCLUDES list (utils declares the path below); there
# is no blanket vendor include in the component helper.
include(FetchContent)
# Vendored single-header backend, version locked in vendor/README.md.
# Consumed by utils only: INCLUDES ${KANARIV_NLOHMANN_PRIVATE_INCLUDE}.
set(KANARIV_NLOHMANN_PRIVATE_INCLUDE ${CMAKE_CURRENT_SOURCE_DIR}/vendor)

# FetchContent dependencies are pinned to commits, not tags, so a moved tag
# cannot change what a build produces (W20). GIT_SHALLOW is incompatible with an
# arbitrary SHA, hence the full clones. For offline builds configure once, then
# pass -DFETCHCONTENT_FULLY_DISCONNECTED=ON to reuse _deps without network.
if(KANARIV_BUILD_CLI AND NOT KANARIV_USE_RUST_BACKEND)
  find_package(CLI11 QUIET)
  if(NOT CLI11_FOUND)
    FetchContent_Declare(
      CLI11
      GIT_REPOSITORY https://github.com/CLIUtils/CLI11.git
      GIT_TAG cbd58a3696887b34c70949aef21a71735a0c2ad5 # v2.7.2
    )
    FetchContent_MakeAvailable(CLI11)
  else()
    message(STATUS "CLI11 found (system): includes come from CLI11::CLI11")
  endif()
endif()

if(NOT KANARIV_USE_RUST_BACKEND AND KANARIV_ENABLE_TAG_WRITER)
# DRY helpers + component split (include preserves single-BMI build)
# TagLib is vendored like sqlite3/blake3 (always fetched, never system):
# private file-tag implementation detail, installed as kanariv::tag next to
# them so install(EXPORT) resolves. Headers never enter installed headers.
# Commit-pinned for the same reason as CLI11 above (W20).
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
# No zlib: TagLib would otherwise pick up platform SDK headers (macOS),
# poisoning brew-libc++ resolution under our -nostdinc++ toolchain, and
# silently vary by host. Compressed ID3v2 frames are rare; builds without
# them read such frames as absent. Deterministic everywhere.
set(WITH_ZLIB OFF)
# TagLib is a DLL in shared mode (same one-copy argument as sqlite3, plus LGPL
# distribution friendliness). BUILD_SHARED_LIBS is scoped to this fetch: it is
# a global option that would also turn Catch2/CLI11 into DLLs.
set(_kanariv_saved_build_shared_libs "${BUILD_SHARED_LIBS}")
if(KANARIV_BUILD_SHARED)
  set(BUILD_SHARED_LIBS ON)
endif()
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
# Headers stay private (like sqlite3.h/blake3.h): clear the PUBLIC_HEADER
# property so install() ships the archive only, without warnings.
set_target_properties(tag PROPERTIES PUBLIC_HEADER "")
if(APPLE AND KANARIV_BUILD_SHARED)
  # TagLib bakes the configure-time prefix into its install name
  # (/usr/local/lib/libtag.2.dylib), which a relocated archive cannot resolve.
  # @rpath puts it beside our own dylibs, which find siblings via @loader_path
  # (cmake/Install.cmake).
  set_target_properties(tag PROPERTIES MACOSX_RPATH ON INSTALL_NAME_DIR "@rpath")
endif()
if(KANARIV_BUILD_SHARED)
  # TagLib builds in _deps/taglib-build; keep its DLL beside our binaries so
  # build-tree runs (ctest, soak_daemon.py, kanariv.exe) resolve it without
  # PATH changes.
  set_target_properties(tag PROPERTIES
    RUNTIME_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}
    LIBRARY_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR})
endif()
add_library(kanariv::tag ALIAS tag)
# TAGLIB_STATIC suppresses TAGLIB_EXPORT's dllimport branch; only valid when
# the archive is linked directly (static builds).
if(NOT KANARIV_BUILD_SHARED)
  target_compile_definitions(tag PRIVATE TAGLIB_STATIC)
endif()
target_compile_options(tag PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/W0> $<$<NOT:$<CXX_COMPILER_ID:MSVC>>:-w>)
# TagLib's `tag` target exports install includes only; consumers use flat
# per-subdir includes (`#include <apetag.h>`). Derive every header dir
# from the pinned source so all subdirectory includes resolve.
file(GLOB_RECURSE _taglib_hdrs "${taglib_SOURCE_DIR}/taglib/*.h")
set(KANARIV_TAGLIB_BUILD_INCLUDES "${taglib_SOURCE_DIR}" "${taglib_BINARY_DIR}")
foreach(_h IN LISTS _taglib_hdrs)
  get_filename_component(_d "${_h}" DIRECTORY)
  list(APPEND KANARIV_TAGLIB_BUILD_INCLUDES "${_d}")
endforeach()
list(REMOVE_DUPLICATES KANARIV_TAGLIB_BUILD_INCLUDES)
unset(_taglib_hdrs)
unset(_d)
endif() # NOT KANARIV_USE_RUST_BACKEND AND KANARIV_ENABLE_TAG_WRITER

# Native cavacore DSP engine (karlstav/cava, MIT) compiled from source via
# FetchContent, backed by kanariv's KissFFT-based fftw3 shim (no external binary).
FetchContent_Declare(
  cava
  GIT_REPOSITORY https://github.com/karlstav/cava.git
  GIT_TAG        505cbf6dc19be0e0aaf082b5b35f1031102c5e97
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
message(STATUS "cavacore fetched (0.10.4): native Cava DSP enabled")
include(cmake/KanarivHelpers.cmake)
# Component includes in dependency order. Each component's .cmake registers
# its target via kanariv_add_component; including them here builds the surface.
if(KANARIV_USE_RUST_BACKEND)
  set(KANARIV_COMPONENTS
    types
    utils
    contracts
    config
    dsp
    media
    player
    engine
  )
else()
  set(KANARIV_COMPONENTS
    types
    utils
    contracts
    config
    dsp
    media
    player
    db
    library
    engine
    ipc
    service
  )
  if(NOT EMSCRIPTEN)
    list(APPEND KANARIV_COMPONENTS
      client
      app
      combined
      cli
    )
  endif()
endif()
foreach(_comp IN LISTS KANARIV_COMPONENTS)
  include(cmake/components/${_comp}.cmake)
endforeach()
unset(_comp)

if(NOT KANARIV_USE_RUST_BACKEND AND NOT EMSCRIPTEN)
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
if(KANARIV_ENABLE_HEADER_SELF_CONTAINMENT AND NOT KANARIV_USE_RUST_BACKEND)
  kanariv_add_header_self_containment()
endif()

# Umbrella module (optional, headers are canonical)
if(KANARIV_ENABLE_MODULES AND NOT KANARIV_USE_RUST_BACKEND)
  add_library(kanariv_umbrella STATIC)
  target_sources(kanariv_umbrella PUBLIC FILE_SET CXX_MODULES TYPE CXX_MODULES BASE_DIRS ${CMAKE_CURRENT_SOURCE_DIR}/modules FILES modules/kanariv.cppm)
  target_include_directories(kanariv_umbrella PUBLIC $<BUILD_INTERFACE:${CMAKE_CURRENT_BINARY_DIR}/include>)
  target_link_libraries(kanariv_umbrella PUBLIC kanariv::types kanariv::utils kanariv::contracts kanariv::config kanariv::dsp kanariv::media kanariv::player kanariv::db kanariv::library kanariv::engine kanariv::ipc kanariv::service kanariv::client kanariv::app)
  ca_set_warnings(kanariv_umbrella)
  ca_set_module_warnings(kanariv_umbrella)
  kanariv_apply_extra_flags(kanariv_umbrella)
  if(KANARIV_ENABLE_SANITIZERS)
    kanariv_apply_sanitizers(kanariv_umbrella)
  endif()
endif()

include(CMakePackageConfigHelpers)
# W5/W13: component vocabulary advertised by the installed config. Everything
# in KANARIV_COMPONENTS is exported except cli (an executable, not a library).
set(KANARIV_EXPORTED_COMPONENTS ${KANARIV_COMPONENTS})
list(REMOVE_ITEM KANARIV_EXPORTED_COMPONENTS cli)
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

# Examples (C parity: mini + player_db_demo + engine_demo)
if(KANARIV_ENABLE_EXAMPLES AND NOT KANARIV_USE_RUST_BACKEND)
  kanariv_add_example(kanariv_mini examples/mini_cpp.cpp LIBS kanariv::player kanariv::utils)
  kanariv_add_example(kanariv_player_db_demo examples/player_db_demo.cpp LIBS kanariv::player kanariv::db kanariv::utils)
  kanariv_add_example(kanariv_engine_demo examples/engine_demo.cpp LIBS kanariv::engine kanariv::db kanariv::player kanariv::utils)
endif()

# Modules-only consumer check: same program as mini_cpp, but importing
# modules instead of including headers. Modules build only.
if(KANARIV_ENABLE_EXAMPLES AND KANARIV_ENABLE_MODULES AND NOT KANARIV_USE_RUST_BACKEND)
  add_executable(kanariv_mini_mod examples/mini_mod.cpp)
  target_link_libraries(kanariv_mini_mod PRIVATE kanariv::player kanariv::utils)
  target_compile_features(kanariv_mini_mod PRIVATE cxx_std_23)
  kanariv_apply_extra_flags(kanariv_mini_mod)
  if(KANARIV_ENABLE_SANITIZERS)
    kanariv_apply_sanitizers(kanariv_mini_mod)
  endif()
endif()

include(cmake/Tests.cmake)

if(EMSCRIPTEN AND NOT KANARIV_USE_RUST_BACKEND)
  add_subdirectory(src/wasm)
endif()

# Unified Rust backend or optional experimental Rust components. Isolated under
# rust/ so the C++ component graph is unaffected when disabled. Placed after
# Tests.cmake so `enable_testing()` is active for Rust CTest entries.
if(KANARIV_USE_RUST_BACKEND OR KANARIV_ENABLE_RUST_CLI OR KANARIV_ENABLE_RUST_DB OR (KANARIV_ENABLE_TUI AND NOT EMSCRIPTEN AND NOT ANDROID))
  add_subdirectory(rust)
endif()

# Bundle FFmpeg runtime DLLs/dylibs and run Apple fixups after all install
# rules (including rust/ when KANARIV_USE_RUST_BACKEND=ON) so the executable
# and shared library exist in the staged install tree.
include(cmake/BundleFFmpeg.cmake)

# CPack packaging configuration.
include(cmake/Packaging.cmake)

endif() # KANARIV_BUILD_LIBRARIES
