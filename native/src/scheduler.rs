//! Native chunk task scheduler: priority queues, deduplication, zero-alloc camera re-keying,
//! look-ahead frustum weighting, batch polling, and adaptive frame-time backpressure.
//!
//! Works both standalone and as a zero-GC pacing layer alongside Sodium.

use std::cmp::Ordering;
use std::collections::{BinaryHeap, HashMap};

const DEFAULT_TARGET_FRAME_MS: f64 = crate::gpu::DEFAULT_TARGET_FRAME_MS;
const DEFAULT_MAX_BATCH: u32 = 16;
const MIN_BATCH: u32 = 1;
const DEFAULT_UPLOAD_BUDGET_BYTES: usize = 2 * 1024 * 1024; // 2 MiB / frame ceiling

#[derive(Clone, Copy, Debug)]
struct Entry {
    id: u64,
    score: f64,
    seq: u64,
    recompile: bool,
}

impl PartialEq for Entry {
    fn eq(&self, other: &Self) -> bool {
        self.id == other.id && self.seq == other.seq
    }
}
impl Eq for Entry {}

impl Ord for Entry {
    fn cmp(&self, other: &Self) -> Ordering {
        // BinaryHeap is a max-heap, so reverse for a min-heap by (score, sequence).
        other
            .score
            .total_cmp(&self.score)
            .then_with(|| other.seq.cmp(&self.seq))
    }
}
impl PartialOrd for Entry {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Clone, Copy)]
struct Pending {
    seq: u64,
    recompile: bool,
    x: i32,
    y: i32,
    z: i32,
}

#[derive(Clone, Copy, Debug, Default)]
pub struct SchedulerStats {
    pub queued: u64,
    pub deduplicated: u64,
    pub polled: u64,
    pub recommended_batch: u32,
    pub upload_budget_bytes: u32,
    pub ewma_frame_ms: f64,
}

pub struct Scheduler {
    initial: BinaryHeap<Entry>,
    recompile: BinaryHeap<Entry>,
    queued: HashMap<u64, Pending>,
    rekey_scratch: Vec<(u64, Pending)>,
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    look_x: f64,
    look_y: f64,
    look_z: f64,
    has_look: bool,
    camera_known: bool,
    rekey_sq: f64,
    max_quota: u32,
    quota: u32,
    next_seq: u64,
    deduplicated: u64,
    polled: u64,
    target_frame_ms: f64,
    ewma_frame_ms: f64,
    max_batch: u32,
    current_batch: u32,
    max_upload_budget_bytes: usize,
    current_upload_budget_bytes: usize,
}

impl Scheduler {
    pub fn new(recompile_quota: u32, rekey_distance_blocks: f64) -> Self {
        Scheduler {
            initial: BinaryHeap::new(),
            recompile: BinaryHeap::new(),
            queued: HashMap::new(),
            rekey_scratch: Vec::new(),
            cam_x: 0.0,
            cam_y: 0.0,
            cam_z: 0.0,
            look_x: 0.0,
            look_y: 0.0,
            look_z: 0.0,
            has_look: false,
            camera_known: false,
            rekey_sq: if rekey_distance_blocks > 0.0 {
                rekey_distance_blocks * rekey_distance_blocks
            } else {
                0.0
            },
            max_quota: recompile_quota,
            quota: recompile_quota,
            next_seq: 1,
            deduplicated: 0,
            polled: 0,
            target_frame_ms: DEFAULT_TARGET_FRAME_MS,
            ewma_frame_ms: 8.0,
            max_batch: DEFAULT_MAX_BATCH,
            current_batch: DEFAULT_MAX_BATCH,
            max_upload_budget_bytes: DEFAULT_UPLOAD_BUDGET_BYTES,
            current_upload_budget_bytes: DEFAULT_UPLOAD_BUDGET_BYTES,
        }
    }

    /// Computes priority score (lower is higher priority).
    /// When camera look/velocity direction is known, sections in front of the camera are
    /// prioritized ahead of sections behind it so newly visible chunks arrive first.
    #[inline]
    fn score(&self, x: i32, y: i32, z: i32) -> f64 {
        if !self.camera_known {
            return 0.0;
        }
        let dx = x as f64 + 0.5 - self.cam_x;
        let dy = y as f64 + 0.5 - self.cam_y;
        let dz = z as f64 + 0.5 - self.cam_z;
        let dist_sq = dx * dx + dy * dy + dz * dz;
        if !self.has_look || dist_sq < 1e-6 {
            return dist_sq;
        }
        let inv_dist = dist_sq.sqrt().recip();
        let dot = (dx * self.look_x + dy * self.look_y + dz * self.look_z) * inv_dist;
        // Front hemisphere (dot == 1.0) gets weight 0.35x; behind (dot == -1.0) gets 1.85x.
        let weight = 1.10 - 0.75 * dot.clamp(-1.0, 1.0);
        dist_sq * weight
    }

