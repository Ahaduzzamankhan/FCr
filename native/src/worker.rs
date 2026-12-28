//! Worker-pool sizing policy. The thread pool itself lives in the crate root; this policy is
//! shared by visibility batches and by the native chunk pipeline.

pub fn threads_for_batch(profile: u32, available: usize, max_workers: usize, jobs: usize) -> usize {
    if jobs <= 1 {
        return 1;
    }
    let cap = match profile {
        2 => 1,                               // max efficiency: caller thread only
        1 => max_workers,                     // max speed: up to worker pool
        _ => ((available + 1) / 2).clamp(1, max_workers), // balanced: half the cores
    };
    cap.min(jobs).min(max_workers.max(1))
}
