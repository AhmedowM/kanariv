fn main() {
    println!("cargo:rerun-if-changed=src/wasm_bridge.c");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("emscripten") {
        cc::Build::new()
            .file("src/wasm_bridge.c")
            .compile("kanariv_media_session_wasm");
    }
}