    /// Adds a task. Coordinates are block render-origin coordinates (like vanilla
    /// RenderSection.getRenderOrigin()). Returns false when deduplicated.
    pub fn add(&mut self, id: u64, x: i32, y: i32, z: i32, recompile: bool) -> bool {
        if self.queued.contains_key(&id) {
            self.deduplicated += 1;
            return false;
        }
        let seq = self.next_seq;
        self.next_seq += 1;
        let score = self.score(x, y, z);
        let entry = Entry {
            id,
            score,
            seq,
            recompile,
        };
        if recompile {
            self.recompile.push(entry);
        } else {
            self.initial.push(entry);
        }
        self.queued.insert(
            id,
            Pending {
                seq,
                recompile,
                x,
                y,
                z,
            },
        );
        true
    }

    /// Removes a queued task (cancelled before poll). Lazy deletion in the heaps.
    pub fn remove(&mut self, id: u64) -> bool {
        self.queued.remove(&id).is_some()
    }

    pub fn set_camera(&mut self, x: f64, y: f64, z: f64) {
        if !x.is_finite() || !y.is_finite() || !z.is_finite() {
            return;
        }
        if !self.camera_known {
            self.cam_x = x;
            self.cam_y = y;
            self.cam_z = z;
            self.camera_known = true;
            self.rekey();
            return;
        }
        let dx = x - self.cam_x;
        let dy = y - self.cam_y;
        let dz = z - self.cam_z;
        if self.rekey_sq <= 0.0 || dx * dx + dy * dy + dz * dz >= self.rekey_sq {
            self.cam_x = x;
            self.cam_y = y;
            self.cam_z = z;
            self.rekey();
        }
    }

    /// Updates camera position, forward look direction, and velocity for look-ahead prioritization.
    /// Zero-allocation rekey runs only when position or direction changes meaningfully.
    pub fn set_camera_motion(
        &mut self,
        x: f64,
        y: f64,
        z: f64,
        look_x: f64,
        look_y: f64,
        look_z: f64,
        vel_x: f64,
        vel_y: f64,
        vel_z: f64,
    ) {
        if !x.is_finite() || !y.is_finite() || !z.is_finite() {
            return;
        }
        let mut dir_x = look_x;
        let mut dir_y = look_y;
        let mut dir_z = look_z;
        if vel_x.is_finite() && vel_y.is_finite() && vel_z.is_finite() {
            dir_x += vel_x * 2.0;
            dir_y += vel_y * 2.0;
            dir_z += vel_z * 2.0;
        }
        let len_sq = dir_x * dir_x + dir_y * dir_y + dir_z * dir_z;
        let mut dir_changed = false;
        if len_sq > 1e-6 {
            let inv = len_sq.sqrt().recip();
            let nx = dir_x * inv;
            let ny = dir_y * inv;
            let nz = dir_z * inv;
            let dot = nx * self.look_x + ny * self.look_y + nz * self.look_z;
            if !self.has_look || dot < 0.96 {
                self.look_x = nx;
                self.look_y = ny;
                self.look_z = nz;
                self.has_look = true;
                dir_changed = true;
            }
        }
        if !self.camera_known {
            self.cam_x = x;
            self.cam_y = y;
            self.cam_z = z;
            self.camera_known = true;
            self.rekey();
            return;
        }
        let dx = x - self.cam_x;
        let dy = y - self.cam_y;
        let dz = z - self.cam_z;
        if dir_changed || self.rekey_sq <= 0.0 || dx * dx + dy * dy + dz * dz >= self.rekey_sq {
            self.cam_x = x;
            self.cam_y = y;
            self.cam_z = z;
            self.rekey();
        }
    }

