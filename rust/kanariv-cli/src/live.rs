//! The two long-running shell loops: the live lyric stream and status watch.
//!
//! Both take the shape the C++ shell gives them (`renderLyricsLive`, the watch
//! arm of `runStatus`): one session for the whole stream, bounded backoff on
//! transient transport failures, and a stop flag observed in short slices so
//! Ctrl+C leaves the last line on screen and exits 0.

use std::io::Write;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use crate::client::Session;
use crate::ipc::{Lyrics, PlaybackState};
use crate::output::{print_payload, status_line};

/// `retryBackoffBase`
const BACKOFF_BASE: Duration = Duration::from_millis(200);
/// `retryBackoffCap`
const BACKOFF_CAP: Duration = Duration::from_millis(2000);
/// The slice granularity `interruptibleSleep` polls the stop flag at.
const STOP_SLICE: Duration = Duration::from_millis(25);
/// `maxRetries` in the live lyric loop: roughly 30 s of outage.
const LIVE_MAX_RETRIES: i32 = 20;
/// `tailGrace`: how long past the last timestamp its line stays on screen.
const TAIL_GRACE: f64 = 10.0;

/// One parsed LRC line.
#[derive(Clone, Debug, PartialEq)]
pub struct LrcLine {
    pub seconds: f64,
    pub text: String,
}

/// `detail::parseLrc`: the lines whose bracketed prefix parses as a timestamp
/// and that carry text after it. A malformed timestamp skips the line rather
/// than failing the parse.
#[must_use]
pub fn parse_lrc(source: &str) -> Vec<LrcLine> {
    source
        .lines()
        .filter_map(|raw| {
            let raw = raw.strip_suffix('\r').unwrap_or(raw);
            if raw.is_empty() || !raw.starts_with('[') {
                return None;
            }
            let close = raw.find(']')?;
            // `close < 9` is the C++ gate, and it is stricter than it looks: the
            // `]` has to sit at index 9 or later, so a bare `[mm:ss]` (index 6)
            // is dropped and only `[mm:ss.xx]` or longer parses.
            if close < 9 {
                return None;
            }
            let line = lrc_line(&raw[1..close], &raw[close + 1..])?;
            (!line.text.is_empty()).then_some(line)
        })
        .collect()
}

/// One timestamped line: the bracket body before `]`, the text after it.
fn lrc_line(ts: &str, tail: &str) -> Option<LrcLine> {
    let colon = ts.find(':')?;
    let minutes = stoi(&ts[..colon])?;
    let rest = &ts[colon + 1..];
    let total = match rest.find('.') {
        None => f64::from(minutes) * 60.0 + f64::from(stoi(rest)?),
        Some(dot) => {
            let seconds = stoi(&rest[..dot])?;
            // Pad or truncate the fractional part to three digits, so `5` means
            // 500 ms rather than 5.
            let frac = &rest[dot + 1..];
            let mut millis = String::from(frac.get(..3).unwrap_or(frac));
            while millis.len() < 3 {
                millis.push('0');
            }
            f64::from(minutes) * 60.0 + f64::from(seconds) + f64::from(stoi(&millis)?) / 1000.0
        }
    };
    Some(LrcLine {
        seconds: total,
        text: tail.trim_start_matches(' ').to_string(),
    })
}

/// `std::stoi`: leading whitespace, an optional sign, then as many digits as it
/// can take. No digits, or a value outside `int`, is the throw the C++ catches
/// as a skipped line.
fn stoi(text: &str) -> Option<i32> {
    let body = text.trim_start();
    let (sign, digits) = match body.as_bytes().first() {
        Some(b'+') => (1, &body[1..]),
        Some(b'-') => (-1, &body[1..]),
        _ => (1, body),
    };
    let end = digits
        .find(|c: char| !c.is_ascii_digit())
        .unwrap_or(digits.len());
    let value = digits[..end].parse::<i64>().ok()?;
    i32::try_from(value.checked_mul(i64::from(sign))?).ok()
}

/// The process stop flag: the Ctrl+C handler raises it, the loops observe it.
#[derive(Clone, Default)]
pub struct StopFlag(Arc<AtomicBool>);

