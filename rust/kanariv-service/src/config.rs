//! `src/config/raw.cpp`: the daemon's view of `config.json`.
//!
//! The rules that matter for reply parity are the stringification ones -- a JSON
//! string comes back bare, `null` comes back as the text `null`, and anything
//! else comes back as its compact dump -- and the write rule, which tries to parse
//! the value as JSON first and only falls back to storing a string. `config set`
//! also rewrites the file with `dump(2)`, so a Rust write has to be
//! indistinguishable from a C++ one on disk.

use std::fs;
use std::io::ErrorKind;
use std::path::Path;

use serde_json::Value;

use kanariv_ipc::{StatusCode, WireError};

/// `configGetRaw`.
///
/// # Errors
/// `NotFound` for a missing file or key, `Corrupt` for a file that is not a JSON
/// object, `Io` for a read failure.
pub fn get(path: &Path, key: &str) -> Result<String, WireError> {
    let content = read(path)?;
    let Some(object) = parse_object(&content)? else {
        return Err(WireError::new(
            StatusCode::NotFound,
            format!("key not found: {key}"),
        ));
    };
    let value = object
        .get(key)
        .ok_or_else(|| WireError::new(StatusCode::NotFound, format!("key not found: {key}")))?;
    Ok(stringify(value))
}

/// `configListRaw`: keys in file order, skipping the empty key and the `type`
/// discriminator the config writer never uses but old files may hold.
///
/// # Errors
/// As [`get`], except that a missing or unparseable file lists nothing.
pub fn list(path: &Path) -> Result<Vec<(String, String)>, WireError> {
    // A file that is simply absent lists nothing; one that exists but cannot be
    // read is an error, as in `configListRaw`.
    let content = match read_or_missing(path) {
        Ok(content) => content,
        Err(err) if err.code == StatusCode::NotFound => return Ok(Vec::new()),
        Err(err) => return Err(err),
    };
    if content.is_empty() {
        return Ok(Vec::new());
    }
    let Ok(parsed) = serde_json::from_str::<Value>(&content) else {
        return Ok(Vec::new());
    };
    let Some(object) = parsed.as_object() else {
        return Ok(Vec::new());
    };
    Ok(object
        .iter()
        .filter(|(key, _)| !key.is_empty() && *key != "type")
        .map(|(key, value)| (key.clone(), stringify(value)))
        .collect())
}

/// `configSetRaw`: store the value as JSON when it parses, else as a string, and
/// rewrite the file with the C++'s two-space indent.
///
/// # Errors
/// `Io` when the file cannot be written.
pub fn set(path: &Path, key: &str, value: &str) -> Result<(), WireError> {
    // A file that will not parse is replaced rather than merged, as the C++ does:
    // a corrupt config is rewritten from the single key instead of preserved.
    let mut root = read_or_missing(path)
        .ok()
        .filter(|content| !content.is_empty())
        .and_then(|content| serde_json::from_str::<Value>(&content).ok())
        .and_then(|parsed| match parsed {
            Value::Object(map) => Some(map),
            _ => None,
        })
        .unwrap_or_default();

    let stored = if value.is_empty() {
        Value::String(String::new())
    } else {
        serde_json::from_str::<Value>(value).unwrap_or_else(|_| Value::String(value.to_string()))
    };
    root.insert(key.to_string(), stored);
    write(path, &Value::Object(root))
}

/// `configDeleteRaw`: drop one key and rewrite the file, so the remaining keys keep the order
/// they had.
///
/// # Errors
/// `InvalidArg` for an empty key, `NotFound` for a missing file or key, `Corrupt` for a file that
/// is not a JSON object, `Io` for a read or write failure.
pub fn delete(path: &Path, key: &str) -> Result<(), WireError> {
    if key.is_empty() {
        return Err(WireError::new(StatusCode::InvalidArg, "empty key"));
    }
    let content = read(path)?;
    if content.is_empty() {
        return Err(missing_key(key));
    }
    let Some(Value::Object(object)) = parse_object(&content)? else {
        return Err(missing_key(key));
    };
    if !object.contains_key(key) {
        return Err(missing_key(key));
    }
    // nlohmann's `erase` leaves the other keys where they were, so rebuild without it rather
    // than reach for `Map::remove`.
    let kept = object
        .iter()
        .filter(|(held, _)| held.as_str() != key)
        .map(|(held, value)| (held.clone(), value.clone()))
        .collect::<serde_json::Map<String, Value>>();
    write(path, &Value::Object(kept))
}

/// `configResetAllRaw`: the file is removed rather than emptied, and its absence is success --
/// the next read falls back to the compiled defaults, which an empty file would not.
///
/// # Errors
/// `Io` when an existing file cannot be removed.
pub fn reset_all(path: &Path) -> Result<(), WireError> {
    match fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(err) if err.kind() == ErrorKind::NotFound => Ok(()),
        Err(err) => Err(WireError::new(StatusCode::Io, err.to_string())),
    }
}

fn missing_key(key: &str) -> WireError {
    WireError::new(StatusCode::NotFound, format!("key not found: {key}"))
}

