//! The daemon's rotating log file: `kanariv::utils::FileLogSink`, the level filter
//! of `kanariv::utils::Logger`, and the `<db parent>/kanariv.log` rule of
//! `kanariv::config::logPathFor`.
//!
//! The line format is the C++ one, byte for byte — `[2026-11-28T09:42:53Z] [INFO ]
//! [t:7b24bb] message` — so the parity harness can compare the two daemons' logs
//! after normalising only what genuinely varies: the clock, the pid, and the thread
//! tag (the C++ truncates a `std::hash<std::thread::id>`, which no other language
//! reproduces).
//!
//! Like the C++ sink this never reports failure: a log that cannot be opened degrades
//! to silence, and a write error marks the sink invalid so logging can neither block
//! nor crash a long-running daemon.

use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicI32, Ordering};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

/// `FileSinkOptions::maxBytes` — rotation triggers when a line would pass this.
const MAX_BYTES: u64 = 1024 * 1024;
/// `FileSinkOptions::generations` — total files kept: current plus `.1`, `.2`.
const GENERATIONS: u32 = 3;

/// `kanariv::utils::LogLevel`, same numbering, so a config value needs no mapping.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum Level {
    /// 0.
    Trace,
    /// 1.
    Debug,
    /// 2, the default.
    Info,
    /// 3.
    Warn,
    /// 4.
    Error,
}

impl Level {
    /// The C++ clamp of `cfg.base.logLevel` into the enum's range.
    #[must_use]
    pub fn from_number(value: i32) -> Self {
        match value {
            ..=0 => Self::Trace,
            1 => Self::Debug,
            2 => Self::Info,
            3 => Self::Warn,
            _ => Self::Error,
        }
    }

    /// `kanariv::utils::toString`: the capitalized word, as `config set` logs it.
    #[must_use]
    pub fn name(self) -> &'static str {
        match self {
            Self::Trace => "Trace",
            Self::Debug => "Debug",
            Self::Info => "Info",
            Self::Warn => "Warn",
            Self::Error => "Error",
        }
    }

    /// The fixed-width tag, including the two-space pad the C++ writes for Info/Warn.
    #[must_use]
    pub fn tag(self) -> &'static str {
        match self {
            Self::Trace => "TRACE",
            Self::Debug => "DEBUG",
            Self::Info => "INFO ",
            Self::Warn => "WARN ",
            Self::Error => "ERROR",
        }
    }
}

/// The daemon's logger: a level filter in front of one rotating file.
#[derive(Debug)]
pub struct Log {
    /// `Logger::minLevel_`. `config set logLevel` applies it live, so it is not a
    /// field read once at start; the C++ guards it with the logger's own mutex, and
    /// an atomic gives the same answer for a value this narrow.
    level: AtomicI32,
    /// `FileSinkOptions::teeStderr`. The daemon leaves this false; only the
    /// in-process app host (`src/app/host.cpp`) asks for the echo.
    tee_stderr: bool,
    sink: Mutex<Sink>,
}

#[derive(Debug)]
struct Sink {
    path: PathBuf,
    file: Option<File>,
    bytes: u64,
}

impl Log {
    /// Opens the log beside `db_path`, as `logPathFor` names it.
    ///
    /// A parentless `db_path` falls back to the temp directory, which is also what
    /// the C++ does; if even that cannot be resolved the log stays silent.
    #[must_use]
    pub fn for_db(db_path: &Path, level: Level, tee_stderr: bool) -> Self {
        let path = match db_path
            .parent()
            .filter(|parent| !parent.as_os_str().is_empty())
        {
            Some(parent) => parent.join("kanariv.log"),
            None => std::env::temp_dir().join("kanariv.log"),
        };
        Self {
            level: AtomicI32::new(level as i32),
            tee_stderr,
            sink: Mutex::new(Sink::open(&path)),
        }
    }

    /// `Logger::setLevel`, which `config set logLevel` applies to the running daemon.
    pub fn set_level(&self, level: Level) {
        self.level.store(level as i32, Ordering::Relaxed);
    }

    #[must_use]
    pub fn level(&self) -> Level {
        Level::from_number(self.level.load(Ordering::Relaxed))
    }

    /// Logs at `Info`, which is what a successful `tag edit` and the daemon's own
    /// lifecycle lines use.
    pub fn info(&self, msg: &str) {
        self.write(Level::Info, msg);
    }

    /// Logs at `Warn`: the C++ service reports a refused tag write there, because the
    /// file is left as it was and the caller's error already carries the reason.
    pub fn warn(&self, msg: &str) {
        self.write(Level::Warn, msg);
    }

