use std::env;
use std::path::PathBuf;

fn main() {
    let out_dir = PathBuf::from(env::var("OUT_DIR").expect("OUT_DIR"));
    // OUT_DIR is target/{debug,release}/build/<pkg>/out -> go up 3 levels to target/{debug,release}.
    let profile_dir = out_dir
        .parent()
        .and_then(|p| p.parent())
        .and_then(|p| p.parent())
        .expect("target profile dir");
    println!("cargo:rustc-link-search=native={}", profile_dir.display());
    if cfg!(windows) {
        println!("cargo:rustc-link-lib=dylib=kanariv.dll");
    } else {
        println!("cargo:rustc-link-lib=dylib=kanariv");
    }
    if cfg!(target_os = "linux") {
        println!("cargo:rustc-link-arg=-Wl,-rpath,$ORIGIN");
        println!("cargo:rustc-link-arg=-Wl,-rpath,$ORIGIN/../lib");
    } else if cfg!(target_os = "macos") {
        println!("cargo:rustc-link-arg=-Wl,-rpath,@loader_path");
        println!("cargo:rustc-link-arg=-Wl,-rpath,@loader_path/../lib");
    }
}