impl StopFlag {
    /// Installs the console handler. A failed install leaves the flag inert, so
    /// the loop runs to its natural exit condition instead of losing the
    /// command; only these two loops install one, and one runs per process.
    #[must_use]
    pub fn install() -> Self {
        let flag = Self::default();
        let shared = flag.clone();
        if ctrlc::set_handler(move || shared.0.store(true, Ordering::Relaxed)).is_err() {
            return Self::default();
        }
        flag
    }

    /// The flag itself, for a callee that polls it directly (the daemon's run
    /// loop) rather than through the interruptible sleep below.
    #[must_use]
    #[allow(dead_code)]
    pub fn shared(&self) -> Arc<std::sync::atomic::AtomicBool> {
        Arc::clone(&self.0)
    }

    /// `std::stop_token::stop_requested`
    #[must_use]
    pub fn requested(&self) -> bool {
        self.0.load(Ordering::Relaxed)
    }

    /// `detail::interruptibleSleep`: sleeps up to `delay` in stop-pollable
    /// slices. Returns true when a stop request cut it short.
    fn sleep(&self, delay: Duration) -> bool {
        let deadline = Instant::now() + delay;
        while !self.requested() {
            let left = deadline.saturating_duration_since(Instant::now());
            if left.is_zero() {
                return false;
            }
            std::thread::sleep(std::cmp::min(STOP_SLICE, left));
        }
        true
    }
}

/// `detail::retryBackoff`: the base delay on the first failure, doubled per
/// failure, capped. `attempt` is the zero-based failure index.
#[must_use]
pub fn retry_backoff(attempt: i32) -> Duration {
    let mut delay = BACKOFF_BASE;
    for _ in 0..attempt.max(0) {
        if delay >= BACKOFF_CAP {
            break;
        }
        delay *= 2;
    }
    std::cmp::min(delay, BACKOFF_CAP)
}

/// `detail::renderLyricsLive`: streams time-coded lyrics until playback stops,
/// the track changes, the tail grace elapses, or a stop is requested.
pub fn lyrics_live(session: &mut Session, lyrics: &Lyrics, ansi: bool, stop: &StopFlag) -> i32 {
    let lines = parse_lrc(&lyrics.lrc_text);
    if lines.is_empty() {
        eprintln!("lyrics get --live: no time-coded lyrics found");
        return 1;
    }
    // `shown` is the last printed index, with the length standing in for none.
    let mut shown = lines.len();
    let mut failures = 0;
    while !stop.requested() {
        let payload = match session.wait_for_status(Duration::from_millis(500)) {
            Ok(payload) => {
                failures = 0;
                payload
            }
            Err(err) => {
                failures += 1;
                if failures == 1 {
                    eprintln!(
                        "lyrics get --live: lost connection to daemon ({}); retrying",
                        err.message
                    );
                }
                if failures > LIVE_MAX_RETRIES {
                    eprintln!("lyrics get --live: lost connection to daemon");
                    return 1;
                }
                if stop.sleep(retry_backoff(failures - 1)) {
                    break;
                }
                continue;
            }
        };
        let Some(status) = payload.status() else {
            continue;
        };
        // A different track means these lyrics no longer apply.
        if status.track_id != 0 && lyrics.track_id != 0 && status.track_id != lyrics.track_id {
            return 0;
        }
        if status.state == PlaybackState::Stopped {
            return 0;
        }
        if status.state != PlaybackState::Playing {
            continue; // paused: leave the last line on screen
        }
        let pos = status.pos;
        let mut idx = 0_usize;
        let mut found = false;
        for (i, line) in lines.iter().enumerate() {
            if line.seconds > pos {
                break;
            }
            idx = i;
            found = true;
        }
        if found && idx != shown {
            shown = idx;
            if ansi {
                print!("\r\x1b[2K{}", lines[idx].text);
            } else {
                println!("{}", lines[idx].text);
            }
            let _ = std::io::stdout().flush();
        }
        // Lyrics exhausted: the last line is on screen and playback has moved
        // past its timestamp by the grace window.
        let last = lines.last().map_or(0.0, |line| line.seconds);
        if shown + 1 == lines.len() && pos > last + TAIL_GRACE {
            return 0;
        }
    }
    0
}

