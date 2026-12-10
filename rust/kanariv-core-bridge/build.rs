//! Builds the C++ half of the bridge — the cxx-generated glue plus the host
//! facade — as a static archive over the `CMake` tree's component archives.
//!
//! Two facts from the spike drive this script (§15.1 predicted neither):
//!
//! * **The CRT has to match Rust's.** A Debug C++ tree is built against the
//!   debug CRT with `_ITERATOR_DEBUG_LEVEL=2`, so its archives cannot be linked
//!   into a Rust binary at all — LNK2038, then unresolved `_calloc_dbg`. This
//!   bridge therefore consumes a release-CRT tree, which is also what §15.5
//!   asks Phase D to add: `python scripts/configure.py release --toolchain clang
//!   --define KANARIV_BUILD_STATIC=ON` is 54 targets and about 50 MB.
//! * **The C++ tree stays the source of truth.** The build directory comes from
//!   `KANARIV_CPP_BUILD_DIR` (default: the release tree, else `build/dev`), and
//!   so does the compiler.
//!
//! ```sh
//! KANARIV_CPP_BUILD_DIR=D:/Projects/kanariv/build/release-clang-ninja-x64 cargo test -p kanariv-core-bridge
//! ```

use std::path::{Path, PathBuf};

/// Wire-identical C++ sources; a change here must recompile the archive.
const WATCHED: &[&str] = &[
    "src/bridge.rs",
    "cpp/host.cpp",
    "cpp/rust_storage.hpp",
    "include/kanariv/core/host.hpp",
    "build.rs",
];

/// `CMake` component archives the facade links, in dependency order.
const CPP_LIBRARIES: &[&str] = &["engine", "media", "player", "dsp", "utils"];

/// Vendored archives, which `CMake` names without the `_static` suffix.
///
/// `sqlite3` is deliberately absent: the tree builds it as a shared library, so its
/// `.lib` is an import library, and linking it beside `kanariv-db`'s bundled SQLite puts
/// two independent engines on one database file -- separate page caches, separate lock
/// tables, and no `SQLITE_BUSY` between the layers that should be coordinating. The Rust
/// bundle is the single one both sides bind to; `db_static` asks for nothing beyond the
/// core API it provides.
const VENDOR_LIBRARIES: &[&str] = &["blake3", "kissfft", "cavacore"];

/// `FFmpeg` libraries the decoder path needs, as the MSVC import libs name them.
const FFMPEG_LIBRARIES: &[&str] = &["avformat", "avcodec", "avutil", "swresample"];

/// Release-CRT trees, most specific first, then the Debug one it must not be.
///
/// The static tree wins because the bridge links the core into a Rust binary: a tree built
/// `KANARIV_BUILD_SHARED=ON` hands `blake3` as an import library, so the daemon ends up
/// needing its DLL at run time. `build/release-clang-ninja-x64` is kept as the fallback for
/// a machine that has only that one, and the cost shows up as the vendor imports in
/// `kanariv-rs.exe`.
const TREE_CANDIDATES: &[&str] = &[
    "build/release-rust",
    "build/release-cpp",
    "build/release",
    "build/release-static-clang-ninja-x64",
    "build/release-rust-static-clang-ninja-x64",
    "build/release-rust-clang-ninja-x64",
    "build/release-clang-ninja-x64",
    "build/release-lto-clang-ninja-x64",
    "build/dev-rust-clang-ninja-x64",
];

