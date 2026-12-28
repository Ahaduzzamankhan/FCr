//! CPU-side native memory accounting.
//!
//! The native engine keeps a fixed, small memory footprint: one visibility scratch block per
//! worker (4096-bit visited map plus 4096-entry u16 BFS queue) and one bounded redstone burst
//! table per engine. Nothing grows with view distance or chunk count.

pub const BFS_QUEUE_BYTES: u64 = (crate::CELLS * 2) as u64;
pub const VISITED_BYTES: u64 = (crate::OPAQUE_WORDS * 8) as u64;

/// Bytes used by one worker's visibility scratch, including the thread-local fallback slot.
#[inline]
pub fn per_worker_scratch_bytes() -> u64 {
    VISITED_BYTES + BFS_QUEUE_BYTES
}

/// Total fixed native scratch for the worker pool plus caller-thread slot and redstone table.
pub fn scratch_bytes(max_workers: u64) -> u64 {
    per_worker_scratch_bytes() * (max_workers + 1)
        + crate::redstone::RedstoneCoalescer::heap_bytes() as u64
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn scratch_is_fixed_and_scales_only_with_workers() {
        assert_eq!(per_worker_scratch_bytes(), 512 + 8192);
        assert!(scratch_bytes(1) > scratch_bytes(0));
        assert_eq!(scratch_bytes(4) - scratch_bytes(1), per_worker_scratch_bytes() * 3);
    }
}
