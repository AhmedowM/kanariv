use std::env;
use std::path::{Path, PathBuf};

fn main() {
    let out_dir = PathBuf::from(env::var("OUT_DIR").expect("OUT_DIR"));
    // Cargo <=1.99: target/{debug,release}/build/<pkg>-<hash>/out
    // Cargo 1.100+: target/{debug,release}/build/<pkg>/<hash>/out
    let profile_dir = out_dir
        .ancestors()
        .find(|p| p.file_name().is_some_and(|n| n == "build"))
        .and_then(|p| p.parent())
        .expect("target profile dir");
    println!("cargo:rustc-link-search=native={}", profile_dir.display());
    println!("cargo:rerun-if-env-changed=KANARIV_CPP_BUILD_DIR");
    let cpp_dir = env::var("KANARIV_CPP_BUILD_DIR")
        .ok()
        .filter(|v| !v.is_empty());
    if let Some(ref cpp_dir) = cpp_dir {
        println!("cargo:rustc-link-search=native={cpp_dir}");
    }

    let target_os = env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    if target_os == "windows" {
        println!("cargo:rustc-link-lib=dylib=kanariv.dll");
    } else {
        println!("cargo:rustc-link-lib=dylib=kanariv");
    }
    match target_os.as_str() {
        "linux" | "freebsd" => {
            if let Some(ref cpp_dir) = cpp_dir {
                for dir in ffmpeg_dirs(Path::new(cpp_dir)) {
                    println!("cargo:rustc-link-arg=-Wl,-rpath-link,{dir}");
                }
            }
            println!("cargo:rustc-link-arg=-Wl,-rpath,$ORIGIN");
            println!("cargo:rustc-link-arg=-Wl,-rpath,$ORIGIN/../lib");
        }
        "macos" => {
            println!("cargo:rustc-link-arg=-Wl,-rpath,@loader_path");
            println!("cargo:rustc-link-arg=-Wl,-rpath,@loader_path/../lib");
        }
        _ => {}
    }
}

fn ffmpeg_dirs(build_dir: &Path) -> Vec<String> {
    let Ok(cache) = std::fs::read_to_string(build_dir.join("CMakeCache.txt")) else {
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
        let Some(parent) = Path::new(path).parent() else {
            continue;
        };
        let text = parent.display().to_string();
        if !dirs.contains(&text) {
            dirs.push(text);
        }
    }
    dirs
}
