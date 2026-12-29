//! Slim C ABI for FCR.
//!
//! Rust handles coarse batch kernels only: chunk-task scheduling/pacing, the 4096-cell
//! visibility mask, empty/opaque pre-filtering, and translucent quad index sorting.
//! No renderer, mesh, shader, or GPU state lives here.

use std::panic::{catch_unwind, AssertUnwindSafe};
use crate::Engine;

#[inline]
fn engine(ptr: *mut Engine) -> Option<&'static Engine> {
    crate::engine_from_ptr(ptr)
}

#[no_mangle]
pub extern "C" fn fcr_sched_configure(engine_ptr: *mut Engine, quota: u32, rekey_distance: f64) {
    let Some(engine) = engine(engine_ptr) else { return; };
    if let Ok(mut scheduler) = engine.scheduler.lock() {
        *scheduler = crate::scheduler::Scheduler::new(quota, rekey_distance);
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_add(engine_ptr: *mut Engine, task_id: u64, x: i32, y: i32, z: i32, recompile: u32) -> i32 {
    let Some(engine) = engine(engine_ptr) else { return 0; };
    match engine.scheduler.lock() {
        Ok(mut scheduler) => scheduler.add(task_id, x, y, z, recompile != 0) as i32,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_remove(engine_ptr: *mut Engine, task_id: u64) -> i32 {
    let Some(engine) = engine(engine_ptr) else { return 0; };
    engine.scheduler.lock().map(|mut s| s.remove(task_id) as i32).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_sched_set_camera(engine_ptr: *mut Engine, x: f64, y: f64, z: f64) {
    let Some(engine) = engine(engine_ptr) else { return; };
    if let Ok(mut scheduler) = engine.scheduler.lock() {
        scheduler.set_camera(x, y, z);
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_poll(engine_ptr: *mut Engine, out_id: *mut u64, out_recompile: *mut u32) -> i32 {
    let Some(engine) = engine(engine_ptr) else { return 0; };
    if out_id.is_null() { return 0; }
    let result = match engine.scheduler.lock() {
        Ok(mut s) => s.poll(),
        Err(_) => None,
    };
    if let Some((id, recompile)) = result {
        unsafe {
            *out_id = id;
            if !out_recompile.is_null() { *out_recompile = recompile as u32; }
        }
        1
    } else { 0 }
}

#[no_mangle]
pub extern "C" fn fcr_sched_size(engine_ptr: *mut Engine) -> u32 {
    engine(engine_ptr).map(|e| e.scheduler.lock().map(|s| s.size() as u32).unwrap_or(0)).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_sched_clear(engine_ptr: *mut Engine) -> u32 {
    engine(engine_ptr).map(|e| e.scheduler.lock().map(|mut s| s.clear().len() as u32).unwrap_or(0)).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_sched_set_camera_motion(engine_ptr: *mut Engine, x: f64, y: f64, z: f64,
    look_x: f64, look_y: f64, look_z: f64, vel_x: f64, vel_y: f64, vel_z: f64) {
    let Some(engine) = engine(engine_ptr) else { return; };
    if let Ok(mut scheduler) = engine.scheduler.lock() {
        scheduler.set_camera_motion(x, y, z, look_x, look_y, look_z, vel_x, vel_y, vel_z);
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_report_frame_time(engine_ptr: *mut Engine, frame_ms: f64, target_frame_ms: f64) -> u32 {
    let Some(engine) = engine(engine_ptr) else { return 1; };
    match engine.scheduler.lock() {
        Ok(mut s) => { s.report_frame_time_ms(frame_ms, target_frame_ms); s.recommended_batch() }
        Err(_) => 1,
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_set_pacing_limits(engine_ptr: *mut Engine, max_batch: u32, max_upload_budget_bytes: u32) {
    let Some(engine) = engine(engine_ptr) else { return; };
    if let Ok(mut s) = engine.scheduler.lock() {
        let profile = engine.profile.load(std::sync::atomic::Ordering::Relaxed);
        s.set_profile_pacing(profile, max_batch, max_upload_budget_bytes as usize);
    }
}

/// Returns 1 when a redstone rebuild mark should pass, 0 when it is folded into a recent mark
/// for the same section, or -1 for a null engine.
#[no_mangle]
pub extern "C" fn fcr_redstone_observe(engine_ptr: *mut Engine, section_key: u64,
    now_nanos: u64, window_nanos: u64) -> i32 {
    let Some(engine) = engine(engine_ptr) else { return -1; };
    match engine.redstone.lock() {
        Ok(mut table) => table.observe(section_key, now_nanos, window_nanos) as i32,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "C" fn fcr_redstone_reset(engine_ptr: *mut Engine) {
    let Some(engine) = engine(engine_ptr) else { return; };
    if let Ok(mut table) = engine.redstone.lock() {
        table.reset();
    }
}

#[no_mangle]
pub extern "C" fn fcr_redstone_stats(engine_ptr: *mut Engine, out_seen: *mut u64,
    out_coalesced: *mut u64, out_entries: *mut u32) -> i32 {
    let Some(engine) = engine(engine_ptr) else { return 0; };
    let Ok(table) = engine.redstone.lock() else { return 0; };
    let stats = table.stats();
    unsafe {
        if !out_seen.is_null() { *out_seen = stats.seen; }
        if !out_coalesced.is_null() { *out_coalesced = stats.coalesced; }
        if !out_entries.is_null() { *out_entries = stats.entries; }
    }
    1
}

#[no_mangle]
pub extern "C" fn fcr_sched_poll_batch(engine_ptr: *mut Engine, out_ids: *mut u64, out_recompile: *mut u32,
    max_count: u32, respect_budget: u32) -> u32 {
    let Some(engine) = engine(engine_ptr) else { return 0; };
    if out_ids.is_null() || out_recompile.is_null() || max_count == 0 { return 0; }
    let n = max_count as usize;
    let Ok(mut scheduler) = engine.scheduler.lock() else { return 0; };
    let ids = unsafe { std::slice::from_raw_parts_mut(out_ids, n) };
    let rec = unsafe { std::slice::from_raw_parts_mut(out_recompile, n) };
    scheduler.poll_batch(ids, rec, respect_budget != 0) as u32
}

#[no_mangle]
pub extern "C" fn fcr_sched_stats(engine_ptr: *mut Engine, out_queued: *mut u64, out_dedup: *mut u64,
    out_polled: *mut u64, out_recommended_batch: *mut u32, out_upload_budget_bytes: *mut u32,
    out_ewma_frame_ms: *mut f64) -> i32 {
    let Some(engine) = engine(engine_ptr) else { return 0; };
    let Ok(scheduler) = engine.scheduler.lock() else { return 0; };
    let st = scheduler.stats();
    unsafe {
        if !out_queued.is_null() { *out_queued = st.queued; }
        if !out_dedup.is_null() { *out_dedup = st.deduplicated; }
        if !out_polled.is_null() { *out_polled = st.polled; }
        if !out_recommended_batch.is_null() { *out_recommended_batch = st.recommended_batch; }
        if !out_upload_budget_bytes.is_null() { *out_upload_budget_bytes = st.upload_budget_bytes; }
        if !out_ewma_frame_ms.is_null() { *out_ewma_frame_ms = st.ewma_frame_ms; }
    }
    1
}

/// Empty/opaque section pre-filter. 0 = mesh, 1 = skip empty, 2 = skip fully opaque.
#[no_mangle]
pub extern "C" fn fcr_section_should_skip(opaque_words: *const u64, non_air_blocks: u32) -> u32 {
    if non_air_blocks == 0 { return 1; }
    if opaque_words.is_null() { return 0; }
    let words = unsafe { std::slice::from_raw_parts(opaque_words, crate::OPAQUE_WORDS) };
    if words.iter().all(|&w| w == u64::MAX) { 2 } else { 0 }
}

/// Sorts a contiguous index buffer far-to-near using one float distance key per quad.
/// `keys` has `count` f32 values; `indices` is both input and output (u32 quad indices).
/// The sort is in-place and performs no heap allocation. Returns `count`, or 0 on invalid input.
#[no_mangle]
pub extern "C" fn fcr_sort_translucent_quads(keys: *const f32, indices: *mut u32, count: u32) -> u32 {
    if keys.is_null() || indices.is_null() || count == 0 || count > 1_000_000 {
        return 0;
    }
    let total = count as usize;
    match catch_unwind(AssertUnwindSafe(|| {
        let key_slice = unsafe { std::slice::from_raw_parts(keys, total) };
        let index_slice = unsafe { std::slice::from_raw_parts_mut(indices, total) };
        let mut invalid = false;
        for &idx in index_slice.iter() {
            if idx as usize >= total || !key_slice[idx as usize].is_finite() {
                invalid = true;
                break;
            }
        }
        if invalid { return 0u32; }
        // Heapsort: deterministic, in-place, no allocation.
        fn sift_down(keys: &[f32], idx: &mut [u32], mut root: usize, end: usize) {
            loop {
                let mut child = root * 2 + 1;
                if child >= end { break; }
                if child + 1 < end && keys[idx[child] as usize] > keys[idx[child + 1] as usize] {
                    child += 1;
                }
                if keys[idx[root] as usize] <= keys[idx[child] as usize] { break; }
                idx.swap(root, child);
                root = child;
            }
        }
        // Min-heap by key, then pop to end => descending keys (far to near).
        for start in (0..total / 2).rev() {
            sift_down(key_slice, index_slice, start, total);
        }
        for end in (1..total).rev() {
            index_slice.swap(0, end);
            sift_down(key_slice, index_slice, 0, end);
        }
        count
    })) {
        Ok(value) => value,
        Err(_) => 0,
    }
}

// ---------------------------------------------------------------------------------------------
// FACP (ABI 6): Rust chunk-generation execution scheduler. Java submits primitive candidate
// batches (packed chunk pos, stage index, ticket level) and polls ordered intents; all
// scoring/dedup/cap decisions happen here. No generation math crosses this boundary.
// ---------------------------------------------------------------------------------------------

#[no_mangle]
pub extern "C" fn fcr_facp_configure(engine_ptr: *mut Engine, max_in_flight_cap: u32) {
    let Some(engine) = engine(engine_ptr) else { return; };
    if let Ok(mut facp) = engine.facp.lock() {
        facp.configure(max_in_flight_cap);
    }
}

/// Recommended static in-flight cap for the dispatcher, from CPU count, profile and the
/// caller's current frame EWMA. Pure policy helper (also usable without an engine state).
#[no_mangle]
pub extern "C" fn fcr_facp_recommend_cap(cores: u32, profile: u32, frame_ms: f64) -> u32 {
    crate::facp::FacpScheduler::recommend_cap(cores as usize, profile, frame_ms)
}

#[no_mangle]
pub extern "C" fn fcr_facp_set_player(engine_ptr: *mut Engine, x: f64, z: f64, vx: f64, vz: f64) {
    let Some(engine) = engine(engine_ptr) else { return; };
    if let Ok(mut facp) = engine.facp.lock() {
        facp.set_player(x, z, vx, vz);
    }
}

/// Submits `count` candidate intents. Returns how many were newly accepted
/// (duplicates and rejects are not counted).
#[no_mangle]
pub extern "C" fn fcr_facp_submit(engine_ptr: *mut Engine, positions: *const i64,
    stages: *const i32, ticket_levels: *const i32, count: u32) -> u32 {
    let Some(engine) = engine(engine_ptr) else { return 0; };
    if positions.is_null() || stages.is_null() || ticket_levels.is_null() || count == 0 {
        return 0;
    }
    let total = count as usize;
    let result = catch_unwind(AssertUnwindSafe(|| {
        let pos = unsafe { std::slice::from_raw_parts(positions, total) };
        let st = unsafe { std::slice::from_raw_parts(stages, total) };
        let tk = unsafe { std::slice::from_raw_parts(ticket_levels, total) };
        match engine.facp.lock() {
            Ok(mut facp) => facp.submit(pos, st, tk),
            Err(_) => 0,
        }
    }));
    result.unwrap_or(0)
}

/// Polls up to `max_count` best-scoring intents into the output buffers.
/// Returns how many intents were written.
#[no_mangle]
pub extern "C" fn fcr_facp_poll(engine_ptr: *mut Engine, out_positions: *mut i64,
    out_stages: *mut i32, max_count: u32) -> u32 {
    let Some(engine) = engine(engine_ptr) else { return 0; };
    if out_positions.is_null() || out_stages.is_null() || max_count == 0 {
        return 0;
    }
    let total = max_count as usize;
    let result = catch_unwind(AssertUnwindSafe(|| {
        let pos = unsafe { std::slice::from_raw_parts_mut(out_positions, total) };
        let st = unsafe { std::slice::from_raw_parts_mut(out_stages, total) };
        match engine.facp.lock() {
            Ok(mut facp) => facp.poll(max_count, pos, st),
            Err(_) => 0,
        }
    }));
    result.unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_facp_report_frame(engine_ptr: *mut Engine, frame_ms: f64) {
    let Some(engine) = engine(engine_ptr) else { return; };
    if let Ok(mut facp) = engine.facp.lock() {
        facp.report_frame(frame_ms);
    }
}

/// Invalidates all pending intents (world change). Stale entries are dropped on
/// next poll and counted in stats.
#[no_mangle]
pub extern "C" fn fcr_facp_reset(engine_ptr: *mut Engine) {
    let Some(engine) = engine(engine_ptr) else { return; };
    if let Ok(mut facp) = engine.facp.lock() {
        facp.reset();
    }
}

/// Writes [queued, submitted, deduped, polled, stale_dropped, rejected].
/// Returns 1 on success, 0 on invalid input.
#[no_mangle]
pub extern "C" fn fcr_facp_stats(engine_ptr: *mut Engine, out: *mut u64) -> i32 {
    let Some(engine) = engine(engine_ptr) else { return 0; };
    if out.is_null() {
        return 0;
    }
    let Ok(facp) = engine.facp.lock() else { return 0; };
    let st = facp.stats();
    let values = [st.queued, st.submitted, st.deduped, st.polled, st.stale_dropped, st.rejected];
    unsafe {
        for (i, value) in values.iter().enumerate() {
            *out.add(i) = *value;
        }
    }
    1
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn translucent_sort_orders_far_to_near() {
        let keys = [1.0f32, 9.0, 4.0, 16.0, 0.5, 2.0];
        let mut indices = [0u32, 1, 2, 3, 4, 5];
        assert_eq!(fcr_sort_translucent_quads(keys.as_ptr(), indices.as_mut_ptr(), 6), 6);
        assert_eq!(indices, [3, 1, 2, 5, 0, 4]);
    }

    #[test]
    fn translucent_sort_rejects_bad_input() {
        let keys = [1.0f32, f32::NAN];
        let mut indices = [0u32, 1];
        assert_eq!(fcr_sort_translucent_quads(keys.as_ptr(), indices.as_mut_ptr(), 2), 0);
        assert_eq!(fcr_sort_translucent_quads(std::ptr::null(), indices.as_mut_ptr(), 2), 0);
        assert_eq!(fcr_sort_translucent_quads(keys.as_ptr(), std::ptr::null_mut(), 2), 0);
        let mut bad = [0u32, 7];
        assert_eq!(fcr_sort_translucent_quads(keys.as_ptr(), bad.as_mut_ptr(), 2), 0);
    }
}
