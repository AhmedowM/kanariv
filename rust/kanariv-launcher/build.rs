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
        println!("cargo:rustc-link-lib=dylib=kanariv_rs.dll");
    } else {
        println!("cargo:rustc-link-lib=dylib=kanariv_rs");
    }
}
