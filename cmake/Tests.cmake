# Tests -- Catch2 via system package or FetchContent (144 tests:
# utils/player/db/engine/ipc/cli paths).
if(KANARIV_ENABLE_TESTS)
  find_package(Catch2 QUIET)
  if(NOT Catch2_FOUND)
    # Keep Catch2 out of our install/packages (cf. JSON_Install=OFF above).
    set(CATCH_INSTALL_DOCS OFF)
    set(CATCH_INSTALL_EXTRAS OFF)
    FetchContent_Declare(
      Catch2
      GIT_REPOSITORY https://github.com/catchorg/Catch2.git
      # Commit-pinned, not the v3.16.0 tag: tag moves must not change a build.
      GIT_TAG 317ac1ed4c0bb6e6b91eafc817e05c488feffcb3 # v3.16.0
    )
    FetchContent_MakeAvailable(Catch2)
  else()
    message(STATUS "Catch2 found (system): tests link Catch2::Catch2WithMain")
  endif()
  include(CTest)
  include(Catch)
  enable_testing()

  if(KANARIV_TEST_NOAUDIO)
    add_compile_definitions(KANARIV_TEST_NOAUDIO_BUILD=1)
  endif()

  function(kanariv_add_catch_test name src)
    cmake_parse_arguments(PARSE_ARGV 2 ARG "WITH_TEST_DATA;WITH_ALLOW_MULTIPLE_DEFINITION" "TEST_CLI_BIN" "LIBS")
    add_executable(${name} ${src})
    target_link_libraries(${name} PRIVATE ${ARG_LIBS} Catch2::Catch2WithMain)
    # + src/: white-box tests cover src-internal helpers (engine detail fns)
    # directly. Build-tree only -- src/ is never installed.
    target_include_directories(${name} PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests ${CMAKE_CURRENT_SOURCE_DIR}/src ${CMAKE_CURRENT_SOURCE_DIR}/include)
    target_include_directories(${name} SYSTEM PRIVATE vendor)
    target_compile_features(${name} PRIVATE cxx_std_23)
    kanariv_apply_extra_flags(${name})
    if(ARG_WITH_TEST_DATA)
      target_compile_definitions(${name} PRIVATE TEST_DATA_DIR="${CMAKE_CURRENT_SOURCE_DIR}/tests/fixtures")
    endif()
    if(ARG_TEST_CLI_BIN)
      target_compile_definitions(${name} PRIVATE TEST_CLI_BIN="${ARG_TEST_CLI_BIN}")
    endif()
    if(ARG_WITH_ALLOW_MULTIPLE_DEFINITION)
      target_link_options(${name} PRIVATE $<$<AND:$<CXX_COMPILER_ID:GNU>,$<NOT:$<PLATFORM_ID:Darwin>>>:-Wl,--allow-multiple-definition>)
    endif()
    if(KANARIV_ENABLE_SANITIZERS)
      kanariv_apply_sanitizers(${name})
    endif()
    catch_discover_tests(${name} PROPERTIES SKIP_RETURN_CODE 4)
    # Pin test discovery to the shared libraries it links so Ninja cannot
    # run catch_discover_tests (which executes the binary) while the DLLs
    # it depends on are still being linked in parallel. On Windows a
    # partially-linked DLL produces STATUS_ENTRYPOINT_NOT_FOUND (0xc0000139).
    foreach(lib ${ARG_LIBS})
      if(TARGET ${lib})
        add_dependencies(${name} ${lib})
      endif()
    endforeach()
  endfunction()

  kanariv_add_catch_test(test_utils_result tests/test_utils_result.cpp LIBS kanariv::utils)
  kanariv_add_catch_test(test_utils_ring tests/test_utils_ring.cpp LIBS kanariv::utils)
  kanariv_add_catch_test(test_utils_queue tests/test_utils_queue.cpp LIBS kanariv::utils)
  kanariv_add_catch_test(test_utils_thread tests/test_utils_thread.cpp LIBS kanariv::utils)
  kanariv_add_catch_test(test_utils_log tests/test_utils_log.cpp LIBS kanariv::utils)
  kanariv_add_catch_test(test_utils_json tests/test_utils_json.cpp LIBS kanariv::utils)
  kanariv_add_catch_test(test_utils_misc tests/test_utils_misc.cpp LIBS kanariv::utils)

  # T1: the `types` layer must be includable without any `utils` header.
  kanariv_add_catch_test(test_types_engine tests/test_types_engine.cpp LIBS kanariv::types kanariv::utils)

  kanariv_add_catch_test(test_reader tests/test_reader.cpp LIBS kanariv::player kanariv::media kanariv::utils)
  kanariv_add_catch_test(test_decoder tests/test_decoder.cpp LIBS kanariv::player kanariv::media kanariv::utils WITH_TEST_DATA)
  kanariv_add_catch_test(test_ffmpeg tests/test_ffmpeg.cpp LIBS kanariv::player kanariv::media kanariv::utils WITH_TEST_DATA)

  kanariv_add_catch_test(test_output tests/test_output.cpp LIBS kanariv::player kanariv::utils)

  # Transition decisions (pure header): the crossfade/gap/gapless precedence at
  # near-end and at EOF, exercised without an engine or an audio device.
  kanariv_add_catch_test(test_engine_transition_policy tests/test_engine_transition_policy.cpp LIBS kanariv::utils)
  # Queue-lock fairness (pure header): arrival order, no barging, and a waiter
  # that times out mid-line, without a database or an audio device.
  kanariv_add_catch_test(test_engine_queue_lock tests/test_engine_queue_lock.cpp LIBS kanariv::utils)

  kanariv_add_catch_test(test_config tests/test_config.cpp LIBS kanariv::config kanariv::utils)
  kanariv_add_catch_test(test_media_source tests/test_media_source.cpp LIBS kanariv::media kanariv::player kanariv::utils)
  kanariv_add_catch_test(test_fft tests/test_fft.cpp LIBS kanariv::dsp kanariv::utils)
  kanariv_add_catch_test(test_loudness tests/test_loudness.cpp LIBS kanariv::dsp kanariv::utils)
  kanariv_add_catch_test(test_engine_replay_gain tests/test_engine_replay_gain.cpp LIBS kanariv::types kanariv::utils)
  # M8/M10: scan-walker skip/issue reporting and the swr spill-loop helper.
  kanariv_add_catch_test(test_media_scan tests/test_media_scan.cpp LIBS kanariv::media kanariv::utils)

  # Tests below require the C++ sqlite3/db/library/ipc/service/client/app/cli layers,
  # which are skipped when KANARIV_USE_RUST_BACKEND=ON (Rust replaces those layers).
  if(NOT KANARIV_USE_RUST_BACKEND)
    kanariv_add_catch_test(test_db tests/test_db.cpp LIBS kanariv::storage kanariv::utils kanariv::sqlite3)

    kanariv_add_catch_test(test_engine_queue tests/test_engine_queue.cpp LIBS kanariv::engine kanariv::storage kanariv::player kanariv::utils kanariv::sqlite3)
    kanariv_add_catch_test(test_engine_history tests/test_engine_history.cpp LIBS kanariv::engine kanariv::storage kanariv::player kanariv::utils kanariv::sqlite3)
    kanariv_add_catch_test(test_engine_events tests/test_engine_events.cpp LIBS kanariv::engine kanariv::storage kanariv::player kanariv::utils kanariv::sqlite3)
    kanariv_add_catch_test(test_engine_state tests/test_engine_state.cpp LIBS kanariv::engine kanariv::storage kanariv::player kanariv::utils kanariv::sqlite3)
    kanariv_add_catch_test(test_engine_gapless tests/test_engine_gapless.cpp LIBS kanariv::engine kanariv::storage kanariv::player kanariv::utils kanariv::sqlite3)
    kanariv_add_catch_test(test_wasm_core tests/test_wasm_core.cpp LIBS kanariv::engine kanariv::storage kanariv::player kanariv::media kanariv::utils kanariv::sqlite3)

    kanariv_add_catch_test(test_db_scan tests/test_db_scan.cpp LIBS kanariv::library kanariv::storage kanariv::media kanariv::utils kanariv::sqlite3)
    kanariv_add_catch_test(test_tag_write tests/test_tag_write.cpp LIBS kanariv::service kanariv::storage kanariv::player kanariv::utils kanariv::sqlite3 WITH_TEST_DATA)
    kanariv_add_catch_test(test_db_search tests/test_db_search.cpp LIBS kanariv::storage kanariv::utils kanariv::sqlite3)
    kanariv_add_catch_test(test_db_json tests/test_db_json.cpp LIBS kanariv::storage kanariv::utils kanariv::sqlite3)

    kanariv_add_catch_test(test_player_integration tests/test_player_integration.cpp LIBS kanariv::engine kanariv::storage kanariv::player kanariv::utils kanariv::sqlite3 WITH_TEST_DATA)

    kanariv_add_catch_test(test_ipc tests/test_ipc.cpp LIBS kanariv::service kanariv::ipc kanariv::engine kanariv::storage kanariv::player kanariv::utils kanariv::sqlite3 WITH_ALLOW_MULTIPLE_DEFINITION)
    kanariv_add_catch_test(test_client tests/test_client.cpp LIBS kanariv::ipc kanariv::config kanariv::utils)
    if(TARGET kanariv_cli_shell)
      kanariv_add_catch_test(test_app_render tests/test_app_render.cpp LIBS kanariv_cli_shell)
    endif()

    # CLI policy helpers (exit-code table, retry backoff, ANSI gate, stop-flag
    # polling): pure logic from cli/src/shell/cli_helpers.hpp, exercised without
    # spawning the CLI or a daemon.
    kanariv_add_catch_test(test_cli_logic tests/test_cli_logic.cpp LIBS kanariv::utils)
    target_include_directories(test_cli_logic PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/cli/src/shell)

    # Declaration-vocabulary tripwire: the hand-written dispatch chain must stay
    # in sync with the declared leaf subcommands (roadmap L6). Links the same
    # shell library the binary ships.
    if(TARGET kanariv_cli_shell)
      kanariv_add_catch_test(test_cli_commands tests/test_cli_commands.cpp LIBS kanariv_cli_shell)
    endif()

    kanariv_add_catch_test(test_db_source tests/test_db_source.cpp LIBS kanariv::storage kanariv::utils kanariv::sqlite3)
    kanariv_add_catch_test(test_service_host tests/test_service_host.cpp LIBS kanariv::service kanariv::config kanariv::storage kanariv::utils kanariv::sqlite3)

    # ReplayGain producer: real decode through the library pass, plus the
    # playback-side mode selection (white-box header from src/engine).
    kanariv_add_catch_test(test_library_analyze tests/test_library_analyze.cpp LIBS kanariv::library kanariv::storage kanariv::media kanariv::dsp kanariv::utils kanariv::sqlite3)

    if(APPLE)
      kanariv_add_catch_test(test_media_session_mac tests/test_media_session_mac.mm
        LIBS kanariv::service kanariv::utils
             "-framework MediaPlayer" "-framework Foundation" "-framework AppKit")
    endif()
  endif()

  # CLI golden tests: spawn the real executable with hermetic temp configs
  # and assert on stdout/stderr/exit codes (help texts, parse errors,
  # no-daemon errors, full daemon lifecycle). Needs the CLI binary, so it
  # only exists when KANARIV_BUILD_CLI is on.
  if(TARGET kanariv_cli)
    kanariv_add_catch_test(test_cli_golden tests/test_cli_golden.cpp LIBS Catch2::Catch2WithMain WITH_TEST_DATA TEST_CLI_BIN "$<TARGET_FILE:kanariv_cli>")
    if(TARGET kanarivd)
      add_dependencies(test_cli_golden kanarivd)
    endif()
  endif()
endif()
