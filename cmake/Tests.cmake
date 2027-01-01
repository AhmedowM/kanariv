# Tests -- Catch2 via system package or FetchContent.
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

  function(kanariv_add_catch_test name)
    cmake_parse_arguments(PARSE_ARGV 1 ARG "WITH_TEST_DATA;WITH_ALLOW_MULTIPLE_DEFINITION;PUBLIC_ONLY" "TEST_CLI_BIN" "SRCS;LIBS")
    add_executable(${name} ${ARG_SRCS})
    target_link_libraries(${name} PRIVATE ${ARG_LIBS} Catch2::Catch2WithMain)
    if(ARG_PUBLIC_ONLY)
      target_include_directories(${name} PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests ${CMAKE_CURRENT_SOURCE_DIR}/include)
    else()
      # + src/: white-box tests cover src-internal helpers (engine detail fns)
      # directly. Build-tree only -- src/ is never installed.
      target_include_directories(${name} PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests ${CMAKE_CURRENT_SOURCE_DIR}/src ${CMAKE_CURRENT_SOURCE_DIR}/include)
      target_include_directories(${name} SYSTEM PRIVATE third_party third_party/sqlite3 third_party/blake3)
    endif()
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

  set(_kanariv_blackbox_test_srcs
    tests/test_analyzer.cpp
    tests/test_visualizer.cpp
    tests/test_decoder.cpp
    tests/test_dsp_extras.cpp
    tests/test_eq.cpp
    tests/test_ffmpeg.cpp
    tests/test_fft.cpp
    tests/test_library_analyze.cpp
    tests/test_loudness.cpp
    tests/test_player_integration.cpp
    tests/test_reader.cpp
    tests/test_storage_source.cpp
    tests/test_types_engine.cpp
    tests/test_utils_json.cpp
    tests/test_utils_misc.cpp
    tests/test_utils_result.cpp
    tests/test_utils_ring.cpp
    tests/test_utils_thread.cpp
    tests/test_wasm_core.cpp
  )
  if(KANARIV_BUILD_SHARED)
    set(_kanariv_blackbox_libs kanariv::sdk)
  else()
    set(_kanariv_blackbox_libs
      kanariv::engine kanariv::library kanariv::storage kanariv::player
      kanariv::media kanariv::dsp kanariv::config kanariv::utils kanariv::sqlite3)
  endif()
  kanariv_add_catch_test(kanariv_tests
    SRCS ${_kanariv_blackbox_test_srcs}
    LIBS ${_kanariv_blackbox_libs}
    PUBLIC_ONLY
    WITH_TEST_DATA
  )

  set(_kanariv_whitebox_test_srcs
    tests/test_client.cpp
    tests/test_config.cpp
    tests/test_engine_events.cpp
    tests/test_engine_gapless.cpp
    tests/test_engine_history.cpp
    tests/test_engine_queue.cpp
    tests/test_engine_queue_lock.cpp
    tests/test_engine_replay_gain.cpp
    tests/test_engine_state.cpp
    tests/test_engine_transition_policy.cpp
    tests/test_ipc.cpp
    tests/test_media_scan.cpp
    tests/test_media_source.cpp
    tests/test_output.cpp
    tests/test_service_host.cpp
    tests/test_storage.cpp
    tests/test_storage_json.cpp
    tests/test_storage_scan.cpp
    tests/test_storage_search.cpp
    tests/test_tag_write.cpp
    tests/test_utils_log.cpp
    tests/test_utils_queue.cpp
  )
  kanariv_add_catch_test(kanariv_whitebox_tests
    SRCS ${_kanariv_whitebox_test_srcs}
    LIBS kanariv::service kanariv::ipc kanariv::engine kanariv::library
         kanariv::storage kanariv::player kanariv::media kanariv::dsp
         kanariv::config kanariv::utils kanariv::sqlite3
    WITH_TEST_DATA
    WITH_ALLOW_MULTIPLE_DEFINITION
  )
  if(MSVC)
    target_compile_options(kanariv_whitebox_tests PRIVATE /bigobj)
  endif()

  if(APPLE)
    kanariv_add_catch_test(test_media_session_mac
      SRCS tests/test_media_session_mac.mm
      LIBS kanariv::service kanariv::utils
           "-framework MediaPlayer" "-framework Foundation" "-framework AppKit")
  endif()

  # CLI golden tests: spawn the real executable with hermetic temp configs
  # and assert on stdout/stderr/exit codes (help texts, parse errors,
  # no-daemon errors, full daemon lifecycle). Needs the CLI binary, so it
  # only exists when KANARIV_BUILD_CLI is on.
  if(TARGET kanariv_rust_cli)
    kanariv_add_catch_test(test_cli_golden
      SRCS tests/test_cli_golden.cpp
      LIBS Catch2::Catch2WithMain
      WITH_TEST_DATA
      TEST_CLI_BIN "${CMAKE_BINARY_DIR}/kanariv${CMAKE_EXECUTABLE_SUFFIX}")
    add_dependencies(test_cli_golden kanariv_rust_cli)
    if(TARGET kanarivd)
      add_dependencies(test_cli_golden kanarivd)
    endif()
  endif()
endif()