    pub fn error(&self, msg: &str) {
        self.write(Level::Error, msg);
    }

    /// `Logger::enabled`: no callback means no logging, and so does the level.
    fn write(&self, level: Level, msg: &str) {
        if level < self.level() {
            return;
        }
        let line = format!(
            "[{}] [{}] [t:{:06x}] {msg}\n",
            utc_stamp(),
            level.tag(),
            thread_tag()
        );
        // Poisoning only ever comes from a panic inside this module's own write, in
        // which case silence is the same degradation an I/O failure already gives.
        if let Ok(mut sink) = self.sink.lock() {
            sink.write_line(&line);
        }
        if self.tee_stderr {
            eprintln!("[{}] {msg}", level.tag());
        }
    }
}

impl Sink {
    fn open(path: &Path) -> Self {
        let file = OpenOptions::new().create(true).append(true).open(path).ok();
        // A stale oversized log must not survive into this run, hence the
        // size check on open rather than only on the next line.
        let bytes = file
            .as_ref()
            .and_then(|_| fs::metadata(path).ok())
            .map_or(0, |meta| meta.len());
        let mut sink = Self {
            path: path.to_path_buf(),
            file,
            bytes,
        };
        if bytes > MAX_BYTES {
            sink.rotate();
        }
        sink
    }

    fn write_line(&mut self, line: &str) {
        if self.file.is_none() {
            return;
        }
        if self.bytes + line.len() as u64 > MAX_BYTES {
            self.rotate();
            if self.file.is_none() {
                return;
            }
        }
        let Some(file) = self.file.as_mut() else {
            return;
        };
        if file.write_all(line.as_bytes()).is_err() || file.flush().is_err() {
            // Validity drops rather than blocking the daemon on a dead volume.
            self.file = None;
            return;
        }
        self.bytes += line.len() as u64;
    }

    /// Shifts `path` -> `path.1` -> `path.2`, dropping the oldest, and truncates `path`.
    fn rotate(&mut self) {
        drop(self.file.take());
        let last = self.indexed(GENERATIONS.saturating_sub(1));
        let _ = fs::remove_file(&last);
        for index in (1..GENERATIONS).rev() {
            let _ = fs::rename(self.indexed(index - 1), self.indexed(index));
        }
        match OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .open(&self.path)
        {
            Ok(file) => {
                self.file = Some(file);
                self.bytes = 0;
            }
            Err(_) => self.file = None,
        }
    }

    fn indexed(&self, generation: u32) -> PathBuf {
        if generation == 0 {
            return self.path.clone();
        }
        let mut name = self.path.as_os_str().to_os_string();
        name.push(format!(".{generation}"));
        PathBuf::from(name)
    }
}

/// `[YYYY-MM-DDTHH:MM:SSZ]` at second resolution, like `std::format("{:%FT%TZ}")`
/// on a UTC clock.
fn utc_stamp() -> String {
    let seconds = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |elapsed| elapsed.as_secs() as i64);
    stamp_at(seconds)
}

/// The stamp for one Unix second, split out so a test can pin the calendar.
fn stamp_at(seconds: i64) -> String {
    let days = seconds.div_euclid(86_400);
    let time = seconds.rem_euclid(86_400);
    let (year, month, day) = civil_from_days(days);
    format!(
        "{year:04}-{month:02}-{day:02}T{:02}:{:02}:{:02}Z",
        time / 3600,
        (time % 3600) / 60,
        time % 60
    )
}