    /// Feeds the latest frame duration (ms) to dynamically adjust batch size and upload budget
    /// so chunk bursts do not spike 1% low frame times.
    pub fn report_frame_time_ms(&mut self, frame_ms: f64, target_frame_ms: f64) {
        if !frame_ms.is_finite() || frame_ms <= 0.0 {
            return;
        }
        if target_frame_ms.is_finite() && target_frame_ms >= 2.0 {
            self.target_frame_ms = target_frame_ms;
        }
        // Fast attack on spikes (0.35), smooth decay on recovery (0.12).
        let alpha = if frame_ms > self.ewma_frame_ms { 0.35 } else { 0.12 };
        self.ewma_frame_ms += alpha * (frame_ms - self.ewma_frame_ms);

        let ratio = self.ewma_frame_ms / self.target_frame_ms;
        if ratio >= 1.15 {
            // Frame time over budget: aggressively cut chunk work this cycle.
            self.current_batch = MIN_BATCH;
            self.current_upload_budget_bytes = self.max_upload_budget_bytes / 8;
        } else if ratio >= 0.85 {
            // Approaching budget: taper down smoothly.
            self.current_batch = (self.max_batch / 2).max(MIN_BATCH);
            self.current_upload_budget_bytes = self.max_upload_budget_bytes / 3;
        } else if ratio >= 0.65 {
            self.current_batch = ((self.max_batch * 3) / 4).max(MIN_BATCH);
            self.current_upload_budget_bytes = (self.max_upload_budget_bytes * 2) / 3;
        } else {
            self.current_batch = self.max_batch;
            self.current_upload_budget_bytes = self.max_upload_budget_bytes;
        }
    }

    pub fn set_pacing_limits(&mut self, max_batch: u32, max_upload_budget_bytes: usize) {
        self.max_batch = max_batch.max(MIN_BATCH);
        self.current_batch = self.current_batch.min(self.max_batch).max(MIN_BATCH);
        self.max_upload_budget_bytes = max_upload_budget_bytes.max(16 * 1024);
        self.current_upload_budget_bytes = self
            .current_upload_budget_bytes
            .min(self.max_upload_budget_bytes);
    }

    /// Applies the profile's GPU-safe upload ceiling on top of the configured budget.
    pub fn set_profile_pacing(&mut self, profile: u32, max_batch: u32, max_upload_budget_bytes: usize) {
        let safe_upload = crate::gpu::upload_budget_bytes(profile, max_upload_budget_bytes);
        self.set_pacing_limits(max_batch, safe_upload);
    }

    #[inline]
    pub fn recommended_batch(&self) -> u32 {
        self.current_batch
    }

    #[inline]
    pub fn upload_budget_bytes(&self) -> usize {
        self.current_upload_budget_bytes
    }

    /// Zero-allocation heap rekey using the reusable `rekey_scratch` buffer.
    fn rekey(&mut self) {
        self.initial.clear();
        self.recompile.clear();
        self.rekey_scratch.clear();
        self.rekey_scratch.extend(self.queued.iter().map(|(&id, &p)| (id, p)));
        for i in 0..self.rekey_scratch.len() {
            let (id, pending) = self.rekey_scratch[i];
            let score = self.score(pending.x, pending.y, pending.z);
            let entry = Entry {
                id,
                score,
                seq: pending.seq,
                recompile: pending.recompile,
            };
            if pending.recompile {
                self.recompile.push(entry);
            } else {
                self.initial.push(entry);
            }
        }
    }

    fn prune(&mut self, recompile: bool) {
        loop {
            let heap = if recompile {
                &self.recompile
            } else {
                &self.initial
            };
            let Some(top) = heap.peek() else { break };
            let stale = match self.queued.get(&top.id) {
                Some(p) => p.seq != top.seq || p.recompile != recompile,
                None => true,
            };
            if !stale {
                break;
            }
            let heap = if recompile {
                &mut self.recompile
            } else {
                &mut self.initial
            };
            heap.pop();
        }
    }

    pub fn poll(&mut self) -> Option<(u64, bool)> {
        self.prune(false);
        self.prune(true);
        let best_initial = self.initial.peek().copied();
        let best_recompile = self.recompile.peek().copied();
        let choose_recompile = match (best_initial, best_recompile) {
            (None, Some(_)) => true,
            (Some(_), Some(rec)) => {
                let init = best_initial.unwrap();
                self.quota > 0 && rec.score < init.score
            }
            _ => false,
        };
        let chosen = if choose_recompile {
            self.quota = self.quota.saturating_sub(1);
            self.recompile.pop()?
        } else {
            self.quota = self.max_quota;
            self.initial.pop()?
        };
        self.queued.remove(&chosen.id);
        self.polled += 1;
        Some((chosen.id, chosen.recompile))
    }

