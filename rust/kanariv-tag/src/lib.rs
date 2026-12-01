//! The tag writes, in Rust.
//!
//! Phase E's swap: the file half of `tag edit`/`tag batch` was C++ `TagLib`, and this crate
//! replaces it with `lofty`. The daemon's handler order stays the ported one -- merge the field
//! into the row, gate on the format, release a playing track, write, re-measure, persist -- because
//! that order is a durability contract, not a `TagLib` detail: the file is written before the row,
//! so a failed write leaves the database agreeing with the bytes on disk.
//!
//! The field mapping is the C++ writer's, deliberately. [`Fields`] is a whole row's writable
//! subset and [`write()`] rewrites all of it, exactly as `writeFileTags` does, so an empty string
//! or a non-positive number *removes* the item rather than writing `"0"` -- which is what makes a
//! cleared field re-read as empty. The per-container keys are `lofty`'s own universal
//! [`ItemKey`]s, which resolve to the same frames the C++ names explicitly: `TPE2`/`TPOS` for
//! `ID3v2`, `ALBUMARTIST`/`DISCNUMBER` for Xiph, `Album Artist`/`Disc` for APE, `aART`/`disk` for
//! MP4. ASF is the exception: the C++ writes `WM/AlbumArtist`/`WM/PartOfSet` there and `lofty`
//! cannot open the container at all, so those two extensions are refused — see [`WRITABLE`].
//!
//! Two things stay in C++ and are not this crate's business: the re-registration after a write
//! (the fingerprint and the `FFmpeg` probe are the audio side) and the release/reopen of a
//! playing track (the engine holds the file). Both are bridge calls the daemon makes.
//!
//! A WAV and an AIFF carry two tag chunks each, and the C++ writer treats them as one union, so
//! [`write()`] edits both rather than the one `lofty` happens to list first. That is not tidiness:
//! the product's reader merges the chunks with `ID3v2` winning, so a single-chunk write leaves a
//! stale title in the chunk it skipped and loses album artist and disc outright, which `RIFF INFO`
//! has no key for. `write_targets` is that rule.
//!
//! Known, accepted divergence from `TagLib`: padding. `TagLib` rewrites an `ID3v2` frame with a
//! 4 KiB padding guess and `lofty` sizes what it writes, so a rewritten file's length differs by
//! a few KiB either way. Fields are what parity compares; the byte size is reported by the gate
//! and lands in the row through the re-measurement, so both binaries stay self-consistent.

use std::path::Path;

use lofty::config::WriteOptions;
use lofty::file::{AudioFile, FileType, TaggedFileExt};
use lofty::picture::PictureType;
use lofty::probe::Probe;
use lofty::tag::{Accessor, ItemKey, Tag, TagType};

/// The extensions this writer accepts, lowercased and without the dot.
///
/// No `.tta`: the C++ comment is a behaviour note, not a `TagLib` limitation -- a `TrueAudio` file's
/// APE tag is preferred by `FFmpeg` but not exposed by the writer, so a write would be invisible to
/// our own reader. That argument holds for `lofty` too, so the exclusion carries over.
///
/// **Coverage gap against the C++:** `.wma` and `.asf` are gone. `TagLib` writes them through its
/// ASF tag (`WM/AlbumArtist`, `WM/PartOfSet`); `lofty` 0.22 has no ASF file type at all, so there
/// is nothing to map the fields onto. Refusing them is the honest answer -- silently skipping the
/// album artist and disc on a `.wma` would be a field-drift the gate is supposed to catch. §15.6
/// asks for exactly this list of gaps, documented rather than hidden.
pub const WRITABLE: [&str; 13] = [
    "mp3", "flac", "m4a", "mp4", "ogg", "oga", "opus", "wav", "aiff", "aif", "ape", "mpc", "wv",
];

/// Why a write did not happen, with the status code the daemon should answer with.
#[derive(Debug, thiserror::Error)]
pub enum Error {
    /// A container this writer refuses. The daemon's text names the extension or the whole path.
    #[error("{0}")]
    Unsupported(String),
    /// The file could not be parsed as audio with a writable tag (`Io` on the wire).
    #[error("{0}")]
    Unreadable(String),
    /// The tag was built but the file could not be rewritten (`Io` on the wire).
    #[error("{0}")]
    SaveFailed(String),
}

