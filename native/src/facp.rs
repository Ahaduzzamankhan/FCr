//! FACP — Rust chunk-generation execution scheduler.
//!
//! FACP optimizes *how* vanilla generation tasks are dispatched (order, concurrency,
//! dedup), never *what* gets generated: stage algorithms stay in Java, results are
//! bit-identical to vanilla. This module owns priority scoring, duplicate suppression,
//! generation-tagged invalidation, and adaptive in-flight caps — all on primitive
//! packed chunk positions, with hard memory bounds.
//!
//! Stage indices mirror vanilla `ChunkStatus` registration order (verified against the
//! 26.4.1 decompile): EMPTY, STRUCTURE_STARTS, STRUCTURE_REFERENCES, NOISE_BIOMES,
//! BIOMES, TERRAIN, FEATURES, INITIALIZE_LIGHT, LIGHT, SPAWN, FULL.

use std::collections::HashMap;

pub const STAGE_COUNT: usize = 11;

/// Dispatch urgency per stage. Late stages for a chunk the player is approaching
/// outrank early stages for distant chunks; TERRAIN/LIGHT get a near-chunk boost in
/// `score` so visible terrain appears first while FEATURES detail fills in after.
const URGENCY: [f64; STAGE_COUNT] = [
    1.0, // EMPTY
    2.0, // STRUCTURE_STARTS
    3.0, // STRUCTURE_REFERENCES
    2.5, // NOISE_BIOMES
    3.5, // BIOMES
    8.0, // TERRAIN
    6.0, // FEATURES
    7.0, // INITIALIZE_LIGHT
    9.0, // LIGHT
    9.5, // SPAWN
    4.0, // FULL
];

/// Relative CPU cost class per stage (0 cheap, 1 standard, 2 heavy). Heavy stages get
/// a smaller share of the in-flight budget under frame pressure.
const COST_CLASS: [u8; STAGE_COUNT] = [
    0, // EMPTY
    1, // STRUCTURE_STARTS
    2, // STRUCTURE_REFERENCES
    1, // NOISE_BIOMES
    0, // BIOMES
    2, // TERRAIN
    2, // FEATURES
    1, // INITIALIZE_LIGHT
    1, // LIGHT
    0, // SPAWN
    0, // FULL
];

const MAX_ENTRIES: usize = 8192;
const DEFAULT_MAX_IN_FLIGHT: u32 = 32;
const TARGET_FRAME_MS: f64 = 16.0;

#[derive(Clone, Copy)]
struct Pending {
    seq: u64,
    generation: u64,
    stage: usize,
    x: i32,
    z: i32,
    ticket_level: i32,
}

#[derive(Default, Clone, Copy)]
pub struct FacpStats {
    pub queued: u64,
    pub submitted: u64,
    pub deduped: u64,
    pub polled: u64,
    pub stale_dropped: u64,
    pub rejected: u64,
}

pub struct FacpScheduler {
    entries: HashMap<u64, Pending>,
    generation: u64,
    seq: u64,
    player_x: f64,
    player_z: f64,
    vel_x: f64,
    vel_z: f64,
    has_player: bool,
    frame_ewma_ms: f64,
    max_in_flight_cap: u32,
    stats: FacpStats,
}

impl Default for FacpScheduler {
    fn default() -> Self {
        FacpScheduler {
            entries: HashMap::new(),
            generation: 1,
            seq: 0,
            player_x: 0.0,
            player_z: 0.0,
            vel_x: 0.0,
            vel_z: 0.0,
            has_player: false,
            frame_ewma_ms: 8.0,
            max_in_flight_cap: DEFAULT_MAX_IN_FLIGHT,
            stats: FacpStats::default(),
        }
    }
}

/// Packed key for one (chunk position, stage) intent. `packed` is vanilla
/// `ChunkPos.asLong` layout (x in high 32 bits, z in low 32 bits).
fn key(packed: i64, stage: usize) -> u64 {
    ((packed as u64) << 4) | (stage as u64 & 0xF)
}

fn unpack(packed: i64) -> (i32, i32) {
    ((packed >> 32) as i32, packed as i32)
}

impl FacpScheduler {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn configure(&mut self, max_in_flight_cap: u32) {
        self.max_in_flight_cap = max_in_flight_cap.max(1).min(1024);
    }

    pub fn set_player(&mut self, x: f64, z: f64, vx: f64, vz: f64) {
        self.player_x = x;
        self.player_z = z;
        self.vel_x = vx;
        self.vel_z = vz;
        self.has_player = x.is_finite() && z.is_finite();
    }

    pub fn report_frame(&mut self, frame_ms: f64) {
        if !frame_ms.is_finite() || frame_ms <= 0.0 {
            return;
        }
        let current = self.frame_ewma_ms;
        let alpha = if frame_ms > current { 0.35 } else { 0.12 };
        self.frame_ewma_ms = current + alpha * (frame_ms - current);
    }

