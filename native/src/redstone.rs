//! Bounded redstone/neighbour rebuild burst table.
//!
//! Redstone logic itself stays in Minecraft on the CPU because it depends on live world state and
//! tick order. This table only folds repeated dirty-section rebuild marks from the same section
//! inside a short time window. The final rebuild is always allowed, so world state stays correct.

const TABLE_SIZE: usize = 512;
const TABLE_MASK: usize = TABLE_SIZE - 1;

#[derive(Clone, Copy, Debug, Default)]
pub struct RedstoneStats {
    pub seen: u64,
    pub coalesced: u64,
    pub entries: u32,
}

pub struct RedstoneCoalescer {
    keys: [u64; TABLE_SIZE],
    last_nanos: [u64; TABLE_SIZE],
    used: [bool; TABLE_SIZE],
    seen: u64,
    coalesced: u64,
    entry_count: u32,
}

impl RedstoneCoalescer {
    pub fn new() -> Self {
        Self {
            keys: [0; TABLE_SIZE],
            last_nanos: [0; TABLE_SIZE],
            used: [false; TABLE_SIZE],
            seen: 0,
            coalesced: 0,
            entry_count: 0,
        }
    }

    #[inline]
    fn mix(mut z: u64) -> usize {
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        (z ^ (z >> 31)) as usize & TABLE_MASK
    }

    /// Returns true when the rebuild mark should pass, false when it is folded into a recent mark.
    pub fn observe(&mut self, section_key: u64, now_nanos: u64, window_nanos: u64) -> bool {
        self.seen = self.seen.saturating_add(1);
        if window_nanos == 0 {
            return true;
        }
        let mut slot = Self::mix(section_key);
        for _ in 0..4 {
            if !self.used[slot] {
                self.used[slot] = true;
                self.keys[slot] = section_key;
                self.last_nanos[slot] = now_nanos;
                self.entry_count = self.entry_count.saturating_add(1);
                return true;
            }
            if self.keys[slot] == section_key {
                let elapsed = now_nanos.saturating_sub(self.last_nanos[slot]);
                if elapsed < window_nanos {
                    self.coalesced = self.coalesced.saturating_add(1);
                    return false;
                }
                self.last_nanos[slot] = now_nanos;
                return true;
            }
            slot = (slot + 1) & TABLE_MASK;
        }
        // Table is saturated: never drop a rebuild, let the caller submit it.
        true
    }

    pub fn stats(&self) -> RedstoneStats {
        RedstoneStats {
            seen: self.seen,
            coalesced: self.coalesced,
            entries: self.entry_count,
        }
    }

    pub fn reset(&mut self) {
        self.keys = [0; TABLE_SIZE];
        self.last_nanos = [0; TABLE_SIZE];
        self.used = [false; TABLE_SIZE];
        self.seen = 0;
        self.coalesced = 0;
        self.entry_count = 0;
    }

    #[inline]
    pub fn heap_bytes() -> usize {
        TABLE_SIZE * (8 + 8 + 1) + 32
    }
}

impl Default for RedstoneCoalescer {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn repeated_section_inside_window_is_folded_but_final_passes() {
        let mut table = RedstoneCoalescer::new();
        assert!(table.observe(7, 1_000, 10_000));
        assert!(!table.observe(7, 2_000, 10_000));
        assert!(!table.observe(7, 5_000, 10_000));
        assert!(table.observe(7, 11_000, 10_000));
        let stats = table.stats();
        assert_eq!(stats.seen, 4);
        assert_eq!(stats.coalesced, 2);
        assert!(stats.entries >= 1);
    }

    #[test]
    fn zero_window_and_reset_keep_table_safe() {
        let mut table = RedstoneCoalescer::new();
        assert!(table.observe(99, 1, 0));
        assert!(table.observe(99, 1, 0));
        table.reset();
        assert_eq!(table.stats().seen, 0);
        assert_eq!(table.stats().coalesced, 0);
        assert!(RedstoneCoalescer::heap_bytes() > 0);
    }
}