/// Howard Hinnant's `civil_from_days`: the proleptic Gregorian calendar, so a
/// pre-1970 clock cannot panic the logger.
fn civil_from_days(days: i64) -> (i64, u32, u32) {
    let shifted = days + 719_468;
    // Truncating division, as the C++ is: the adjustment above keeps the numerator
    // in the era's range, and flooring here would name a different era.
    let era = (if shifted >= 0 {
        shifted
    } else {
        shifted - 146_096
    }) / 146_097;
    let day_of_era = shifted - era * 146_097;
    let year_of_era =
        (day_of_era - day_of_era / 1460 + day_of_era / 36_524 - day_of_era / 146_096) / 365;
    let year = year_of_era + era * 400;
    let day_of_year = day_of_era - (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    let month_shift = (5 * day_of_year + 2) / 153;
    let day = (day_of_year - (153 * month_shift + 2) / 5 + 1) as u32;
    let month = (month_shift + if month_shift < 10 { 3 } else { -9 }) as u32;
    (year + i64::from(month <= 2), month, day)
}

/// The low 24 bits of a per-thread hash, formatted as the C++ does. The value
/// itself is not comparable across the two binaries, which is why the harness
/// normalises it.
fn thread_tag() -> u32 {
    use std::collections::hash_map::DefaultHasher;
    use std::hash::{Hash, Hasher};
    let mut hasher = DefaultHasher::new();
    std::thread::current().id().hash(&mut hasher);
    (hasher.finish() as u32) & 0xff_ffff
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_root(tag: &str) -> PathBuf {
        let root = std::env::temp_dir().join(format!("kanariv-log-{tag}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        fs::create_dir_all(&root).expect("temp root");
        root
    }

    fn seeded(root: &Path, bytes: usize) -> Log {
        let db = root.join("library.db");
        fs::write(root.join("kanariv.log"), vec![b'x'; bytes]).expect("seed the log");
        Log::for_db(&db, Level::Info, false)
    }

    #[test]
    fn stamp_is_the_utc_second_the_cxx_formats() {
        // 2026-11-28T09:42:53Z is the timestamp of a captured `daemon started` line.
        assert_eq!(stamp_at(1_795_858_973), "2026-11-28T09:42:53Z");
        assert_eq!(stamp_at(0), "1970-01-01T00:00:00Z");
        assert_eq!(stamp_at(1_709_200_000), "2024-02-29T09:46:40Z");
        assert_eq!(stamp_at(2_000_000_000), "2033-05-18T03:33:20Z");
        // A clock before the epoch still formats rather than panicking the logger.
        assert_eq!(stamp_at(-1), "1969-12-31T23:59:59Z");
    }

    #[test]
    fn levels_number_and_pad_like_the_cxx() {
        assert_eq!(Level::from_number(-3), Level::Trace);
        assert_eq!(Level::from_number(1), Level::Debug);
        assert_eq!(Level::from_number(2), Level::Info);
        assert_eq!(Level::from_number(99), Level::Error);
        assert_eq!(Level::Info.tag(), "INFO ");
        assert_eq!(Level::Warn.tag(), "WARN ");
        assert_eq!(Level::Error.tag(), "ERROR");
    }

    #[test]
    fn the_line_carries_stamp_level_and_thread_tag() {
        let root = temp_root("line");
        let log = Log::for_db(&root.join("library.db"), Level::Info, false);
        log.info("daemon stopping");
        let text = fs::read_to_string(root.join("kanariv.log")).expect("log file");
        // `[2026-11-28T09:42:53Z] [INFO ] [t:7b24bb] daemon stopping`
        let line = text
            .strip_suffix('\n')
            .expect("one newline-terminated line");
        let head = line.as_bytes();
        assert_eq!(head[0], b'[');
        assert_eq!(head[21], b']');
        assert_eq!(&line[21..24], "] [");
        assert_eq!(&line[24..29], "INFO ");
        assert_eq!(&line[29..34], "] [t:");
        assert_eq!(&line[40..42], "] ");
        let tag = &line[34..40];
        assert!(tag.chars().all(|c| c.is_ascii_hexdigit()), "{tag}");
        assert_eq!(&line[42..], "daemon stopping");
        assert_eq!(stamp_at(stamp_seconds(&line[1..21])), &line[1..21]);
    }

    /// Round-trips the stamp back to a Unix second, so a malformed calendar would
    /// have to be wrong twice over to pass.
    fn stamp_seconds(stamp: &str) -> i64 {
        let (date, clock) = stamp.split_once('T').expect("stamp split");
        let mut parts = date
            .split('-')
            .map(|field| field.parse::<i64>().expect("date field"));
        let (year, month, day) = (
            parts.next().unwrap(),
            parts.next().unwrap(),
            parts.next().unwrap(),
        );
        let days = days_from_civil(year, month, day);
        let mut clock = clock
            .trim_end_matches('Z')
            .split(':')
            .map(|f| f.parse::<i64>().unwrap());
        let (h, m, s) = (
            clock.next().unwrap(),
            clock.next().unwrap(),
            clock.next().unwrap(),
        );
        days * 86_400 + h * 3600 + m * 60 + s
    }

    /// The inverse of `civil_from_days`, written independently (a plain epoch-day
    /// walk) so the two cannot share a mistake.
    fn days_from_civil(year: i64, month: i64, day: i64) -> i64 {
        let y = if month <= 2 { year - 1 } else { year };
        let era = if y >= 0 { y } else { y - 399 } / 400;
        let yoe = y - era * 400;
        let mp = if month > 2 { month - 3 } else { month + 9 };
        let doy = (153 * mp + 2) / 5 + day - 1;
        let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        era * 146_097 + doe - 719_468
    }

    #[test]
    fn the_level_filter_drops_quieter_lines() {
        let root = temp_root("filter");
        let db = root.join("library.db");
        let strict = Log::for_db(&db, Level::Error, false);
        strict.info("quiet");
        assert_eq!(
            fs::read_to_string(root.join("kanariv.log")).expect("log"),
            ""
        );
        let permissive = Log::for_db(&db, Level::Info, false);
        permissive.info("loud");
        let text = fs::read_to_string(root.join("kanariv.log")).expect("log file");
        assert!(!text.contains("quiet"), "{text}");
        assert_eq!(text.matches("loud").count(), 1);
        assert_eq!(text.matches('\n').count(), 1);
    }

    #[test]
    fn a_line_past_the_cap_rotates_and_starts_fresh() {
        let root = temp_root("rotate");
        let log = seeded(&root, (MAX_BYTES - 16) as usize);
        let before = fs::read(root.join("kanariv.log")).expect("seeded");
        log.info("after rotation");
        assert!(
            fs::read(root.join("kanariv.log.1")).expect("generation 1") == before,
            "the filled file must become the first generation"
        );
        let current = fs::read_to_string(root.join("kanariv.log")).expect("fresh file");
        assert_eq!(current.matches('\n').count(), 1);
        assert!(current.contains("after rotation"));
    }

    #[test]
    fn an_oversized_log_rotates_on_open() {
        let root = temp_root("oversized");
        let log = seeded(&root, (MAX_BYTES + 1) as usize);
        assert_eq!(
            fs::metadata(root.join("kanariv.log")).expect("stat").len(),
            0
        );
        assert_eq!(
            fs::metadata(root.join("kanariv.log.1"))
                .expect("stat")
                .len(),
            MAX_BYTES + 1
        );
        // The fresh file accepts lines again rather than staying invalid.
        log.info("first");
        assert!(fs::read_to_string(root.join("kanariv.log"))
            .expect("log")
            .contains("first"));
    }

    #[test]
    fn rotation_shifts_generations_and_drops_the_oldest() {
        let root = temp_root("shift");
        fs::write(root.join("kanariv.log"), "gen0\n").expect("write");
        fs::write(root.join("kanariv.log.1"), "gen1\n").expect("write");
        fs::write(root.join("kanariv.log.2"), "gen2\n").expect("write");
        let db = root.join("library.db");
        let log = Log::for_db(&db, Level::Info, false);
        // Fill the current file past the cap without rotating, so the next line is
        // the one that shifts the chain.
        {
            let mut sink = log.sink.lock().expect("sink");
            sink.bytes = MAX_BYTES;
        }
        log.info("newest");
        assert!(fs::read_to_string(root.join("kanariv.log"))
            .expect("current")
            .contains("newest"));
        assert_eq!(
            fs::read_to_string(root.join("kanariv.log.1")).expect("g1"),
            "gen0\n"
        );
        assert_eq!(
            fs::read_to_string(root.join("kanariv.log.2")).expect("g2"),
            "gen1\n"
        );
        // Bounded disk use: exactly `GENERATIONS` files, so the old `.2` is gone.
        assert!(!root.join(format!("kanariv.log.{GENERATIONS}")).exists());
    }

    #[test]
    fn a_raised_level_quiets_the_daemon_and_a_lower_one_restores_it() {
        // `config set logLevel` applies live, which is why the run's C++ daemon
        // answers no `daemon stopping` at Warn after the harness sets it.
        let root = temp_root("live");
        let log = Log::for_db(&root.join("library.db"), Level::Info, false);
        log.info("first");
        log.set_level(Level::Warn);
        assert_eq!(log.level(), Level::Warn);
        log.info("muted");
        log.set_level(Level::Info);
        log.info("again");
        let text = fs::read_to_string(root.join("kanariv.log")).expect("log file");
        assert_eq!(text.matches("first").count(), 1);
        assert!(!text.contains("muted"), "{text}");
        assert_eq!(text.matches("again").count(), 1);
    }

    #[test]
    fn an_unopenable_log_stays_silent() {
        // A directory in the log's place cannot be opened as a file, and a log that
        // cannot be opened must never block or fail the daemon.
        let root = temp_root("blocked");
        let db = root.join("library.db");
        fs::create_dir(root.join("kanariv.log")).expect("blocking directory");
        let log = Log::for_db(&db, Level::Info, false);
        log.info("dropped");
        assert!(log.sink.lock().expect("sink").file.is_none());
    }
}