    /// Polls up to `min(max_count, recommended_batch)` tasks in a single call to minimize FFM
    /// boundary overhead.
    pub fn poll_batch(&mut self, out_ids: &mut [u64], out_recompile: &mut [u32], respect_budget: bool) -> usize {
        let cap = out_ids.len().min(out_recompile.len());
        let limit = if respect_budget {
            cap.min(self.current_batch as usize)
        } else {
            cap
        };
        let mut count = 0usize;
        while count < limit {
            let Some((id, recompile)) = self.poll() else {
                break;
            };
            out_ids[count] = id;
            out_recompile[count] = recompile as u32;
            count += 1;
        }
        count
    }

    pub fn stats(&self) -> SchedulerStats {
        SchedulerStats {
            queued: self.queued.len() as u64,
            deduplicated: self.deduplicated,
            polled: self.polled,
            recommended_batch: self.current_batch,
            upload_budget_bytes: self.current_upload_budget_bytes.min(u32::MAX as usize) as u32,
            ewma_frame_ms: self.ewma_frame_ms,
        }
    }

    pub fn size(&self) -> usize {
        self.queued.len()
    }

    pub fn clear(&mut self) -> Vec<u64> {
        let ids: Vec<u64> = self.queued.keys().copied().collect();
        self.queued.clear();
        self.initial.clear();
        self.recompile.clear();
        self.rekey_scratch.clear();
        self.quota = self.max_quota;
        ids
    }

    #[allow(dead_code)]
    pub fn deduplicated(&self) -> u64 {
        self.deduplicated
    }

    #[allow(dead_code)]
    pub fn polled(&self) -> u64 {
        self.polled
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nearest_initial_first_and_dedup() {
        let mut s = Scheduler::new(4, 0.0);
        s.set_camera(0.0, 0.0, 0.0);
        assert!(s.add(1, 10, 0, 0, false));
        assert!(s.add(2, 1, 0, 0, false));
        assert!(!s.add(2, 1, 0, 0, false));
        assert_eq!(s.size(), 2);
        assert_eq!(s.poll(), Some((2, false)));
        assert_eq!(s.poll(), Some((1, false)));
        assert_eq!(s.poll(), None);
    }

    #[test]
    fn recompile_quota_limits_to_shared_slots() {
        let mut s = Scheduler::new(1, 0.0);
        s.set_camera(0.0, 0.0, 0.0);
        s.add(10, 20, 0, 0, false);
        s.add(20, 1, 0, 0, true);
        s.add(21, 2, 0, 0, true);
        assert_eq!(s.poll(), Some((20, true)));
        assert_eq!(s.poll(), Some((10, false)));
        assert_eq!(s.poll(), Some((21, true)));
        assert_eq!(s.poll(), None);
    }

    #[test]
    fn remove_and_clear_drop_pending() {
        let mut s = Scheduler::new(2, 8.0);
        s.add(1, 0, 0, 0, false);
        s.add(2, 0, 0, 0, true);
        assert!(s.remove(1));
        assert!(!s.remove(1));
        assert_eq!(s.poll(), Some((2, true)));
        s.add(3, 0, 0, 0, false);
        assert_eq!(s.clear(), vec![3]);
        assert_eq!(s.size(), 0);
    }

    #[test]
    fn look_ahead_prioritizes_sections_in_front() {
        let mut s = Scheduler::new(2, 0.0);
        s.set_camera_motion(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        // Same distance (16 blocks), id 1 is behind (-X), id 2 is ahead (+X).
        s.add(1, -16, 0, 0, false);
        s.add(2, 16, 0, 0, false);
        assert_eq!(s.poll(), Some((2, false)));
        assert_eq!(s.poll(), Some((1, false)));
    }

    #[test]
    fn frame_time_backpressure_throttles_batch() {
        let mut s = Scheduler::new(2, 0.0);
        s.set_pacing_limits(12, 1024 * 1024);
        // Spike frame time well above 16 ms target.
        for _ in 0..8 {
            s.report_frame_time_ms(32.0, 16.0);
        }
        assert_eq!(s.recommended_batch(), MIN_BATCH);
        assert!(s.upload_budget_bytes() < 256 * 1024);

        let mut ids = [0u64; 8];
        let mut rec = [0u32; 8];
        for i in 0..5 {
            s.add(i + 1, i as i32 * 4, 0, 0, false);
        }
        let polled = s.poll_batch(&mut ids, &mut rec, true);
        assert_eq!(polled, MIN_BATCH as usize);
    }
}