impl Error {
    /// The message the daemon puts on the wire.
    #[must_use]
    pub fn message(&self) -> String {
        self.to_string()
    }
}

/// The eight fields a tag write carries, as `writeFileTags` receives them.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Fields<'a> {
    /// Track title (`""` clears the tag item).
    pub title: &'a str,
    /// Track artist (`""` clears the tag item).
    pub artist: &'a str,
    /// Album title (`""` clears the tag item).
    pub album: &'a str,
    /// Album artist (`""` clears the tag item).
    pub album_artist: &'a str,
    /// Genre name (`""` clears the tag item).
    pub genre: &'a str,
    /// Release year (`<= 0` clears the tag item).
    pub year: i32,
    /// Track number (`<= 0` clears the tag item).
    pub track: i32,
    /// Disc number (`<= 0` clears the tag item).
    pub disc: i32,
}

/// The same, owned, as a read returns it.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ReadFields {
    /// Track title, or empty if unset.
    pub title: String,
    /// Track artist, or empty if unset.
    pub artist: String,
    /// Album title, or empty if unset.
    pub album: String,
    /// Album artist, or empty if unset.
    pub album_artist: String,
    /// Genre name, or empty if unset.
    pub genre: String,
    /// Release year, or `0` if unset.
    pub year: i32,
    /// Track number, or `0` if unset.
    pub track: i32,
    /// Disc number, or `0` if unset.
    pub disc: i32,
}

/// Embedded front cover art extracted from an audio file.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CoverArt {
    /// Raw encoded image bytes (JPEG, PNG, etc.).
    pub data: Vec<u8>,
    /// MIME type of the image payload (for example `"image/jpeg"`).
    pub mime: String,
}

/// `std::filesystem::path::extension`, lowercased, without the dot; empty when there is none.
#[must_use]
pub fn extension_of(path: &Path) -> String {
    path.extension()
        .map(|ext| ext.to_string_lossy().to_lowercase())
        .unwrap_or_default()
}

/// Whether this writer will touch `path`, which is the C++ gate's list and case rule.
#[must_use]
pub fn can_write(path: &Path) -> bool {
    WRITABLE.contains(&extension_of(path).as_str())
}

/// Write every field in `fields` into `path`'s tag, in place.
///
/// A field that is empty, or a number that is not positive, removes its item -- the C++ writer's
/// behaviour, and the reason a cleared `tag edit title ""` reads back as empty rather than `"0"`.
///
/// # Errors
///
/// [`Error::Unsupported`] for a format outside [`WRITABLE`], [`Error::Unreadable`] when the file
/// is not audio `lofty` can parse, and [`Error::SaveFailed`] when the tag was built but the file
/// could not be rewritten.
pub fn write(path: &Path, fields: &Fields<'_>) -> Result<(), Error> {
    if !can_write(path) {
        // The daemon prints its own text here (the single form names the extension, the batch the
        // whole path), so this message only has to say which format was refused.
        return Err(Error::Unsupported(extension_with_dot(path)));
    }
    let mut tagged = Probe::open(path)
        .map_err(|err| Error::Unreadable(err.to_string()))?
        .read()
        .map_err(|err| Error::Unreadable(err.to_string()))?;

    for kind in write_targets(&mut tagged) {
        let Some(tag) = tagged.tag_mut(kind) else {
            continue;
        };
        // The six common fields go through `lofty`'s `Accessor`, which is the same shape as the C++
        // writer's generic `TagLib::Tag` setters -- and it is what puts the year in the right place,
        // because a year is a `TDRC` timestamp in ID3v2.4, `DATE` in Xiph, `Year` in APE and `©day`
        // in MP4 rather than one key everywhere. Album artist has no accessor, so it is the one item
        // mapped by key; `lofty` resolves it to `TPE2`/`ALBUMARTIST`/`Album Artist`/`aART`.
        set_text(tag, fields.title, Setter::Title);
        set_text(tag, fields.artist, Setter::Artist);
        set_text(tag, fields.album, Setter::Album);
        set_text(tag, fields.genre, Setter::Genre);
        set_number(tag, fields.year, Setter::Year);
        set_number(tag, fields.track, Setter::Track);
        set_number(tag, fields.disc, Setter::Disc);
        if fields.album_artist.is_empty() {
            tag.remove_key(&ItemKey::AlbumArtist);
        } else {
            tag.insert_text(ItemKey::AlbumArtist, fields.album_artist.to_string());
        }
    }

    tagged
        .save_to_path(path, WriteOptions::default())
        .map_err(|err| Error::SaveFailed(err.to_string()))
}

