use std::collections::HashMap;

pub const STAGE_COUNT: usize = 11;

const URGENCY: [f64; STAGE_COUNT] = [1.0, 2.0, 3.0, 2.5, 3.5, 8.0, 6.0, 7.0, 9.0, 9.5, 4.0];

const COST_CLASS: [u8; STAGE_COUNT] = [0, 1, 2, 1, 0, 2, 2, 1, 1, 0, 0];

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
    scored_scratch: Vec<(u64, f64, u64)>,
    generation: u64,
    seq: u64,
    player_x: f64,
    player_z: f64,
    vel_x: f64,
    vel_z: f64,
    has_player: bool,
    has_stale: bool,
    frame_ewma_ms: f64,
    max_in_flight_cap: u32,
    loading_mode: u32,
    stats: FacpStats,
}

impl Default for FacpScheduler {
    fn default() -> Self {
        FacpScheduler {
            entries: HashMap::with_capacity(512),
            scored_scratch: Vec::with_capacity(512),
            generation: 1,
            seq: 0,
            player_x: 0.0,
            player_z: 0.0,
            vel_x: 0.0,
            vel_z: 0.0,
            has_player: false,
            has_stale: false,
            frame_ewma_ms: 8.0,
            max_in_flight_cap: DEFAULT_MAX_IN_FLIGHT,
            loading_mode: 1,
            stats: FacpStats::default(),
        }
    }
}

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

    pub fn set_loading_mode(&mut self, mode: u32) {
        self.loading_mode = mode.min(2);
    }

    pub fn loading_mode(&self) -> u32 {
        self.loading_mode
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

    pub fn recommend_cap(available_cpus: usize, profile: u32, frame_ms: f64) -> u32 {
        let workers = crate::cpu::recommended_workers(available_cpus, profile) as u64;
        let max_server_safe = (available_cpus.saturating_sub(2)).max(1) as u64;
        let profile_limit = match profile {
            1 => (available_cpus / 2).clamp(6, 16) as u64,
            2 => 4,
            _ => (available_cpus / 2).clamp(4, 12) as u64,
        };
        let mut cap = workers.min(max_server_safe).clamp(1, profile_limit) as u32;
        let ratio = if frame_ms.is_finite() && frame_ms > 0.0 {
            frame_ms / TARGET_FRAME_MS
        } else {
            0.5
        };
        if ratio >= 1.15 {
            cap = (cap / 2).max(1);
        } else if ratio >= 0.85 {
            cap = cap.saturating_sub(1).max(1);
        }
        cap.clamp(1, profile_limit as u32)
    }

    #[inline]
    fn score_fast(
        pending: &Pending,
        has_player: bool,
        player_x: f64,
        player_z: f64,
        vel_x: f64,
        vel_z: f64,
        inv_speed: f64,
        pressured: bool,
        loading_mode: u32,
    ) -> f64 {
        let mut score = URGENCY[pending.stage] * 100.0 - (pending.ticket_level as f64) * 10.0;
        if has_player {
            let dx = (f64::from(pending.x) * 16.0 + 8.0) - player_x;
            let dz = (f64::from(pending.z) * 16.0 + 8.0) - player_z;
            let dist_sq = dx * dx + dz * dz;
            let dist_blocks = dist_sq.sqrt();
            let dist_chunks = dist_blocks * 0.0625;
            score -= dist_chunks * 4.0;
            if dist_chunks < 6.0 && (pending.stage == 5 || pending.stage == 8) {
                score += 50.0;
            }
            if loading_mode == 1 && inv_speed > 0.0 && dist_blocks > 0.16 {
                let dot = (dx * vel_x + dz * vel_z) * (inv_speed / dist_blocks);
                score += dot.clamp(-1.0, 1.0) * 30.0;
            }
        }
        if pressured && loading_mode != 2 {
            score -= f64::from(COST_CLASS[pending.stage]) * 5.0;
        }
        score
    }

    pub fn submit(
        &mut self,
        packed_positions: &[i64],
        stages: &[i32],
        ticket_levels: &[i32],
    ) -> u32 {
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

    pub fn poll(
        &mut self,
        max_count: u32,
        out_positions: &mut [i64],
        out_stages: &mut [i32],
    ) -> u32 {
        let allowed = (max_count.min(self.allowed_in_flight())) as usize;
        if allowed == 0
            || out_positions.is_empty()
            || out_stages.is_empty()
            || self.entries.is_empty()
        {
            return 0;
        }
        let limit = allowed.min(out_positions.len()).min(out_stages.len());
        if self.has_stale {
            let generation = self.generation;
            let before = self.entries.len();
            self.entries.retain(|_, p| p.generation == generation);
            self.stats.stale_dropped += (before - self.entries.len()) as u64;
            self.has_stale = false;
            if self.entries.is_empty() {
                self.stats.queued = 0;
                return 0;
            }
        }
        let has_player = self.has_player;
        let player_x = self.player_x;
        let player_z = self.player_z;
        let vel_x = self.vel_x;
        let vel_z = self.vel_z;
        let speed_sq = vel_x * vel_x + vel_z * vel_z;
        let inv_speed = if has_player && speed_sq > 0.25 {
            1.0 / speed_sq.sqrt()
        } else {
            0.0
        };
        let pressured = (self.frame_ewma_ms / TARGET_FRAME_MS) > 0.85;
        let loading_mode = self.loading_mode;

        if limit == 1 {
            let mut best_key = 0u64;
            let mut best_score = f64::NEG_INFINITY;
            let mut best_seq = u64::MAX;
            for (&k, p) in &self.entries {
                let s = Self::score_fast(
                    p, has_player, player_x, player_z, vel_x, vel_z, inv_speed, pressured, loading_mode,
                );
                if s > best_score || (s == best_score && p.seq < best_seq) {
                    best_key = k;
                    best_score = s;
                    best_seq = p.seq;
                }
            }
            if let Some(p) = self.entries.remove(&best_key) {
                out_positions[0] = ((p.x as i64) << 32) | (p.z as u64 & 0xFFFF_FFFF) as i64;
                out_stages[0] = p.stage as i32;
                self.stats.polled += 1;
                self.stats.queued = self.entries.len() as u64;
                return 1;
            }
            return 0;
        }

        self.scored_scratch.clear();
        self.scored_scratch.reserve(
            self.entries
                .len()
                .saturating_sub(self.scored_scratch.capacity()),
        );
        for (&k, p) in &self.entries {
            let s = Self::score_fast(
                p, has_player, player_x, player_z, vel_x, vel_z, inv_speed, pressured, loading_mode,
            );
            self.scored_scratch.push((k, s, p.seq));
        }
        let cmp = |a: &(u64, f64, u64), b: &(u64, f64, u64)| {
            b.1.total_cmp(&a.1).then_with(|| a.2.cmp(&b.2))
        };
        let take = limit.min(self.scored_scratch.len());
        if take < self.scored_scratch.len() {
            self.scored_scratch.select_nth_unstable_by(take - 1, cmp);
        }
        self.scored_scratch[..take].sort_unstable_by(cmp);
        let mut written = 0usize;
        for i in 0..take {
            let k = self.scored_scratch[i].0;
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

    pub fn reset(&mut self) {
        self.generation = self.generation.wrapping_add(1).max(1);
        self.has_stale = !self.entries.is_empty();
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
        assert_eq!(
            s.submit(&pos, &[6], &[0]),
            1,
            "different stage is a different intent"
        );
        assert_eq!(s.stats().deduped, 1);
    }

    #[test]
    fn near_lookahead_outranks_far() {
        let mut s = FacpScheduler::new();
        s.set_player(8.0, 8.0, 10.0, 0.0);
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
        assert_eq!(
            s.poll(32, &mut out_pos, &mut out_stage),
            20,
            "cheap frames: full budget"
        );
        for i in 0..20 {
            s.submit(&[packed(i, 1)], &[5], &[0]);
        }
        for _ in 0..30 {
            s.report_frame(48.0);
        }
        let allowed = s.poll(32, &mut out_pos, &mut out_stage);
        assert!(
            allowed <= 8,
            "pressured frames: budget quartered, got {allowed}"
        );
    }

    #[test]
    fn recommend_cap_scales_and_clamps() {
        assert_eq!(FacpScheduler::recommend_cap(4, 0, 8.0), 2);
        assert_eq!(FacpScheduler::recommend_cap(4, 1, 8.0), 2);
        assert_eq!(FacpScheduler::recommend_cap(16, 0, 8.0), 8);
        assert_eq!(FacpScheduler::recommend_cap(64, 1, 8.0), 16);
        assert_eq!(FacpScheduler::recommend_cap(4, 1, 48.0), 1);
        assert_eq!(FacpScheduler::recommend_cap(1, 2, 8.0), 1);
    }

    #[test]
    fn invalid_stage_rejected() {
        let mut s = FacpScheduler::new();
        assert_eq!(s.submit(&[packed(0, 0)], &[11], &[0]), 0);
        assert_eq!(s.submit(&[packed(0, 0)], &[-1], &[0]), 0);
        assert_eq!(s.stats().rejected, 2);
    }
}
