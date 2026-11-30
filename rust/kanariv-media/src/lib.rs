//! The file-type contract of `src/media`, shared by the CLI and the daemon.
//!
//! `include/kanariv/media/audio_ext.hpp` is one inline predicate that decides which files a
//! scan collects, which paths a glob expands, and which `queue add` argument is treated as a
//! file rather than a query. Both binaries have to answer the same way for one transcript to
//! diff, so the set lives here rather than in either caller. The decode, ring and output side
//! of `src/media` stays in C++ behind `kanariv-core-bridge`; pure EBU R128 album integration
//! lives here so album `ReplayGain` is computed without crossing FFI per block.

#![forbid(unsafe_code)]

pub mod loudness;

/// `kanariv::media::kAudioExtensions`: the decode and tag-write extension set (dotless).
const AUDIO_EXTENSIONS: [&str; 15] = [
    "mp3", "flac", "ogg", "opus", "oga", "wav", "m4a", "mp4", "wma", "asf", "aiff", "aif", "ape",
    "mpc", "wv",
];

/// `kanariv::media::hasAudioExt`: the extension, ASCII-case-insensitively compared against the set.
///
/// Only the extension counts -- a file named `notes.mp3` is an audio path here exactly as it is
/// in C++, and a path with no extension never matches.
#[must_use]
pub fn has_audio_extension(path: &std::path::Path) -> bool {
    path.extension()
        .and_then(|ext| ext.to_str())
        .is_some_and(|ext| {
            AUDIO_EXTENSIONS
                .iter()
                .any(|candidate| ext.eq_ignore_ascii_case(candidate))
        })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::Path;

    #[test]
    fn audio_extensions_are_case_insensitive() {
        assert!(has_audio_extension(Path::new("x.FLAC")));
        assert!(has_audio_extension(Path::new("dir/song.WaV")));
        assert!(!has_audio_extension(Path::new("x.m3u")));
        assert!(!has_audio_extension(Path::new("no_extension")));
        assert!(
            !has_audio_extension(Path::new(".mp3")),
            "a leading-dot file name has no extension"
        );
    }

    #[test]
    fn every_listed_extension_matches_itself() {
        for ext in AUDIO_EXTENSIONS {
            let name = format!("track.{ext}");
            assert!(has_audio_extension(Path::new(&name)), "{name} is audio");
        }
    }
}