/// Read the same eight fields back, so a caller can verify a write without a second writer.
///
/// # Errors
///
/// [`Error::Unreadable`] when the file is not audio `lofty` can parse. A file with audio but no
/// tag reads as all-empty, which is the same answer the C++ re-read gives.
///
/// The container's primary tag answers, not whichever chunk `lofty` happens to list first, so a
/// read reports what [`write()`] would have written.
pub fn read(path: &Path) -> Result<ReadFields, Error> {
    let tagged = Probe::open(path)
        .map_err(|err| Error::Unreadable(err.to_string()))?
        .read()
        .map_err(|err| Error::Unreadable(err.to_string()))?;
    let kind = chosen_kind(&tagged);
    let Some(tag) = tagged.tag(kind).or_else(|| tagged.first_tag()) else {
        return Ok(ReadFields::default());
    };
    Ok(ReadFields {
        title: tag.title().map(String::from).unwrap_or_default(),
        artist: tag.artist().map(String::from).unwrap_or_default(),
        album: tag.album().map(String::from).unwrap_or_default(),
        album_artist: tag
            .get_string(&ItemKey::AlbumArtist)
            .unwrap_or_default()
            .to_string(),
        genre: tag.genre().map(String::from).unwrap_or_default(),
        year: unsigned(tag.year()),
        track: unsigned(tag.track()),
        disc: unsigned(tag.disk()),
    })
}

/// Extracts the first `CoverFront` picture from `path`'s tags (preferring the container's
/// primary tag, then falling back to any other tag on the file).
#[must_use]
pub fn read_cover(path: &Path) -> Option<CoverArt> {
    let tagged = Probe::open(path).ok()?.read().ok()?;
    let kind = chosen_kind(&tagged);
    let ordered = tagged
        .tag(kind)
        .into_iter()
        .chain(tagged.tags().iter().filter(|tag| tag.tag_type() != kind));
    for tag in ordered {
        for pic in tag.pictures() {
            if pic.pic_type() == PictureType::CoverFront && !pic.data().is_empty() {
                let fallback = if tag.tag_type() == TagType::VorbisComments {
                    "image/png"
                } else {
                    "image/jpeg"
                };
                let mime = pic
                    .mime_type()
                    .map(lofty::picture::MimeType::as_str)
                    .filter(|text| !text.is_empty())
                    .unwrap_or(fallback)
                    .to_string();
                return Some(CoverArt {
                    data: pic.data().to_vec(),
                    mime,
                });
            }
        }
    }
    None
}

fn unsigned(value: Option<u32>) -> i32 {
    value
        .and_then(|number| i32::try_from(number).ok())
        .unwrap_or(0)
}