fn main() -> Result<(), Box<dyn std::error::Error>> {
    for path in WATCHED {
        println!("cargo:rerun-if-changed={path}");
    }
    println!("cargo:rerun-if-env-changed=KANARIV_CPP_BUILD_DIR");
    println!("cargo:rerun-if-env-changed=CXX");

    let target_os = std::env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    let target_env = std::env::var("CARGO_CFG_TARGET_ENV").unwrap_or_default();

    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR")?);
    let repo = clean(&manifest.join("..").join("..").canonicalize()?);
    let build_dir = select_tree(&repo)?;
    for library in CPP_LIBRARIES {
        let path = build_dir.join(archive_name(&target_os, &format!("{library}_static")));
        // The archives are inputs, not just prerequisites: a C++ rebuild in this tree
        // must relink the bridge, or Rust answers from the engine it was first built
        // against. `require` only proves the file exists.
        println!("cargo:rerun-if-changed={}", clean(&path).display());
        require(&path, &format!("{library}_static"), &build_dir)?;
    }
    for library in VENDOR_LIBRARIES {
        let path = build_dir.join(archive_name(&target_os, library));
        println!("cargo:rerun-if-changed={}", clean(&path).display());
        require(&path, library, &build_dir)?;
    }
    let cmake_cache_path = build_dir.join("CMakeCache.txt");
    println!(
        "cargo:rerun-if-changed={}",
        clean(&cmake_cache_path).display()
    );
    let cmake_cache = std::fs::read_to_string(&cmake_cache_path).ok();

    let compiler = cxx_compiler(&build_dir, cmake_cache.as_deref());
    let is_cl_style = compiler.as_deref().map_or_else(
        || target_env == "msvc",
        |c| {
            let stem = Path::new(c)
                .file_stem()
                .and_then(|s| s.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            stem == "cl" || stem == "clang-cl"
        },
    );

    let mut build = cxx_build::bridge("src/bridge.rs");
    build
        .file("cpp/host.cpp")
        // The facade's own headers, then the C++ tree it borrows.
        .include("include")
        .include(repo.join("include"))
        .include(repo.join("src"))
        .include(build_dir.join("include"))
        .std(if is_cl_style { "c++latest" } else { "c++23" })
        .flag_if_supported("-Wall")
        .flag_if_supported("-Wextra")
        .flag_if_supported("-Wpedantic")
        // cxx names its generated symbols with '$', which clang warns about.
        .flag_if_supported("-Wno-dollar-in-identifier-extension");
    if target_env == "msvc" {
        // Dynamic CRT, the one rustc links. Without these, clang emits objects
        // that pull the static CRT and the link disagrees with libstd.
        build.define("_MT", None).define("_DLL", None);
    }
    if target_os == "emscripten" {
        build.flag("-fPIC");
    }
    if let Some(compiler) = compiler {
        build.compiler(compiler);
    }
    build.compile("kanariv_core_host");

    println!("cargo:rustc-link-search=native={}", build_dir.display());
    for library in CPP_LIBRARIES {
        println!("cargo:rustc-link-lib=static={library}_static");
    }
    for library in VENDOR_LIBRARIES {
        println!("cargo:rustc-link-lib=static={library}");
    }
    // The decoder path binds to FFmpeg where the tree found it. `CMake` may have
    // picked the GNU-shaped import libs, so the MSVC ones are requested by the
    // directory it recorded plus their plain names.
    for dir in ffmpeg_dirs(cmake_cache.as_deref()) {
        println!("cargo:rustc-link-search=native={dir}");
    }
    let ffmpeg_kind = if target_os == "emscripten" {
        "static"
    } else {
        "dylib"
    };
    for library in FFMPEG_LIBRARIES {
        println!("cargo:rustc-link-lib={ffmpeg_kind}={library}");
    }
    emit_system_libs(&target_os);
    Ok(())
}

fn emit_system_libs(target_os: &str) {
    match target_os {
        "windows" => {
            for library in ["kernel32", "user32", "advapi32", "ole32", "winmm"] {
                println!("cargo:rustc-link-lib=dylib={library}");
            }
        }
        "macos" => {
            for framework in ["CoreAudio", "AudioToolbox", "CoreFoundation"] {
                println!("cargo:rustc-link-lib=framework={framework}");
            }
        }
        "android" => {
            for library in ["log", "android", "dl", "m"] {
                println!("cargo:rustc-link-lib=dylib={library}");
            }
        }
        "emscripten" => {
            // Emscripten links libc++/pthreads/WebAudio via emcc flags.
        }
        _ => {
            for library in ["pthread", "dl", "m"] {
                println!("cargo:rustc-link-lib=dylib={library}");
            }
        }
    }
}

fn archive_name(target_os: &str, stem: &str) -> String {
    if target_os == "windows" {
        format!("{stem}.lib")
    } else {
        format!("lib{stem}.a")
    }
}

/// The directories holding the `FFmpeg` imports the tree links against.
fn ffmpeg_dirs(cache: Option<&str>) -> Vec<String> {
    let Some(cache) = cache else {
        return Vec::new();
    };
    let mut dirs = Vec::new();
    for line in cache
        .lines()
        .filter(|line| line.starts_with("FFmpeg_") && line.contains("_LIBRARY:FILEPATH="))
    {
        let Some(path) = line.split('=').nth(1) else {
            continue;
        };
        let Some(parent) = Path::new(path).parent().map(Path::to_path_buf) else {
            continue;
        };
        let text = clean(&parent).display().to_string();
        if !dirs.contains(&text) {
            dirs.push(text);
        }
    }
    dirs
}

/// Chooses the C++ tree to link, rejecting incompatible Windows `/MDd` Debug trees.
///
/// The bridge links the core statically, so the C++ archives' CRT has to match the
/// release `/MD` CRT that `rustc` links into `libstd`:
/// - any non-Debug tree (`Release`, `RelWithDebInfo`, `MinSizeRel`),
/// - any non-Windows tree, or
/// - a Windows `Debug` tree configured with `KANARIV_USE_RUST_BACKEND=ON` (or
///   `CMAKE_MSVC_RUNTIME_LIBRARY=MultiThreadedDLL`), which forces `/MD` alongside `-O0 -g`.
fn select_tree(repo: &Path) -> Result<PathBuf, Box<dyn std::error::Error>> {
    let requested = std::env::var("KANARIV_CPP_BUILD_DIR")
        .ok()
        .filter(|v| !v.is_empty());
    let candidates = requested
        .as_deref()
        .map(PathBuf::from)
        .into_iter()
        .chain(TREE_CANDIDATES.iter().map(|dir| repo.join(dir)));
    let mut debug: Option<PathBuf> = None;
    for dir in candidates {
        let cache = dir.join("CMakeCache.txt");
        if !cache.exists() {
            continue;
        }
        if !cfg!(windows)
            || is_rust_compatible_tree(&cache)
            || build_type(&cache).is_some_and(|kind| kind != "Debug")
        {
            return Ok(clean(&dir));
        }
        debug.get_or_insert(dir.clone());
    }
    Err(Box::from(match debug {
        Some(dir) => format!(
            "{} is a Debug tree built with /MDd; its CRT cannot link into a Rust binary \
             (LNK2038 on _ITERATOR_DEBUG_LEVEL). Configure either a Rust-backend Debug tree \
             or a release tree:\n  \
             python scripts/configure.py dev --backend rust --toolchain clang\n  \
             python scripts/configure.py release --toolchain clang \
             --define KANARIV_BUILD_STATIC=ON",
            dir.display()
        ),
        None => "no compatible C++ build tree found; configure one:\n  \
                python scripts/configure.py dev --backend rust --toolchain clang"
            .to_string(),
    }))
}

/// Returns true when the `CMake` cache opted into the Rust backend or `MultiThreadedDLL`.
fn is_rust_compatible_tree(cache: &Path) -> bool {
    let Ok(text) = std::fs::read_to_string(cache) else {
        return false;
    };
    text.lines().any(|line| {
        line == "KANARIV_USE_RUST_BACKEND:BOOL=ON"
            || (line.starts_with("CMAKE_MSVC_RUNTIME_LIBRARY:")
                && line.contains("MultiThreadedDLL"))
    })
}

/// The `CMAKE_BUILD_TYPE` recorded in a `CMake` cache.
fn build_type(cache: &Path) -> Option<String> {
    let text = std::fs::read_to_string(cache).ok()?;
    Some(
        text.lines()
            .find_map(|line| line.strip_prefix("CMAKE_BUILD_TYPE:STRING="))?
            .to_string(),
    )
}

/// Drops the `\\?\` prefix that `canonicalize` adds on Windows: clang does not
/// accept it as an include directory, so the headers would silently miss.
fn clean(path: &Path) -> PathBuf {
    let text = path.display().to_string();
    PathBuf::from(text.strip_prefix(r"\\?\").unwrap_or(&text))
}

/// Fails with a pointer to the `CMake` target to build, rather than a linker error.
fn require(path: &Path, library: &str, build_dir: &Path) -> Result<(), Box<dyn std::error::Error>> {
    if path.exists() {
        return Ok(());
    }
    Err(Box::from(format!(
        "{library} is not built in {}; configure and build it first, for example:\n  \
         cmake --build {} --target {library}_static -j 2",
        path.display(),
        build_dir.display()
    )))
}

/// Picks the compiler for the bridge: `$CXX` wins, then whatever the `CMake`
/// tree was configured with, then `cc`'s own default.
///
/// Matching `CMake` matters on Windows. Left alone, `cc` selects `cl.exe`, and
/// this tree's headers do not survive `cl -std:c++23`: it rejects nested
/// namespace definitions because MSVC has no C++23 mode yet.
fn cxx_compiler(build_dir: &Path, cmake_cache: Option<&str>) -> Option<String> {
    if let Some(target) = std::env::var("TARGET").ok().filter(|v| !v.is_empty()) {
        let key = format!("CXX_{}", target.replace('-', "_"));
        if let Some(cxx) = std::env::var(&key).ok().filter(|value| !value.is_empty()) {
            return Some(cxx);
        }
    }
    if let Some(cxx) = std::env::var("CXX").ok().filter(|value| !value.is_empty()) {
        return Some(cxx);
    }
    if let Some(found) = cmake_cache.and_then(compiler_from_cache) {
        return Some(found);
    }
    if let Some(found) = compiler_from_record(build_dir) {
        return Some(found);
    }
    println!("cargo:warning=no C++ compiler from the build tree; falling back to cc's default");
    None
}

/// The compiler as the tree's own `CMakeCache.txt` records it.
fn compiler_from_cache(cache: &str) -> Option<String> {
    for key in ["CMAKE_CXX_COMPILER", "_kanariv_win_clangxx"] {
        let prefix = format!("{key}:FILEPATH=");
        let found = cache
            .lines()
            .find_map(|line| line.strip_prefix(&prefix))
            .filter(|entry| Path::new(entry).exists())
            .map(str::to_owned);
        if found.is_some() {
            return found;
        }
    }
    None
}

/// The compiler as `CMake` wrote it into its per-version compiler record, which
/// is where a toolchain-file configure leaves it.
fn compiler_from_record(build_dir: &Path) -> Option<String> {
    let entries = std::fs::read_dir(build_dir.join("CMakeFiles")).ok()?;
    for entry in entries.flatten() {
        let record = entry.path().join("CMakeCXXCompiler.cmake");
        let Ok(text) = std::fs::read_to_string(&record) else {
            continue;
        };
        let Some(line) = text
            .lines()
            .find(|line| line.starts_with("set(CMAKE_CXX_COMPILER "))
        else {
            continue;
        };
        let path = line
            .trim_start_matches("set(CMAKE_CXX_COMPILER ")
            .trim_end_matches(')');
        let path = path.trim_matches(|c| c == '"' || c == ' ');
        if Path::new(path).exists() {
            return Some(path.replace('\\', "/"));
        }
    }
    None
}
