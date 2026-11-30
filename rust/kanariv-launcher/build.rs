use std::env;
use std::path::PathBuf;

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
    if let Ok(cpp_dir) = env::var("KANARIV_CPP_BUILD_DIR") {
        if !cpp_dir.is_empty() {
            println!("cargo:rustc-link-search=native={cpp_dir}");
        }
    }

    let target_os = env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    if target_os == "windows" {
        println!("cargo:rustc-link-lib=dylib=kanariv.dll");
    } else {
        println!("cargo:rustc-link-lib=dylib=kanariv");
    }
    match target_os.as_str() {
        "linux" | "freebsd" => {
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