/// The tag type the container's own writer materialises, which is where the C++ puts the fields.
///
/// `TagLib`'s `FileRef::tag()` resolves the container's native tag, and the C++ then asks the
/// *file* for the typed extras (`ID3v2Tag(true)`, `xiphComment(true)`, `APETag(true)`), which
/// creates it when absent. Matching that means an untagged file still gains its native tag here --
/// an MP4 gets `ilst`, an APE file gets an APE tag, and so on. [`write_targets`] adds the second
/// chunk a WAV or AIFF carries alongside it.
fn chosen_kind(tagged: &lofty::file::TaggedFile) -> TagType {
    match tagged.file_type() {
        FileType::Mpeg | FileType::Aiff | FileType::Wav | FileType::Aac => TagType::Id3v2,
        FileType::Flac | FileType::Vorbis | FileType::Opus | FileType::Speex => {
            TagType::VorbisComments
        }
        FileType::Mp4 => TagType::Mp4Ilst,
        FileType::Ape | FileType::Mpc | FileType::WavPack => TagType::Ape,
        // A file `lofty` opened but does not name above still has a primary tag type, and that is
        // the only tag its reader will find later.
        _ => tagged.primary_tag_type(),
    }
}

/// The tags a write must edit, in the order the container keeps them.
///
/// `TagLib`'s `FileRef::tag()` for WAV and AIFF is a *union* over the container's two tags and its
/// `save()` writes both, so a field set once is present in each chunk and a cleared field disappears
/// from each. `lofty` has one tag per [`TagType`], so the union is reproduced by editing both -- and
/// the gap a single-target write leaves is not cosmetic: the product's reader merges the chunks with
/// `ID3v2` taking priority, so a title removed only from `RIFF INFO` still reads back from the stale
/// `ID3v2`, and album artist or disc, which `RIFF INFO` has no key for, is lost outright.
///
/// A secondary tag is edited only when the file already carries one; an absent chunk has nothing to
/// clear, and creating one would move bytes for no field.
fn write_targets(tagged: &mut lofty::file::TaggedFile) -> Vec<TagType> {
    let primary = chosen_kind(tagged);
    if tagged.tag(primary).is_none() {
        let _ = tagged.insert_tag(Tag::new(primary));
    }
    let mut kinds = Vec::new();
    if tagged.tag(primary).is_some() {
        kinds.push(primary);
    }
    let secondary = match tagged.file_type() {
        FileType::Wav => TagType::RiffInfo,
        FileType::Aiff => TagType::AiffText,
        _ => {
            return kinds;
        }
    };
    if tagged.tag(secondary).is_some() && !kinds.contains(&secondary) {
        kinds.push(secondary);
    }
    if kinds.is_empty() {
        // A container that took `primary` anyway: its own primary type is the one its reader finds.
        let fallback = tagged.primary_tag_type();
        if tagged.tag(fallback).is_none() {
            let _ = tagged.insert_tag(Tag::new(fallback));
        }
        if tagged.tag(fallback).is_some() {
            kinds.push(fallback);
        }
    }
    kinds
}

/// Which common field a write is addressing, so one pair of helpers covers the six the
/// `Accessor` trait names.
#[derive(Debug, Clone, Copy)]
enum Setter {
    Title,
    Artist,
    Album,
    Genre,
    Year,
    Track,
    Disc,
}

fn set_text(tag: &mut Tag, value: &str, which: Setter) {
    if value.is_empty() {
        return remove_text(tag, which);
    }
    match which {
        Setter::Title => tag.set_title(value.to_string()),
        Setter::Artist => tag.set_artist(value.to_string()),
        Setter::Album => tag.set_album(value.to_string()),
        Setter::Genre => tag.set_genre(value.to_string()),
        Setter::Year | Setter::Track | Setter::Disc => unreachable!("numbers use set_number"),
    }
}

/// An empty or non-positive number removes its item, as `writeFileTags` does: `setYear(0)` in
/// `TagLib` drops the frame, so a cleared `tag edit year ""` reads back empty rather than `"0"`.
fn set_number(tag: &mut Tag, value: i32, which: Setter) {
    let Ok(positive) = u32::try_from(value) else {
        return remove_text(tag, which);
    };
    if positive == 0 {
        return remove_text(tag, which);
    }
    match which {
        Setter::Year => tag.set_year(positive),
        Setter::Track => tag.set_track(positive),
        Setter::Disc => tag.set_disk(positive),
        Setter::Title | Setter::Artist | Setter::Album | Setter::Genre => {
            unreachable!("text uses set_text")
        }
    }
}

