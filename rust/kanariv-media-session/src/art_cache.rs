//! Bounded LRU cache of cover art payloads keyed by track id and validated
//! against source path, modification time, and byte size.

use std::collections::{HashMap, VecDeque};
use std::path::{Path, PathBuf};
use std::time::SystemTime;

/// Cached artwork result for a track. Missing artwork is also cached (`bytes: None`)
/// so a track without cover art is only demuxed/read once until its file changes.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ArtCacheEntry {
    /// Raw encoded image bytes, or `None` when the file had no front cover.
    pub bytes: Option<Vec<u8>>,
    /// MIME type of `bytes` (empty when `bytes` is `None`).
    pub mime: String,
}

#[derive(Clone, Debug)]
struct Node {
    source: PathBuf,
    mtime: SystemTime,
    size: u64,
    entry: ArtCacheEntry,
}

impl Node {
    fn payload_len(&self) -> usize {
        self.entry.bytes.as_ref().map_or(0, Vec::len)
    }
}

/// Bounded LRU cover-art cache validated by file stat `(source, mtime, size)`.
pub struct ArtCache {
    max_entries: usize,
    max_bytes: usize,
    nodes: HashMap<i64, Node>,
    order: VecDeque<i64>,
    bytes: usize,
}

impl Default for ArtCache {
    fn default() -> Self {
        Self::new(16, 32 * 1024 * 1024)
    }
}

impl ArtCache {
    /// Creates an LRU artwork cache bounded by `max_entries` and `max_bytes`.
    #[must_use]
    pub fn new(max_entries: usize, max_bytes: usize) -> Self {
        Self {
            max_entries: max_entries.max(1),
            max_bytes: max_bytes.max(1),
            nodes: HashMap::new(),
            order: VecDeque::new(),
            bytes: 0,
        }
    }

    /// Looks up cached artwork for `track_id`, invalidating the entry if `source`, `mtime`, or `size` changed.
    pub fn get(
        &mut self,
        track_id: i64,
        source: &Path,
        mtime: SystemTime,
        size: u64,
    ) -> Option<ArtCacheEntry> {
        let valid = {
            let node = self.nodes.get(&track_id)?;
            node.source == source && node.mtime == mtime && node.size == size
        };
        if !valid {
            self.remove(track_id);
            return None;
        }
        self.touch(track_id);
        self.nodes.get(&track_id).map(|node| node.entry.clone())
    }

    /// Inserts or replaces cached artwork for `track_id`, evicting least-recently-used entries as needed.
    pub fn put(
        &mut self,
        track_id: i64,
        source: PathBuf,
        mtime: SystemTime,
        size: u64,
        entry: ArtCacheEntry,
    ) {
        self.remove(track_id);
        let node = Node {
            source,
            mtime,
            size,
            entry,
        };
        let entry_bytes = node.payload_len();
        if entry_bytes > self.max_bytes {
            // Do not retain a payload that exceeds the total cache byte budget.
            let miss = Node {
                entry: ArtCacheEntry {
                    bytes: None,
                    mime: String::new(),
                },
                ..node
            };
            self.insert_evicting(track_id, miss);
            return;
        }
        self.insert_evicting(track_id, node);
    }

    /// Removes all cached entries and resets the byte counter.
    pub fn clear(&mut self) {
        self.nodes.clear();
        self.order.clear();
        self.bytes = 0;
    }

    /// Returns the number of cached track entries.
    #[must_use]
    pub fn len(&self) -> usize {
        self.nodes.len()
    }

