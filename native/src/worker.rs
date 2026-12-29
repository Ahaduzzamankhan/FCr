
use crate::cpu;

pub fn threads_for_batch(profile: u32, available: usize, max_workers: usize, jobs: usize) -> usize {
    if jobs <= 1 {
        return 1;
    }
    let cap = cpu::recommended_workers(available, profile)
        .min(max_workers.max(1))
        .min(jobs);
    cap.max(1)
}