fn remove_text(tag: &mut Tag, which: Setter) {
    match which {
        Setter::Title => tag.remove_title(),
        Setter::Artist => tag.remove_artist(),
        Setter::Album => tag.remove_album(),
        Setter::Genre => tag.remove_genre(),
        Setter::Year => tag.remove_year(),
        Setter::Track => tag.remove_track(),
        Setter::Disc => tag.remove_disk(),
    }
}

fn extension_with_dot(path: &Path) -> String {
    let ext = extension_of(path);
    if ext.is_empty() {
        String::new()
    } else {
        format!(".{ext}")
    }
}

#[cfg(test)]
mod tests {
    use super::{can_write, extension_of, Error, Fields};
    use lofty::tag::ItemKey;
    use std::path::Path;

    #[test]
    fn the_writable_set_is_the_cpp_one_minus_asf() {
        for extension in ["mp3", "flac", "m4a", "mp4", "ogg", "oga", "opus", "wav"] {
            assert!(
                can_write(Path::new(&format!("track.{extension}"))),
                "{extension} must be writable"
            );
        }
        for extension in ["aiff", "aif", "ape", "mpc", "wv"] {
            assert!(can_write(Path::new(&format!("track.{extension}"))));
        }
        // The C++ excludes .tta on purpose, and so do we; the reason is on `WRITABLE`.
        assert!(!can_write(Path::new("track.tta")));
        assert!(!can_write(Path::new("track TAK")));
        assert!(!can_write(Path::new("track.txt")));
        assert!(!can_write(Path::new("no_extension")));
        // The one gap against the C++ list: lofty 0.22 has no ASF file type, so .wma/.asf have
        // no album-artist or disc key to write. Refusing the file is the honest answer, and the
        // gate reports it as the divergence §15.6 asks to document.
        assert!(!can_write(Path::new("track.wma")));
        assert!(!can_write(Path::new("track.asf")));
    }