/// The watch arm of `detail::runStatus`: one line per status change until a stop
/// is requested. Transport failures retry with backoff and no attempt cap.
pub fn status_watch(
    session: &mut Session,
    json: bool,
    interval: Duration,
    ansi: bool,
    stop: &StopFlag,
) -> i32 {
    let mut failures = 0;
    while !stop.requested() {
        let payload = match session.wait_for_status(interval) {
            Ok(payload) => {
                failures = 0;
                payload
            }
            Err(err) => {
                failures += 1;
                if failures == 1 {
                    eprintln!("status: waiting for daemon ({}); retrying", err.message);
                }
                if stop.sleep(retry_backoff(failures - 1)) {
                    break;
                }
                continue;
            }
        };
        if json {
            // Compact JSON per line: streaming multi-line objects is log spam.
            println!(
                "{}",
                serde_json::to_string(&payload.json).unwrap_or_default()
            );
            let _ = std::io::stdout().flush();
            continue;
        }
        let stamp = chrono::Local::now().format("%H:%M:%S");
        if let Some(status) = payload.status() {
            if ansi {
                print!("\r\x1b[2K[{stamp}] {}", status_line(status));
            } else {
                println!("[{stamp}] {}", status_line(status));
            }
        } else {
            println!("[{stamp}]");
            print_payload(&payload, 0, ansi);
        }
        let _ = std::io::stdout().flush();
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_the_lrc_timestamp_shapes() {
        // Hundredths are the shortest fraction the C++ gate accepts, and the
        // fraction is padded or truncated to three digits before it becomes ms.
        let lines = parse_lrc(
            "[00:12.50] hundredths\n[01:02.500] milliseconds\n[01:02.5] short\n[00:12] bare\n[00:00.000] zero\n",
        );
        assert_eq!(
            lines,
            vec![
                LrcLine {
                    seconds: 12.5,
                    text: "hundredths".to_string()
                },
                LrcLine {
                    seconds: 62.5,
                    text: "milliseconds".to_string()
                },
                LrcLine {
                    seconds: 0.0,
                    text: "zero".to_string()
                },
            ]
        );
    }

    #[test]
    fn skips_what_the_cpp_parser_skips() {
        // No bracket, no colon, no digits, and no text after the bracket are all
        // dropped, and a good line among them survives: a malformed timestamp is
        // per-line, not a parse failure.
        let source =
            "plain text\n[001] x\n[ab:cd--] e\n[00:12.00]   \n\t[00:12.00] t\n[00:20.00] kept\n";
        let lines = parse_lrc(source);
        assert_eq!(lines.len(), 1);
        assert_eq!(lines[0].text, "kept");
    }

    #[test]
    fn strips_only_spaces_after_the_timestamp() {
        let lines = parse_lrc("[00:12.00]   indented\n[00:13.00]\tTAB");
        assert_eq!(lines[0].text, "indented");
        // A tab is not a space: it survives, and the C++ keeps the line too.
        assert_eq!(lines[1].text, "\tTAB");
    }

    #[test]
    fn keeps_crlf_input_and_late_timestamps() {
        let lines = parse_lrc("[00:12.00] one\r\n[99:59.99] two\r\n");
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0].text, "one");
        assert!((lines[1].seconds - 5999.99).abs() < 1e-9);
    }

    #[test]
    fn stoi_matches_std_stoi_prefix_and_range_rules() {
        assert_eq!(stoi("12ab"), Some(12));
        assert_eq!(stoi(" 7"), Some(7));
        assert_eq!(stoi("-3"), Some(-3));
        assert_eq!(stoi("+4"), Some(4));
        assert_eq!(stoi("ab"), None);
        assert_eq!(stoi(""), None);
        // Outside `int` is the throw the C++ catches.
        assert_eq!(stoi("2147483648"), None);
        assert_eq!(stoi("2147483647"), Some(2_147_483_647));
    }

    #[test]
    fn backoff_doubles_to_the_cap() {
        assert_eq!(retry_backoff(0), Duration::from_millis(200));
        assert_eq!(retry_backoff(1), Duration::from_millis(400));
        assert_eq!(retry_backoff(3), Duration::from_millis(1600));
        assert_eq!(retry_backoff(4), Duration::from_millis(2000));
        assert_eq!(retry_backoff(99), Duration::from_millis(2000));
    }
}