    /// Returns `true` when the cache contains no entries.
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.nodes.is_empty()
    }

    /// Returns the total size in bytes of all cached artwork payloads.
    #[must_use]
    pub fn bytes(&self) -> usize {
        self.bytes
    }

    fn touch(&mut self, track_id: i64) {
        if let Some(pos) = self.order.iter().position(|&id| id == track_id) {
            self.order.remove(pos);
        }
        self.order.push_front(track_id);
    }

    fn remove(&mut self, track_id: i64) {
        if let Some(old) = self.nodes.remove(&track_id) {
            self.bytes = self.bytes.saturating_sub(old.payload_len());
        }
        if let Some(pos) = self.order.iter().position(|&id| id == track_id) {
            self.order.remove(pos);
        }
    }

    fn insert_evicting(&mut self, track_id: i64, node: Node) {
        let added = node.payload_len();
        while !self.nodes.is_empty()
            && (self.nodes.len() >= self.max_entries || self.bytes + added > self.max_bytes)
        {
            if let Some(lru) = self.order.pop_back() {
                if let Some(old) = self.nodes.remove(&lru) {
                    self.bytes = self.bytes.saturating_sub(old.payload_len());
                }
            } else {
                break;
            }
        }
        self.bytes += added;
        self.nodes.insert(track_id, node);
        self.order.push_front(track_id);
    }
}

#[cfg(test)]
mod tests {
    use std::time::{Duration, UNIX_EPOCH};

    use super::*;

    fn t(secs: u64) -> SystemTime {
        UNIX_EPOCH + Duration::from_secs(secs)
    }

    #[test]
    fn hit_and_miss_caching() {
        let mut cache = ArtCache::new(4, 1024);
        let path = PathBuf::from("/music/a.mp3");
        assert!(cache.get(1, &path, t(10), 100).is_none());

        cache.put(
            1,
            path.clone(),
            t(10),
            100,
            ArtCacheEntry {
                bytes: Some(vec![1, 2, 3]),
                mime: "image/png".to_string(),
            },
        );
        assert_eq!(cache.len(), 1);
        assert_eq!(cache.bytes(), 3);
        let hit = cache.get(1, &path, t(10), 100).expect("hit");
        assert_eq!(hit.bytes.as_deref(), Some(&[1, 2, 3][..]));

        // Misses are cached too.
        cache.put(
            2,
            PathBuf::from("/music/b.mp3"),
            t(20),
            200,
            ArtCacheEntry {
                bytes: None,
                mime: String::new(),
            },
        );
        let miss_cached = cache
            .get(2, Path::new("/music/b.mp3"), t(20), 200)
            .expect("cached miss");
        assert!(miss_cached.bytes.is_none());
    }

    #[test]
    fn stat_change_invalidates_entry() {
        let mut cache = ArtCache::new(4, 1024);
        let path = PathBuf::from("/music/a.mp3");
        cache.put(
            1,
            path.clone(),
            t(10),
            100,
            ArtCacheEntry {
                bytes: Some(vec![9; 10]),
                mime: "image/jpeg".to_string(),
            },
        );
        assert!(cache.get(1, &path, t(11), 100).is_none());
        assert_eq!(cache.len(), 0);
        assert_eq!(cache.bytes(), 0);
    }

    #[test]
    fn lru_entry_and_byte_caps_evict_oldest() {
        let mut cache = ArtCache::new(2, 16);
        let entry = |n| ArtCacheEntry {
            bytes: Some(vec![1; n]),
            mime: "image/png".to_string(),
        };
        cache.put(1, PathBuf::from("1"), t(1), 1, entry(6));
        cache.put(2, PathBuf::from("2"), t(2), 2, entry(6));
        // Touch 1 so 2 becomes LRU.
        assert!(cache.get(1, Path::new("1"), t(1), 1).is_some());
        cache.put(3, PathBuf::from("3"), t(3), 3, entry(6));
        assert!(cache.get(2, Path::new("2"), t(2), 2).is_none());
        assert!(cache.get(1, Path::new("1"), t(1), 1).is_some());
        assert!(cache.get(3, Path::new("3"), t(3), 3).is_some());

        // Byte cap eviction: adding 12 bytes to 16-byte budget evicts oldest until <= 16.
        cache.put(4, PathBuf::from("4"), t(4), 4, entry(12));
        assert!(cache.bytes() <= 16);
        assert!(cache.get(4, Path::new("4"), t(4), 4).is_some());
    }
}