    /// In-flight budget right now: the configured cap scaled by frame pressure.
    /// Heavy stages do not get a separate allowance yet (stage-cost shaping is a
    /// later refinement); the cap curve mirrors SodiumChunkPacer's.
    pub fn allowed_in_flight(&self) -> u32 {
        let base = self.max_in_flight_cap.max(1);
        let ratio = self.frame_ewma_ms / TARGET_FRAME_MS;
        if ratio >= 1.15 {
            (base / 4).max(1)
        } else if ratio >= 0.85 {
            (base / 2).max(1)
        } else if ratio >= 0.65 {
            (base * 3 / 4).max(1)
        } else {
            base
        }
    }

    /// Recommended static in-flight cap from CPU/profile/frame pressure, for the
    /// dispatcher's own cap field. Roughly 8 chunks in flight per budgeted worker,
    /// pressure-scaled, clamped to [4, 256].
    pub fn recommend_cap(available_cpus: usize, profile: u32, frame_ms: f64) -> u32 {
        let workers = crate::cpu::recommended_workers(available_cpus, profile) as u64;
        let mut cap = (workers * 8).clamp(4, 256) as u32;
        let ratio = if frame_ms.is_finite() && frame_ms > 0.0 {
            frame_ms / TARGET_FRAME_MS
        } else {
            0.5
        };
        if ratio >= 1.15 {
            cap = (cap / 4).max(1);
        } else if ratio >= 0.85 {
            cap = (cap / 2).max(1);
        } else if ratio >= 0.65 {
            cap = (cap * 3 / 4).max(1);
        }
        cap.clamp(1, 256)
    }

    fn score(&self, pending: &Pending) -> f64 {
        let urgency = URGENCY[pending.stage];
        let mut score = urgency * 100.0 - (pending.ticket_level as f64) * 10.0;
        if self.has_player {
            let dx = (f64::from(pending.x) * 16.0 + 8.0) - self.player_x;
            let dz = (f64::from(pending.z) * 16.0 + 8.0) - self.player_z;
            let dist_chunks = (dx * dx + dz * dz).sqrt() / 16.0;
            score -= dist_chunks * 4.0;
            // Terrain-first fast lane: near terrain/light stages jump the queue so
            // visible ground appears promptly; detail stages fill in behind them.
            if dist_chunks < 6.0 && (pending.stage == 5 || pending.stage == 8) {
                score += 50.0;
            }
            // Look-ahead: chunks along the velocity vector score higher.
            let speed = (self.vel_x * self.vel_x + self.vel_z * self.vel_z).sqrt();
            if speed > 0.5 && dist_chunks > 0.01 {
                let dot = (dx * self.vel_x + dz * self.vel_z) / (dist_chunks * 16.0 * speed);
                score += dot.clamp(-1.0, 1.0) * 30.0;
            }
        }
        // Heavy stages yield slightly under pressure so cheap stages keep flowing.
        let pressure = self.frame_ewma_ms / TARGET_FRAME_MS;
        if pressure > 0.85 {
            score -= f64::from(COST_CLASS[pending.stage]) * 5.0;
        }
        score
    }

    /// Submits candidate (packed chunk pos, stage, ticket level) triples.
    /// Returns how many were newly accepted (duplicates/rejects not counted).
    pub fn submit(&mut self, packed_positions: &[i64], stages: &[i32], ticket_levels: &[i32]) -> u32 {
        let n = packed_positions
            .len()
            .min(stages.len())
            .min(ticket_levels.len());
        let mut accepted = 0u32;
        for i in 0..n {
            self.stats.submitted += 1;
            let stage = stages[i];
            if !(0..STAGE_COUNT as i32).contains(&stage) {
                self.stats.rejected += 1;
                continue;
            }
            let k = key(packed_positions[i], stage as usize);
            if self.entries.contains_key(&k) {
                self.stats.deduped += 1;
                continue;
            }
            if self.entries.len() >= MAX_ENTRIES {
                self.stats.rejected += 1;
                continue;
            }
            self.seq += 1;
            let (x, z) = unpack(packed_positions[i]);
            self.entries.insert(
                k,
                Pending {
                    seq: self.seq,
                    generation: self.generation,
                    stage: stage as usize,
                    x,
                    z,
                    ticket_level: ticket_levels[i],
                },
            );
            accepted += 1;
        }
        self.stats.queued = self.entries.len() as u64;
        accepted
    }

