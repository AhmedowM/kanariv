//! Build provenance, mirroring the C++ `version` subcommand.

use std::io::Write as _;
use std::sync::atomic::{AtomicBool, Ordering};

pub const FULL: &str = env!("KANARIV_VERSION_FULL");
pub const SHORT: &str = env!("KANARIV_SHORT_VERSION");
pub const COMMIT: &str = env!("KANARIV_GIT_HASH");
pub const COMPILER: &str = env!("KANARIV_RUSTC");
pub const TARGET: &str = env!("KANARIV_TARGET");
pub const LIBS: &str = env!("KANARIV_LIBS");

static DYNAMIC_LINKAGE: AtomicBool = AtomicBool::new(false);

#[cfg(debug_assertions)]
const BUILD_TAG: &str = "debug";
#[cfg(not(debug_assertions))]
const BUILD_TAG: &str = "release";

#[used]
static KANARIV_IDENT: &[u8] = concat!(
    "@(#)kanariv ",
    env!("KANARIV_VERSION_FULL"),
    " (",
    env!("KANARIV_GIT_HASH"),
    ") backend=rust compiler=",
    env!("KANARIV_RUSTC"),
    "\0"
)
.as_bytes();

/// Marks this process as running via the dynamically linked `kanariv` shared library.
pub fn set_dynamic_linkage() {
    DYNAMIC_LINKAGE.store(true, Ordering::Release);
}

#[must_use]
pub fn backend_label() -> &'static str {
    "rust"
}

#[must_use]
pub fn linkage_label() -> &'static str {
    if DYNAMIC_LINKAGE.load(Ordering::Acquire) {
        "dynamic"
    } else {
        "static"
    }
}

#[must_use]
pub fn std_label() -> &'static str {
    "2021"
}

#[must_use]
pub fn runtime_label() -> &'static str {
    "rustc-std"
}

#[must_use]
pub fn build_label() -> &'static str {
    BUILD_TAG
}

#[must_use]
pub fn os_label() -> &'static str {
    if cfg!(target_os = "windows") {
        "windows"
    } else if cfg!(target_os = "macos") {
        "macos"
    } else if cfg!(target_os = "linux") {
        "linux"
    } else {
        "unknown"
    }
}

#[must_use]
pub fn arch_label() -> &'static str {
    if cfg!(target_arch = "x86_64") {
        "x86_64"
    } else if cfg!(target_arch = "aarch64") {
        "arm64"
    } else if cfg!(target_arch = "x86") {
        "x86"
    } else {
        "unknown"
    }
}

/// Returns compact JSON describing this build's version, compiler, backend, linkage, and host.
#[must_use]
pub fn build_info_json() -> String {
    serde_json::json!({
        "version": FULL,
        "short": SHORT,
        "commit": COMMIT,
        "compiler": COMPILER,
        "std": std_label(),
        "runtime": runtime_label(),
        "backend": backend_label(),
        "linkage": linkage_label(),
        "build": build_label(),
        "os": os_label(),
        "arch": arch_label(),
        "target": TARGET,
        "libs": LIBS,
    })
    .to_string()
}

pub fn render(as_json: bool) -> i32 {
    render_with_daemon(as_json, None)
}

pub fn render_with_daemon(as_json: bool, daemon_json: Option<&str>) -> i32 {
    let daemon: Option<serde_json::Value> =
        daemon_json.and_then(|raw| serde_json::from_str(raw).ok());
    if as_json {
        let frontend: serde_json::Value =
            serde_json::from_str(&build_info_json()).unwrap_or_default();
        if let Some(d) = daemon {
            println!(
                "{}",
                serde_json::json!({
                    "engine": d,
                    "frontend": frontend,
                })
            );
        } else {
            println!("{frontend}");
        }
        return 0;
    }

    let mut out = std::io::stdout().lock();
    let _ = writeln!(out, "kanariv {FULL}");
    if let Some(ref d) = daemon {
        let get = |k: &str| d.get(k).and_then(serde_json::Value::as_str).unwrap_or("unknown");
        let _ = writeln!(out, "Engine (C++ / kanarivd + kanariv.dll):");
        let _ = writeln!(out, "  version:  {}", get("version"));
        let _ = writeln!(out, "  commit:   {}", get("commit"));
        let _ = writeln!(out, "  compiler: {}", get("compiler"));
        let _ = writeln!(out, "  std:      {}", get("std"));
        let _ = writeln!(out, "  runtime:  {}", get("runtime"));
        let _ = writeln!(out, "  linkage:  {}", get("linkage"));
        let _ = writeln!(out, "  build:    {}", get("build"));
        let _ = writeln!(out, "  platform: {} / {}", get("os"), get("arch"));
        if let Some(libs) = d.get("libs").and_then(serde_json::Value::as_str) {
            if !libs.is_empty() {
                let _ = writeln!(out, "  libs:     {libs}");
            }
        }
        let _ = writeln!(out);
    }
    let _ = writeln!(out, "Frontend (Rust / kanariv-rs CLI & TUI):");
    let _ = writeln!(out, "  short:    {SHORT}");
    let _ = writeln!(out, "  commit:   {COMMIT}");
    let _ = writeln!(out, "  compiler: {COMPILER}");
    let _ = writeln!(out, "  edition:  {}", std_label());
    let _ = writeln!(out, "  linkage:  {}", linkage_label());
    let _ = writeln!(out, "  build:    {}", build_label());
    let _ = writeln!(out, "  target:   {TARGET}");
    if !LIBS.is_empty() {
        let _ = writeln!(out, "  libs:     {LIBS}");
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn build_info_json_contains_backend_and_linkage() {
        let parsed: serde_json::Value =
            serde_json::from_str(&build_info_json()).expect("valid JSON");
        assert_eq!(parsed["backend"], "rust");
        assert!(matches!(
            parsed["linkage"].as_str(),
            Some("static" | "dynamic")
        ));
    }
}
