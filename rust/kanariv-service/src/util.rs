//! Small shared text/path helpers for the daemon handlers.

use std::path::Path;

/// `std::filesystem::path::generic_string`: normalizes Windows backslashes to forward slashes.
#[must_use]
pub(crate) fn generic_path(path: &Path) -> String {
    let rendered = path.to_string_lossy();
    if cfg!(windows) {
        rendered.replace('\\', "/")
    } else {
        rendered.into_owned()
    }
}

/// The C++'s in-place separator swap: `/` to `\` on Windows, `\` to `/` elsewhere. `None` when
/// nothing would change.
#[must_use]
pub(crate) fn separators(path: &str) -> Option<String> {
    let (from, to): (&str, &str) = if cfg!(windows) {
        ("/", "\\")
    } else {
        ("\\", "/")
    };
    path.contains(from).then(|| path.replace(from, to))
}

/// `utils::parseId`: digits only -- a leading sign is rejected even though `i64` would take it,
/// because ids and positions are never negative.
#[must_use]
pub(crate) fn parse_id(text: &str) -> Option<i64> {
    if text.is_empty() || !text.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    text.parse::<i64>().ok()
}

/// ASCII space, tab, newline, and carriage return trimming.
#[must_use]
pub(crate) fn trim_ascii(text: &str) -> &str {
    text.trim_matches([' ', '\t', '\n', '\r'])
}