/// `configSetRaw`'s and `configDeleteRaw`'s shared write: parent directories first, then an
/// atomic write via `.tmp` + rename (with copy fallback on filesystems that refuse overwrite).
fn write(path: &Path, root: &Value) -> Result<(), WireError> {
    if let Some(parent) = path
        .parent()
        .filter(|parent| !parent.as_os_str().is_empty())
    {
        let _ = fs::create_dir_all(parent);
    }
    // `dump(2)`, and no trailing newline: the C++ streams the dump and stops.
    let rendered = serde_json::to_string_pretty(root).unwrap_or_else(|_| "{}".to_string());
    let mut tmp_name = path.as_os_str().to_os_string();
    tmp_name.push(".tmp");
    let tmp = std::path::PathBuf::from(tmp_name);
    if let Err(err) = fs::write(&tmp, rendered.as_bytes()) {
        let _ = fs::remove_file(&tmp);
        return Err(WireError::new(
            StatusCode::Io,
            format!("cannot write config: {err}"),
        ));
    }
    if let Err(rename_err) = fs::rename(&tmp, path) {
        let copied = fs::copy(&tmp, path).is_ok();
        let _ = fs::remove_file(&tmp);
        if !copied {
            return Err(WireError::new(
                StatusCode::Io,
                format!("cannot write config: {rename_err}"),
            ));
        }
    }
    Ok(())
}

fn read(path: &Path) -> Result<String, WireError> {
    read_or_missing(path)
}

fn read_or_missing(path: &Path) -> Result<String, WireError> {
    match fs::read_to_string(path) {
        Ok(content) => Ok(content),
        Err(err) if err.kind() == ErrorKind::NotFound => {
            Err(WireError::new(StatusCode::NotFound, "config not found"))
        }
        Err(err) => Err(WireError::io(err.to_string())),
    }
}

/// `Json::parse` plus the `isObject` gate; an empty file has nothing to look up,
/// so it is reported as `None` rather than as a parse failure.
fn parse_object(content: &str) -> Result<Option<Value>, WireError> {
    if content.is_empty() {
        return Ok(None);
    }
    let parsed: Value =
        serde_json::from_str(content).map_err(|err| WireError::corrupt(err.to_string()))?;
    if !parsed.is_object() {
        return Err(WireError::corrupt("config is not an object"));
    }
    Ok(Some(parsed))
}

/// `parseLogLevelValue`: the five names, or a single digit 0-4. Garbage is
/// rejected rather than coerced, which is what separates this from
/// `clampLogLevel` that the *reader* uses for an already-stored number.
#[must_use]
pub fn log_level_value(text: &str) -> Option<i32> {
    match text {
        "trace" => Some(0),
        "debug" => Some(1),
        "info" => Some(2),
        "warn" => Some(3),
        "error" => Some(4),
        other if other.len() == 1 => other
            .bytes()
            .next()
            .filter(|byte| (b'0'..=b'4').contains(byte))
            .map(|byte| i32::from(byte - b'0')),
        _ => None,
    }
}

/// `isString() ? get<string>() : isNull() ? "null" : dump()`.
fn stringify(value: &Value) -> String {
    match value {
        Value::String(text) => text.clone(),
        Value::Null => "null".to_string(),
        other => serde_json::to_string(other).unwrap_or_default(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    fn temp(name: &str) -> PathBuf {
        let path = std::env::temp_dir().join(format!(
            "kanariv-service-config-{}-{name}.json",
            std::process::id()
        ));
        let _ = fs::remove_file(&path);
        path
    }

    #[test]
    fn a_missing_file_is_not_found_but_a_missing_key_names_the_key() {
        let path = temp("missing");
        let err = get(&path, "volume").expect_err("absent");
        assert_eq!(err.code, StatusCode::NotFound);
        assert_eq!(err.message, "config not found");

        fs::write(&path, r#"{"theme":"dark"}"#).expect("write");
        let err = get(&path, "volume").expect_err("absent key");
        assert_eq!(err.message, "key not found: volume");
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn values_stringify_the_way_the_cli_prints_them() {
        let path = temp("shapes");
        fs::write(
            &path,
            r#"{"theme":"dark","volume":0.8,"muted":false,"nothing":null,"nested":{"a":[1,2]}}"#,
        )
        .expect("write");
        assert_eq!(get(&path, "theme").expect("string"), "dark");
        assert_eq!(get(&path, "volume").expect("number"), "0.8");
        assert_eq!(get(&path, "muted").expect("bool"), "false");
        assert_eq!(get(&path, "nothing").expect("null"), "null");
        assert_eq!(get(&path, "nested").expect("object"), r#"{"a":[1,2]}"#);

        let listed = list(&path).expect("list");
        let keys: Vec<&str> = listed.iter().map(|(key, _)| key.as_str()).collect();
        assert_eq!(
            keys,
            vec!["theme", "volume", "muted", "nothing", "nested"],
            "file order, not sorted"
        );
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn a_non_object_is_corrupt_on_read_and_ignored_on_write() {
        let path = temp("array");
        fs::write(&path, "[1,2,3]").expect("write");
        assert_eq!(
            get(&path, "volume").expect_err("array").code,
            StatusCode::Corrupt
        );
        assert_eq!(list(&path).expect("list"), Vec::<(String, String)>::new());

        set(&path, "theme", "\"dark\"").expect("set");
        let rewritten = fs::read_to_string(&path).expect("read");
        assert_eq!(
            rewritten,
            "{
  \"theme\": \"dark\"
}",
            "the array is replaced, not merged"
        );
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn a_set_keeps_json_when_it_parses_and_a_string_when_it_does_not() {
        let path = temp("set");
        set(&path, "volume", "0.8").expect("number");
        set(&path, "theme", "dark").expect("bare word");
        set(&path, "muted", "true").expect("bool");
        set(&path, "empty", "").expect("empty value");
        let text = fs::read_to_string(&path).expect("read");
        // `dump(2)`: two-space indent, no trailing newline.
        assert_eq!(
            text,
            "{\n  \"volume\": 0.8,\n  \"theme\": \"dark\",\n  \"muted\": true,\n  \"empty\": \"\"\n}"
        );
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn listing_a_missing_file_is_empty() {
        assert_eq!(
            list(Path::new("Z:/definitely-absent/kanariv.json")).expect("list"),
            Vec::<(String, String)>::new()
        );
    }
}
