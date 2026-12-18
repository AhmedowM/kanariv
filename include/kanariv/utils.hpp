#pragma once

/**
 * @file utils.hpp
 * @brief Main header for kanariv.utils -- includes all utility partitions.
 * @defgroup kanariv_utils kanariv utilities
 * @details This header includes all public partitions of kanariv.utils:
 * - status_format: StatusCode, toString, formatter
 * - error: Error, Expected, makeError
 * - log: LogLevel, Logger
 * - math: clampVolume, toHex, fromHex
 * - parse: parseId (the one decimal id/position rule)
 * - ring: SpscRing
 * - thread: sleepFor, sleepForMs, setThreadName
 * - time: unixMillis (the wall-clock unit of persisted timestamps)
 * - print: portable print/println facade (see print.hpp)
 * - json: opaque Json/JsonRef value type (backend stays behind src/ walls)
 * - record_json: TrackRow <-> Json codec shared by storage and ipc
 * - generator: portable Generator (libc++ lacks std::generator)
 *
 * Internal-only helpers (MpscQueue, the rotating file sink) live in
 * src/utils/ and are NOT installed.
 */

#include <kanariv/utils/base64.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/generator.hpp>
#include <kanariv/utils/json.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/math.hpp>
#include <kanariv/utils/parse.hpp>
#include <kanariv/utils/print.hpp>
#include <kanariv/utils/record_json.hpp>
#include <kanariv/utils/ring.hpp>
#include <kanariv/utils/status_format.hpp>
#include <kanariv/utils/thread.hpp>
#include <kanariv/utils/time.hpp>
