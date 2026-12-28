//! CPU-side native memory accounting kept for compatibility with the companion engine.
//! The standalone mesh store was removed; this module now only reports fixed scratch sizes.

pub fn scratch_bytes(max_workers: u64) -> u64 {
    let per_worker = (crate::OPAQUE_WORDS * 8 + crate::CELLS * 2) as u64;
    per_worker * (max_workers + 1)
}
