//! Native chunk task scheduler: priority queues, deduplication and camera re-keying.
//!
//! The scheduling policy is the vanilla selection rule used by the former Java scheduler:
//! nearest initial compile first, recompile quota, insertion-order tie break.

use std::cmp::Ordering;
use std::collections::{BinaryHeap, HashMap};

#[derive(Clone, Copy, Debug)]
struct Entry {
    id: u64,
    dist: f64,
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
        // BinaryHeap is a max-heap, so reverse for a min-heap by (distance, sequence).
        other
            .dist
            .total_cmp(&self.dist)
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

pub struct Scheduler {
    initial: BinaryHeap<Entry>,
    recompile: BinaryHeap<Entry>,
    queued: HashMap<u64, Pending>,
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    camera_known: bool,
    rekey_sq: f64,
    max_quota: u32,
    quota: u32,
    next_seq: u64,
    deduplicated: u64,
    polled: u64,
}

impl Scheduler {
    pub fn new(recompile_quota: u32, rekey_distance_blocks: f64) -> Self {
        Scheduler {
            initial: BinaryHeap::new(),
            recompile: BinaryHeap::new(),
            queued: HashMap::new(),
            cam_x: 0.0,
            cam_y: 0.0,
            cam_z: 0.0,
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
        }
    }

    #[inline]
    fn distance(&self, x: i32, y: i32, z: i32) -> f64 {
        if !self.camera_known {
            return 0.0;
        }
        let cx = x as f64 + 0.5 - self.cam_x;
        let cy = y as f64 + 0.5 - self.cam_y;
        let cz = z as f64 + 0.5 - self.cam_z;
        cx * cx + cy * cy + cz * cz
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
        let dist = self.distance(x, y, z);
        let entry = Entry {
            id,
            dist,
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

    fn rekey(&mut self) {
        self.initial.clear();
        self.recompile.clear();
        let entries: Vec<(u64, Pending)> = self.queued.iter().map(|(&id, &p)| (id, p)).collect();
        for (id, pending) in entries {
            let dist = self.distance(pending.x, pending.y, pending.z);
            let entry = Entry {
                id,
                dist,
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
                self.quota > 0 && rec.dist < init.dist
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

    pub fn size(&self) -> usize {
        self.queued.len()
    }

    pub fn clear(&mut self) -> Vec<u64> {
        let ids: Vec<u64> = self.queued.keys().copied().collect();
        self.queued.clear();
        self.initial.clear();
        self.recompile.clear();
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
        // quota 1: first poll may take the closest recompile, then one initial resets quota.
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
}