    #[test]
    fn a_refused_format_names_the_extension_and_leaves_the_file_alone() {
        let dir = std::env::temp_dir();
        let path = dir.join("kanariv-tag-refused.txt");
        let body = b"not audio at all";
        std::fs::write(&path, body).expect("write fixture");
        let error = super::write(&path, &Fields::default())
            .expect_err("a text file is not a format this writer takes");
        assert!(matches!(error, Error::Unsupported(_)), "got {error:?}");
        assert_eq!(error.message(), ".txt");
        assert_eq!(
            std::fs::read(&path).expect("reread"),
            body,
            "bytes untouched"
        );
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn an_extension_is_what_the_cpp_considers_one() {
        assert_eq!(extension_of(Path::new(r"C:/music/a.FLAC")), "flac");
        assert_eq!(extension_of(Path::new("a.tar.gz")), "gz");
        assert_eq!(
            extension_of(Path::new(".hidden")),
            "",
            "a leading dot is the name"
        );
        assert_eq!(extension_of(Path::new("a.")), "");
        assert_eq!(extension_of(Path::new("noext")), "");
    }

    /// A real file, written by `lofty`, read back by `lofty`: the mapping is only proven when the
    /// bytes on disk carry the fields, not when the in-memory tag does.
    #[test]
    fn a_write_round_trips_and_a_clear_removes() {
        let dir = std::env::temp_dir().join(format!("kanariv-tag-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("temp dir");
        let path = dir.join("tone.wav");
        write_wav(&path);

        super::write(
            &path,
            &Fields {
                title: "Alpha",
                artist: "Zed",
                album: "Discarded",
                album_artist: "Both",
                genre: "Rock",
                year: 1975,
                track: 3,
                disc: 2,
            },
        )
        .expect("write");
        let back = super::read(&path).expect("read");
        assert_eq!(back.title, "Alpha");
        assert_eq!(back.artist, "Zed");
        assert_eq!(back.album, "Discarded");
        assert_eq!(
            back.album_artist, "Both",
            "TPE2 is the same key the C++ writes"
        );
        assert_eq!(back.genre, "Rock");
        assert_eq!(back.year, 1975);
        assert_eq!(back.track, 3);
        assert_eq!(back.disc, 2, "TPOS is the same key the C++ writes");

        // The C++ removes rather than writes "0"/"", so a cleared field re-reads empty.
        super::write(
            &path,
            &Fields {
                title: "Alpha",
                artist: "Zed",
                ..Fields::default()
            },
        )
        .expect("clearing write");
        let cleared = super::read(&path).expect("reread");
        assert_eq!(cleared.title, "Alpha");
        assert_eq!(cleared.album_artist, "");
        assert_eq!(cleared.disc, 0);
        assert_eq!(cleared.year, 0);
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// One second of silence at 8 kHz mono: enough for a container to be recognized as audio.
    fn write_wav(path: &Path) {
        let rate = 8000_u32;
        let body = vec![0_u8; (rate as usize) * 2];
        let mut header = vec![0_u8; 44];
        header[0..4].copy_from_slice(b"RIFF");
        header[4..8].copy_from_slice(&(36 + body.len() as u32).to_le_bytes());
        header[8..12].copy_from_slice(b"WAVE");
        header[12..16].copy_from_slice(b"fmt ");
        header[16..20].copy_from_slice(&16_u32.to_le_bytes());
        header[20..22].copy_from_slice(&1_u16.to_le_bytes());
        header[22..24].copy_from_slice(&1_u16.to_le_bytes());
        header[24..28].copy_from_slice(&rate.to_le_bytes());
        header[28..32].copy_from_slice(&(rate * 2).to_le_bytes());
        header[32..34].copy_from_slice(&2_u16.to_le_bytes());
        header[34..36].copy_from_slice(&16_u16.to_le_bytes());
        header[36..40].copy_from_slice(b"data");
        header[40..44].copy_from_slice(&(body.len() as u32).to_le_bytes());
        std::fs::write(path, [header, body].concat()).expect("write fixture");
    }

    /// Appends chunks to a fixture and fixes the `RIFF` length, which is how a tagged WAV looks.
    fn append_chunks(path: &Path, chunks: &[u8]) {
        let mut bytes = std::fs::read(path).expect("fixture");
        bytes.extend_from_slice(chunks);
        let total = (bytes.len() - 8) as u32;
        bytes[4..8].copy_from_slice(&total.to_le_bytes());
        std::fs::write(path, bytes).expect("fixture");
    }

    /// An `ID3v2.4` tag carrying one `TIT2`, wrapped in the `ID3 ` chunk a WAV uses for it -- the
    /// fourcc with its trailing space is what both `TagLib` and `lofty` look for, and a bare `ID3`
    /// inside the RIFF tree is nothing at all.
    fn id3v2_with_title(title: &str) -> Vec<u8> {
        let payload = title.len() + 1; // one leading encoding byte
        let mut frame = Vec::new();
        frame.extend_from_slice(b"TIT2");
        frame.extend_from_slice(&(payload as u32).to_le_bytes());
        frame.extend_from_slice(&[0, 0]);
        frame.push(0x03);
        frame.extend_from_slice(title.as_bytes());

        let size = frame.len() as u32;
        let mut body = Vec::new();
        body.extend_from_slice(b"ID3");
        body.extend_from_slice(&[4, 0, 0]);
        // The header size is the one field in the format that is sync-safe, and a parser that
        // does not check it is not reading ID3v2.4.
        body.extend_from_slice(&[
            u8::try_from(size >> 21).expect("size"),
            u8::try_from((size >> 14) & 0x7f).expect("size"),
            u8::try_from((size >> 7) & 0x7f).expect("size"),
            u8::try_from(size & 0x7f).expect("size"),
        ]);
        body.extend_from_slice(&frame);

        let mut chunk = Vec::new();
        chunk.extend_from_slice(b"ID3 ");
        chunk.extend_from_slice(&(body.len() as u32).to_le_bytes());
        chunk.extend_from_slice(&body);
        chunk
    }

    /// A `LIST INFO` chunk carrying one `INAM`, the second chunk the same WAV tag write produces.
    fn riff_info_with_title(title: &str) -> Vec<u8> {
        let payload = title.len() + 1; // NUL terminated, as RIFF strings are
        let mut body = Vec::new();
        body.extend_from_slice(b"INFO");
        body.extend_from_slice(b"INAM");
        body.extend_from_slice(&(payload as u32).to_le_bytes());
        body.extend_from_slice(title.as_bytes());
        body.push(0);
        if payload % 2 == 1 {
            body.push(0);
        }

        let mut chunk = Vec::new();
        chunk.extend_from_slice(b"LIST");
        chunk.extend_from_slice(&(body.len() as u32).to_le_bytes());
        chunk.extend_from_slice(&body);
        chunk
    }

    /// The union rule, on the file shape `TagLib` leaves behind. A WAV carries two tag chunks and
    /// the product's reader merges them with `ID3v2` first, so a writer that edits one of them
    /// diverges in two ways at once: the other chunk's stale title keeps winning, and album artist
    /// or disc -- which `RIFF INFO` has no key for -- disappears from the file the C++ can read.
    #[test]
    fn a_wav_write_edits_both_of_its_chunks() {
        use lofty::file::TaggedFileExt;
        use lofty::probe::Probe;
        use lofty::tag::{Accessor, TagType};

        let dir = std::env::temp_dir().join(format!("kanariv-tag-union-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("temp dir");
        let path = dir.join("seeded.wav");
        write_wav(&path);
        append_chunks(
            &path,
            &[id3v2_with_title("Stale"), riff_info_with_title("Older")].concat(),
        );

        super::write(
            &path,
            &Fields {
                title: "Fresh",
                album_artist: "Shared",
                disc: 2,
                ..Fields::default()
            },
        )
        .expect("write");
        let tagged = Probe::open(&path)
            .expect("open")
            .read()
            .expect("read the written file");
        let id3 = tagged
            .tag(TagType::Id3v2)
            .expect("the file's ID3v2 chunk is still there");
        let info = tagged
            .tag(TagType::RiffInfo)
            .expect("the file's RIFF INFO list is still there");
        assert_eq!(id3.title().as_deref(), Some("Fresh"));
        assert_eq!(info.title().as_deref(), Some("Fresh"), "no stale INAM");
        assert_eq!(
            id3.get_string(&ItemKey::AlbumArtist),
            Some("Shared"),
            "album artist lives where the C++ puts it"
        );
        assert_eq!(id3.disk(), Some(2));

        // A clear empties both chunks, which is what a reader merges into "no title".
        super::write(
            &path,
            &Fields {
                artist: "Zed",
                ..Fields::default()
            },
        )
        .expect("clearing write");
        let cleared = Probe::open(&path).expect("open").read().expect("reread");
        assert_eq!(
            cleared.tag(TagType::Id3v2).expect("id3").title(),
            None,
            "the ID3v2 title is gone"
        );
        assert_eq!(
            cleared.tag(TagType::RiffInfo).expect("info").title(),
            None,
            "and so is the RIFF INFO one"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn read_cover_extracts_embedded_front_cover_and_returns_none_when_absent() {
        use lofty::config::WriteOptions;
        use lofty::file::{AudioFile, TaggedFileExt};
        use lofty::picture::{MimeType, Picture, PictureType};
        use lofty::probe::Probe;
        use lofty::tag::{Tag, TagType};

        let dir = std::env::temp_dir().join(format!("kanariv-tag-cover-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("temp dir");
        let path = dir.join("cover.wav");
        write_wav(&path);
        assert_eq!(super::read_cover(&path), None);

        let mut tagged = Probe::open(&path).expect("open").read().expect("read");
        let mut tag = Tag::new(TagType::Id3v2);
        tag.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Png),
            None,
            vec![0x89, b'P', b'N', b'G'],
        ));
        tagged.insert_tag(tag);
        tagged
            .save_to_path(&path, WriteOptions::default())
            .expect("save");

        let cover = super::read_cover(&path).expect("embedded cover");
        assert_eq!(cover.mime, "image/png");
        assert_eq!(cover.data, vec![0x89, b'P', b'N', b'G']);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
