//! Builds the C++ half of the bridge — the cxx-generated glue plus the host
//! facade — and connects it to what the `CMake` tree already produces.
//!
//! Two facts from the spike drive this script (§15.1 predicted neither):
//!
//! * **The CRT has to match Rust's.** `cc` gives clang++ a static release CRT
//!   unless `_MT`/`_DLL` say otherwise, and rustc links the dynamic release CRT.
//!   The `build/dev` archives are built against the *debug* CRT, so linking them
//!   into a Rust binary trips LNK2038 on `_ITERATOR_DEBUG_LEVEL` and
//!   `RuntimeLibrary`. The C++ components are consumed through their DLLs
//!   instead, which keeps their CRT behind a module boundary.
//! * **The C++ tree stays the source of truth.** The build directory comes from
//!   `KANARIV_CPP_BUILD_DIR` (default `build/dev`), and so does the compiler.
//!
//! A test executable needs `utils.dll` at load time, which this script copies
//! next to it; running from a shell with that directory on `PATH` works too.
//!
//! ```sh
//! KANARIV_CPP_BUILD_DIR=D:/Projects/kanariv/build/dev cargo test -p kanariv-core-bridge
//! ```

use std::path::{Path, PathBuf};

/// Wire-identical C++ sources; a change here must recompile the archive.
const WATCHED: &[&str] = &[
    "src/bridge.rs",
    "cpp/host.cpp",
    "include/kanariv/core/host.hpp",
    "build.rs",
];

/// C++ components the facade calls into, named as their `CMake` targets are.
const CPP_LIBRARIES: &[&str] = &["utils"];

fn main() -> Result<(), Box<dyn std::error::Error>> {
    for path in WATCHED {
        println!("cargo:rerun-if-changed={path}");
    }
    println!("cargo:rerun-if-env-changed=KANARIV_CPP_BUILD_DIR");
    println!("cargo:rerun-if-env-changed=CXX");

    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR")?);
    let repo = clean(&manifest.join("..").join("..").canonicalize()?);
    let build_dir = clean(
        &std::env::var("KANARIV_CPP_BUILD_DIR")
            .map_or_else(|_| repo.join("build").join("dev"), PathBuf::from),
    );
    for library in CPP_LIBRARIES {
        require(
            &build_dir.join(format!("{library}.lib")),
            library,
            &build_dir,
        )?;
    }

    let mut build = cxx_build::bridge("src/bridge.rs");
    build
        .file("cpp/host.cpp")
        // The facade's own headers, then the C++ tree it borrows.
        .include("include")
        .include(repo.join("include"))
        .include(repo.join("src"))
        .include(build_dir.join("include"))
        .std("c++23")
        // Dynamic CRT, the one rustc links. Without these, clang emits objects
        // that pull the static CRT and the link disagrees with libstd.
        .define("_MT", None)
        .define("_DLL", None)
        .flag_if_supported("-Wall")
        .flag_if_supported("-Wextra")
        .flag_if_supported("-Wpedantic")
        // cxx names its generated symbols with '$', which clang warns about.
        .flag_if_supported("-Wno-dollar-in-identifier-extension");
    if let Some(compiler) = cxx_compiler(&build_dir) {
        build.compiler(compiler);
    }
    build.compile("kanariv_core_host");

    println!("cargo:rustc-link-search=native={}", build_dir.display());
    for library in CPP_LIBRARIES {
        println!("cargo:rustc-link-lib=dylib={library}");
    }
    stage_libraries(&build_dir);
    Ok(())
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
         cmake --build {} --target {library}_shared -j 2",
        path.display(),
        build_dir.display()
    )))
}

/// Copies the C++ component DLLs next to the executables cargo links, so
/// `cargo test` starts without editing `PATH`.
fn stage_libraries(build_dir: &Path) {
    // OUT_DIR is target/<profile>/build/<pkg>-<hash>/out.
    let Some(deps) = std::env::var_os("OUT_DIR")
        .map(PathBuf::from)
        .and_then(|out| out.parent()?.parent()?.parent().map(|dir| dir.join("deps")))
    else {
        return;
    };
    if std::fs::create_dir_all(&deps).is_err() {
        return;
    }
    for library in CPP_LIBRARIES {
        let source = build_dir.join(format!("{library}.dll"));
        let destination = deps.join(format!("{library}.dll"));
        if source.exists() && std::fs::copy(&source, &destination).is_err() {
            println!("cargo:warning=could not stage {}", source.display());
        }
    }
}

/// Picks the compiler for the bridge: `$CXX` wins, then whatever the `CMake`
/// tree was configured with, then `cc`'s own default.
///
/// Matching `CMake` matters on Windows. Left alone, `cc` selects `cl.exe` while
/// the archives came from clang, and the two disagree about the active standard
/// when a header is compiled outside the tree that owns it.
fn cxx_compiler(build_dir: &Path) -> Option<String> {
    if let Some(cxx) = std::env::var("CXX").ok().filter(|value| !value.is_empty()) {
        return Some(cxx);
    }
    let cache = std::fs::read_to_string(build_dir.join("CMakeCache.txt")).ok()?;
    for key in ["CMAKE_CXX_COMPILER", "_kanariv_win_clangxx"] {
        let prefix = format!("{key}:FILEPATH=");
        let Some(entry) = cache.lines().find_map(|line| line.strip_prefix(&prefix)) else {
            continue;
        };
        if Path::new(entry).exists() {
            return Some(entry.to_string());
        }
    }
    None
}