    /// Polls up to `max_count` best-scoring pending intents (also bounded by the
    /// adaptive in-flight budget). Stale-generation entries are dropped and counted.
    pub fn poll(&mut self, max_count: u32, out_positions: &mut [i64], out_stages: &mut [i32]) -> u32 {
        let allowed = (max_count.min(self.allowed_in_flight())) as usize;
        if allowed == 0 || out_positions.is_empty() || out_stages.is_empty() {
            return 0;
        }
        let limit = allowed.min(out_positions.len()).min(out_stages.len());
        // Drop stale generations first (world changed / reset since submit).
        let generation = self.generation;
        let before = self.entries.len();
        self.entries.retain(|_, p| p.generation == generation);
        self.stats.stale_dropped += (before - self.entries.len()) as u64;
        if self.entries.is_empty() {
            self.stats.queued = 0;
            return 0;
        }
        let mut scored: Vec<(u64, f64, u64)> = self
            .entries
            .iter()
            .map(|(k, p)| (*k, self.score(p), p.seq))
            .collect();
        scored.sort_by(|a, b| b.1.total_cmp(&a.1).then_with(|| a.2.cmp(&b.2)));
        let mut written = 0usize;
        for (k, _, _) in scored.into_iter().take(limit) {
            if let Some(p) = self.entries.remove(&k) {
                out_positions[written] = ((p.x as i64) << 32) | (p.z as u64 & 0xFFFF_FFFF) as i64;
                out_stages[written] = p.stage as i32;
                written += 1;
            }
        }
        self.stats.polled += written as u64;
        self.stats.queued = self.entries.len() as u64;
        written as u32
    }

    /// Invalidates all pending intents (world change / shutdown). Entries are
    /// dropped lazily on next poll and counted as stale.
    pub fn reset(&mut self) {
        self.generation = self.generation.wrapping_add(1).max(1);
    }

    pub fn stats(&self) -> FacpStats {
        let mut s = self.stats;
        s.queued = self.entries.len() as u64;
        s
    }

    pub fn queued(&self) -> u64 {
        self.entries.len() as u64
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn packed(x: i32, z: i32) -> i64 {
        ((x as i64) << 32) | (z as u64 & 0xFFFF_FFFF) as i64
    }

    #[test]
    fn dedup_rejects_duplicate_pos_stage() {
        let mut s = FacpScheduler::new();
        let pos = [packed(1, 2)];
        assert_eq!(s.submit(&pos, &[5], &[0]), 1);
        assert_eq!(s.submit(&pos, &[5], &[0]), 0);
        assert_eq!(s.submit(&pos, &[6], &[0]), 1, "different stage is a different intent");
        assert_eq!(s.stats().deduped, 1);
    }

    #[test]
    fn near_lookahead_outranks_far() {
        let mut s = FacpScheduler::new();
        s.set_player(8.0, 8.0, 10.0, 0.0); // moving +x
        let near_ahead = packed(3, 0);
        let far_behind = packed(-10, 0);
        assert_eq!(s.submit(&[far_behind, near_ahead], &[5, 5], &[0, 0]), 2);
        let mut out_pos = [0i64; 2];
        let mut out_stage = [0i32; 2];
        assert_eq!(s.poll(2, &mut out_pos, &mut out_stage), 2);
        assert_eq!(out_pos[0], near_ahead, "near+ahead terrain first");
    }

    #[test]
    fn reset_invalidates_pending() {
        let mut s = FacpScheduler::new();
        assert_eq!(s.submit(&[packed(0, 0)], &[5], &[0]), 1);
        s.reset();
        let mut out_pos = [0i64; 4];
        let mut out_stage = [0i32; 4];
        assert_eq!(s.poll(4, &mut out_pos, &mut out_stage), 0);
        assert_eq!(s.stats().stale_dropped, 1);
        // After reset, resubmission works under the new generation.
        assert_eq!(s.submit(&[packed(0, 0)], &[5], &[0]), 1);
        assert_eq!(s.poll(4, &mut out_pos, &mut out_stage), 1);
    }

    #[test]
    fn frame_pressure_shrinks_poll_budget() {
        let mut s = FacpScheduler::new();
        s.configure(32);
        for i in 0..20 {
            s.submit(&[packed(i, 0)], &[5], &[0]);
        }
        let mut out_pos = [0i64; 32];
        let mut out_stage = [0i32; 32];
        assert_eq!(s.poll(32, &mut out_pos, &mut out_stage), 20, "cheap frames: full budget");
        for i in 0..20 {
            s.submit(&[packed(i, 1)], &[5], &[0]);
        }
        for _ in 0..30 {
            s.report_frame(48.0);
        }
        let allowed = s.poll(32, &mut out_pos, &mut out_stage);
        assert!(allowed <= 8, "pressured frames: budget quartered, got {allowed}");
    }

    #[test]
    fn recommend_cap_scales_and_clamps() {
        assert_eq!(FacpScheduler::recommend_cap(4, 0, 8.0), 24); // 3 workers * 8
        assert_eq!(FacpScheduler::recommend_cap(4, 1, 8.0), 32); // 4 workers * 8
        assert_eq!(FacpScheduler::recommend_cap(64, 1, 8.0), 256); // clamped
        assert_eq!(FacpScheduler::recommend_cap(4, 1, 48.0), 8); // pressure /4
        assert_eq!(FacpScheduler::recommend_cap(1, 2, 8.0), 8); // caller-thread floor 1*8
    }

    #[test]
    fn invalid_stage_rejected() {
        let mut s = FacpScheduler::new();
        assert_eq!(s.submit(&[packed(0, 0)], &[11], &[0]), 0);
        assert_eq!(s.submit(&[packed(0, 0)], &[-1], &[0]), 0);
        assert_eq!(s.stats().rejected, 2);
    }
}
