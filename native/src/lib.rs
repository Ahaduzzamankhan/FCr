//! FCR native chunk-preparation engine.
//!
//! Pure Rust standard library, C ABI, no JNI types. Java calls these functions through the
//! Foreign Function & Memory API (`java.lang.foreign`) with plain primitive arrays. No Java
//! object is moved into Rust: callers pass primitive buffers only, and Java keeps ownership of
//! the renderer, GPU resources and all Minecraft objects.
//!
//! The hot function is the section visibility resolve (same result as the vanilla flood fill).
//! A batch call spreads independent sections over an adaptive worker pool. Small batches and
//! single sections run inline on the calling thread, so no thread is woken without work.

use std::collections::VecDeque;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU32, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};

pub const ABI_VERSION: u32 = 1;
pub const GRID: usize = 16;
pub const CELLS: usize = GRID * GRID * GRID;
pub const FACINGS: usize = 6;
pub const OPAQUE_WORDS: usize = CELLS / 64;
pub const ALL_PAIRS: u64 = (1u64 << (FACINGS * FACINGS)) - 1;
const MIN_OPEN_FOR_ALL_VISIBLE: u32 = 256;
const X_STEP: usize = 1;
const Z_STEP: usize = 16;
const Y_STEP: usize = 256;
pub const BOUNDARY_LEN: usize = 1352;

const fn boundary_indices() -> [u16; BOUNDARY_LEN] {
    let mut indices = [0u16; BOUNDARY_LEN];
    let mut count = 0usize;
    let mut x = 0usize;
    while x < GRID {
        let mut y = 0usize;
        while y < GRID {
            let mut z = 0usize;
            while z < GRID {
                if x == 0 || x == GRID - 1 || y == 0 || y == GRID - 1 || z == 0 || z == GRID - 1 {
                    indices[count] = (x | (z << 4) | (y << 8)) as u16;
                    count += 1;
                }
                z += 1;
            }
            y += 1;
        }
        x += 1;
    }
    indices
}

static BOUNDARY: [u16; BOUNDARY_LEN] = boundary_indices();

/// Edge bit for one cell. Bit 0 DOWN, 1 UP, 2 NORTH, 3 SOUTH, 4 WEST, 5 EAST.
#[inline]
fn edge_mask(cell: usize) -> u32 {
    let mut mask = 0u32;
    let x = cell & 15;
    let y = (cell >> 8) & 15;
    let z = (cell >> 4) & 15;
    if x == 0 {
        mask |= 1 << 4;
    } else if x == 15 {
        mask |= 1 << 5;
    }
    if y == 0 {
        mask |= 1 << 0;
    } else if y == 15 {
        mask |= 1 << 1;
    }
    if z == 0 {
        mask |= 1 << 2;
    } else if z == 15 {
        mask |= 1 << 3;
    }
    mask
}

/// Reusable per-thread working memory: visited bitset and BFS queue.
struct Scratch {
    visited: [u64; OPAQUE_WORDS],
    queue: [u16; CELLS],
}

impl Scratch {
    fn new() -> Self {
        Scratch {
            visited: [0u64; OPAQUE_WORDS],
            queue: [0u16; CELLS],
        }
    }

    #[inline]
    fn is_visited(&self, cell: usize) -> bool {
        (self.visited[cell >> 6] & (1u64 << (cell & 63))) != 0
    }

    #[inline]
    fn set_visited(&mut self, cell: usize) {
        self.visited[cell >> 6] |= 1u64 << (cell & 63);
    }

    /// Resolves the 6x6 face visibility table from a 4096-cell opaque bitset.
    fn resolve(&mut self, opaque: &[u64; OPAQUE_WORDS], open_cells: u32) -> u64 {
        if open_cells >= CELLS as u32 - MIN_OPEN_FOR_ALL_VISIBLE {
            return ALL_PAIRS;
        }
        if open_cells == 0 {
            return 0;
        }
        self.visited = *opaque;
        let mut pair_mask = 0u64;
        for &start_raw in BOUNDARY.iter() {
            let start = start_raw as usize;
            if self.is_visited(start) {
                continue;
            }
            let mut edges = 0u32;
            self.set_visited(start);
            self.queue[0] = start_raw;
            let mut head = 0usize;
            let mut tail = 1usize;
            while head < tail {
                let cell = self.queue[head] as usize;
                head += 1;
                edges |= edge_mask(cell);
                let x = cell & 15;
                let z = (cell >> 4) & 15;
                let y = (cell >> 8) & 15;
                if y > 0 {
                    let n = cell - Y_STEP;
                    if !self.is_visited(n) {
                        self.set_visited(n);
                        self.queue[tail] = n as u16;
                        tail += 1;
                    }
                }
                if y < 15 {
                    let n = cell + Y_STEP;
                    if !self.is_visited(n) {
                        self.set_visited(n);
                        self.queue[tail] = n as u16;
                        tail += 1;
                    }
                }
                if z > 0 {
                    let n = cell - Z_STEP;
                    if !self.is_visited(n) {
                        self.set_visited(n);
                        self.queue[tail] = n as u16;
                        tail += 1;
                    }
                }
                if z < 15 {
                    let n = cell + Z_STEP;
                    if !self.is_visited(n) {
                        self.set_visited(n);
                        self.queue[tail] = n as u16;
                        tail += 1;
                    }
                }
                if x > 0 {
                    let n = cell - X_STEP;
                    if !self.is_visited(n) {
                        self.set_visited(n);
                        self.queue[tail] = n as u16;
                        tail += 1;
                    }
                }
                if x < 15 {
                    let n = cell + X_STEP;
                    if !self.is_visited(n) {
                        self.set_visited(n);
                        self.queue[tail] = n as u16;
                        tail += 1;
                    }
                }
            }
            for a in 0..FACINGS {
                if (edges & (1u32 << a)) == 0 {
                    continue;
                }
                for b in 0..FACINGS {
                    if (edges & (1u32 << b)) != 0 {
                        pair_mask |= 1u64 << (a + b * FACINGS);
                    }
                }
            }
        }
        pair_mask
    }
}

thread_local! {
    static THREAD_SCRATCH: std::cell::RefCell<Scratch> = std::cell::RefCell::new(Scratch::new());
}

#[inline]
fn resolve_inline(opaque: &[u64; OPAQUE_WORDS], open_cells: u32) -> u64 {
    THREAD_SCRATCH.with(|scratch| scratch.borrow_mut().resolve(opaque, open_cells))
}

/// One slice of a batch job. Pointers are primitive arrays owned by the Java caller, which keeps
/// them alive (pinned by the FFM downcall) until the batch function returns.
#[derive(Clone, Copy)]
struct Task {
    input: usize,
    open: usize,
    out: usize,
    start: usize,
    end: usize,
}

// SAFETY: the Java caller keeps every input and output array reachable and pinned for the full
// duration of the synchronous batch call. Slices never overlap and each worker only writes its
// own output range.
unsafe impl Send for Task {}

fn run_task(task: Task) {
    let input = task.input as *const u64;
    let open = task.open as *const u32;
    let out = task.out as *mut u64;
    for i in task.start..task.end {
        // SAFETY: bounds were checked by the caller: i < batches, arrays have batches entries.
        let words_ptr = unsafe { input.add(i * OPAQUE_WORDS) };
        let words_slice = unsafe { std::slice::from_raw_parts(words_ptr, OPAQUE_WORDS) };
        let mut words = [0u64; OPAQUE_WORDS];
        words.copy_from_slice(words_slice);
        let open_cells = unsafe { *open.add(i) };
        let pair_mask = resolve_inline(&words, open_cells);
        unsafe {
            *out.add(i) = pair_mask;
        }
    }
}

struct SlotState {
    task: Option<Task>,
    shutdown: bool,
}

struct Worker {
    slot: Arc<(Mutex<SlotState>, Condvar)>,
    handle: Option<JoinHandle<()>>,
}

struct Pool {
    workers: Vec<Worker>,
    pending: Arc<(Mutex<usize>, Condvar)>,
}

impl Pool {
    fn new(max_workers: usize) -> Pool {
        let pending = Arc::new((Mutex::new(0usize), Condvar::new()));
        let mut workers = Vec::with_capacity(max_workers);
        for index in 0..max_workers {
            let slot = Arc::new((
                Mutex::new(SlotState {
                    task: None,
                    shutdown: false,
                }),
                Condvar::new(),
            ));
            let worker_slot = Arc::clone(&slot);
            let worker_pending = Arc::clone(&pending);
            let handle = thread::Builder::new()
                .name(format!("fcr-native-worker-{index}"))
                .spawn(move || worker_loop(worker_slot, worker_pending))
                .ok();
            workers.push(Worker {
                slot,
                handle,
            });
        }
        Pool { workers, pending }
    }

    fn worker_count(&self) -> usize {
        self.workers.iter().filter(|w| w.handle.is_some()).count()
    }

    /// Runs `batches` tasks. `slice_count` slices are distributed: caller runs slice 0, helper
    /// workers run the rest. With one slice nothing is dispatched.
    fn run(&self, input: usize, open: usize, out: usize, batches: usize, slice_count: usize) {
        if batches == 0 {
            return;
        }
        let slice_len = batches.div_ceil(slice_count.min(batches).max(1));
        let slices: Vec<Task> = (0..slice_count.min(batches).max(1))
            .map(|index| {
                let start = index * slice_len;
                let end = ((index + 1) * slice_len).min(batches);
                Task {
                    input,
                    open,
                    out,
                    start,
                    end,
                }
            })
            .filter(|task| task.start < task.end)
            .collect();
        if slices.len() <= 1 || self.worker_count() == 0 {
            for task in &slices {
                run_task(*task);
            }
            return;
        }
        let mut dispatched = 0usize;
        for (i, task) in slices[1..].iter().enumerate() {
            if i >= self.workers.len() || self.workers[i].handle.is_none() {
                // No worker thread for this slot: caller runs it inline.
                run_task(*task);
                continue;
            }
            dispatched += 1;
        }
        if dispatched > 0 {
            // Count the helper slices before waking any worker, so a fast worker cannot
            // decrement the counter before it is incremented.
            let (pending_lock, _) = &*self.pending;
            {
                let mut remaining = pending_lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                *remaining += dispatched;
            }
            let mut sent = 0usize;
            for (i, task) in slices[1..].iter().enumerate() {
                if sent >= dispatched || i >= self.workers.len() || self.workers[i].handle.is_none() {
                    continue;
                }
                let (lock, cv) = &*self.workers[i].slot;
                let mut state = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                state.task = Some(*task);
                cv.notify_one();
                sent += 1;
            }
            run_task(slices[0]);
            let (lock, cv) = &*self.pending;
            let mut remaining = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            while *remaining > 0 {
                remaining = cv.wait(remaining).unwrap_or_else(|poisoned| poisoned.into_inner());
            }
        } else {
            run_task(slices[0]);
        }
    }
}

fn worker_loop(slot: Arc<(Mutex<SlotState>, Condvar)>, pending: Arc<(Mutex<usize>, Condvar)>) {
    let (lock, cv) = &*slot;
    loop {
        let task = {
            let mut state = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            loop {
                if let Some(task) = state.task.take() {
                    break Some(task);
                }
                if state.shutdown {
                    break None;
                }
                state = cv.wait(state).unwrap_or_else(|poisoned| poisoned.into_inner());
            }
        };
        match task {
            Some(task) => {
                run_task(task);
                let (pending_lock, pending_cv) = &*pending;
                let mut remaining = pending_lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                *remaining = remaining.saturating_sub(1);
                if *remaining == 0 {
                    pending_cv.notify_all();
                }
            }
            None => return,
        }
    }
}

impl Drop for Pool {
    fn drop(&mut self) {
        for worker in &mut self.workers {
            let (lock, cv) = &*worker.slot;
            let mut state = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            state.shutdown = true;
            cv.notify_one();
        }
        for worker in &mut self.workers {
            if let Some(handle) = worker.handle.take() {
                let _ = handle.join();
            }
        }
    }
}

/// Adaptive engine handle. Java owns one handle per loaded world; `fcr_engine_destroy` releases
/// the worker threads and all native memory.
pub struct Engine {
    pool: Pool,
    max_workers: usize,
    profile: AtomicU32,
    completed_sections: AtomicU64,
    completed_batches: AtomicU64,
    last_active_workers: AtomicU32,
    last_error: Mutex<String>,
}

impl Engine {
    fn new(requested_workers: u32, profile: u32) -> Engine {
        let available = thread::available_parallelism().map(|n| n.get()).unwrap_or(1);
        let requested = if requested_workers == 0 {
            available
        } else {
            requested_workers as usize
        };
        let max_workers = requested.clamp(1, 64);
        let pool = Pool::new(max_workers);
        let created = pool.worker_count().max(1);
        Engine {
            pool,
            max_workers: created,
            profile: AtomicU32::new(profile.min(2)),
            completed_sections: AtomicU64::new(0),
            completed_batches: AtomicU64::new(0),
            last_active_workers: AtomicU32::new(1),
            last_error: Mutex::new(String::new()),
        }
    }

    fn threads_for_batch(&self, batches: usize) -> usize {
        if batches <= 1 {
            return 1;
        }
        let available = thread::available_parallelism().map(|n| n.get()).unwrap_or(1).max(1);
        let cap = match self.profile.load(Ordering::Relaxed) {
            2 => 1,                                             // max efficiency: caller thread only
            1 => self.max_workers,                              // max speed: up to worker pool
            _ => ((available + 1) / 2).clamp(1, self.max_workers), // balanced: half the cores
        };
        cap.min(batches).min(self.worker_count_hint())
    }

    fn worker_count_hint(&self) -> usize {
        self.max_workers.max(1)
    }

    fn set_error(&self, message: String) {
        if let Ok(mut guard) = self.last_error.lock() {
            *guard = message;
        }
    }

    fn native_bytes(&self) -> u64 {
        let per_worker = (OPAQUE_WORDS * 8 + CELLS * 2) as u64;
        per_worker * (self.max_workers as u64 + 1)
    }
}

fn engine_from_ptr<'a>(engine: *mut Engine) -> Option<&'a Engine> {
    if engine.is_null() {
        None
    } else {
        // SAFETY: Java only passes pointers returned by fcr_engine_create and not yet destroyed.
        Some(unsafe { &*engine })
    }
}

#[no_mangle]
pub extern "C" fn fcr_native_abi_version() -> u32 {
    ABI_VERSION
}

#[no_mangle]
pub extern "C" fn fcr_engine_create(max_workers: u32, profile: u32) -> *mut Engine {
    match catch_unwind(AssertUnwindSafe(|| Box::into_raw(Box::new(Engine::new(max_workers, profile))))) {
        Ok(ptr) => ptr,
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "C" fn fcr_engine_destroy(engine: *mut Engine) {
    if engine.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: pointer came from Box::into_raw in fcr_engine_create and is destroyed once.
        drop(unsafe { Box::from_raw(engine) });
    }));
}

#[no_mangle]
pub extern "C" fn fcr_engine_set_profile(engine: *mut Engine, profile: u32) {
    if let Some(engine) = engine_from_ptr(engine) {
        engine.profile.store(profile.min(2), Ordering::Relaxed);
    }
}

/// Resolves one section. Returns the 36-bit pair mask, 0 on invalid input.
#[no_mangle]
pub extern "C" fn fcr_engine_visibility_one(
    engine: *mut Engine,
    opaque_bits: *const u64,
    open_cells: u32,
) -> u64 {
    let Some(engine) = engine_from_ptr(engine) else {
        return 0;
    };
    if opaque_bits.is_null() || open_cells > CELLS as u32 {
        engine.set_error("visibility_one: null input or invalid open cell count".to_string());
        return 0;
    }
    match catch_unwind(AssertUnwindSafe(|| {
        let slice = unsafe { std::slice::from_raw_parts(opaque_bits, OPAQUE_WORDS) };
        let mut words = [0u64; OPAQUE_WORDS];
        words.copy_from_slice(slice);
        let mask = resolve_inline(&words, open_cells);
        engine.completed_batches.fetch_add(1, Ordering::Relaxed);
        engine.completed_sections.fetch_add(1, Ordering::Relaxed);
        engine.last_active_workers.store(1, Ordering::Relaxed);
        mask
    })) {
        Ok(mask) => mask,
        Err(_) => {
            engine.set_error("visibility_one: panic inside native engine".to_string());
            0
        }
    }
}

/// Resolves a batch of independent sections.
///
/// * `opaque_bits`: `batches * 64` u64 words (4096 cells per section)
/// * `open_cells`: `batches` counts of non-opaque cells
/// * `out`: `batches` output pair masks
///
/// Returns the number of sections processed, or 0 on invalid input.
#[no_mangle]
pub extern "C" fn fcr_engine_visibility_batch(
    engine: *mut Engine,
    opaque_bits: *const u64,
    open_cells: *const u32,
    out: *mut u64,
    batches: u32,
) -> u32 {
    let Some(engine) = engine_from_ptr(engine) else {
        return 0;
    };
    if opaque_bits.is_null() || open_cells.is_null() || out.is_null() {
        engine.set_error("visibility_batch: null pointer".to_string());
        return 0;
    }
    if batches == 0 || batches > 65536 {
        engine.set_error(format!("visibility_batch: invalid batch count {batches}"));
        return 0;
    }
    let total = batches as usize;
    match catch_unwind(AssertUnwindSafe(|| {
        let open_slice = unsafe { std::slice::from_raw_parts(open_cells, total) };
        for (i, &open) in open_slice.iter().enumerate() {
            if open > CELLS as u32 {
                engine.set_error(format!("visibility_batch: batch {i} has invalid open cell count {open}"));
                return 0u32;
            }
        }
        let active = engine.threads_for_batch(total).max(1);
        engine.last_active_workers.store(active as u32, Ordering::Relaxed);
        engine.pool.run(
            opaque_bits as usize,
            open_cells as usize,
            out as usize,
            total,
            active,
        );
        engine.completed_sections.fetch_add(total as u64, Ordering::Relaxed);
        engine.completed_batches.fetch_add(1, Ordering::Relaxed);
        batches
    })) {
        Ok(processed) => processed,
        Err(_) => {
            engine.set_error("visibility_batch: panic inside native engine".to_string());
            0
        }
    }
}

#[no_mangle]
pub extern "C" fn fcr_engine_active_workers(engine: *mut Engine) -> u32 {
    engine_from_ptr(engine)
        .map(|e| e.last_active_workers.load(Ordering::Relaxed))
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_engine_max_workers(engine: *mut Engine) -> u32 {
    engine_from_ptr(engine).map(|e| e.max_workers as u32).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_engine_profile(engine: *mut Engine) -> u32 {
    engine_from_ptr(engine)
        .map(|e| e.profile.load(Ordering::Relaxed))
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_engine_completed_sections(engine: *mut Engine) -> u64 {
    engine_from_ptr(engine)
        .map(|e| e.completed_sections.load(Ordering::Relaxed))
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_engine_completed_batches(engine: *mut Engine) -> u64 {
    engine_from_ptr(engine)
        .map(|e| e.completed_batches.load(Ordering::Relaxed))
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_engine_native_bytes(engine: *mut Engine) -> u64 {
    engine_from_ptr(engine).map(|e| e.native_bytes()).unwrap_or(0)
}

/// Writes the last error message into `buf` (UTF-8, not NUL terminated). Returns bytes written.
#[no_mangle]
pub extern "C" fn fcr_engine_last_error(engine: *mut Engine, buf: *mut u8, len: u32) -> u32 {
    let Some(engine) = engine_from_ptr(engine) else {
        return 0;
    };
    if buf.is_null() || len == 0 {
        return 0;
    }
    let Ok(message) = engine.last_error.lock() else {
        return 0;
    };
    let bytes = message.as_bytes();
    let count = bytes.len().min(len as usize);
    unsafe {
        std::ptr::copy_nonoverlapping(bytes.as_ptr(), buf, count);
    }
    count as u32
}

#[cfg(test)]
mod tests {
    use super::*;

    fn index(x: usize, y: usize, z: usize) -> usize {
        (x & 15) | ((z & 15) << 4) | ((y & 15) << 8)
    }

    /// Straightforward reference flood fill on booleans, matching the vanilla result.
    fn reference_resolve(opaque: &[bool; CELLS]) -> u64 {
        let mut open = 0u32;
        for cell in opaque.iter() {
            if !*cell {
                open += 1;
            }
        }
        if open >= CELLS as u32 - MIN_OPEN_FOR_ALL_VISIBLE {
            return ALL_PAIRS;
        }
        if open == 0 {
            return 0;
        }
        let mut visited = [false; CELLS];
        let mut pair_mask = 0u64;
        for &start_raw in BOUNDARY.iter() {
            let start = start_raw as usize;
            if opaque[start] || visited[start] {
                continue;
            }
            let mut edges = 0u32;
            let mut queue: VecDeque<usize> = VecDeque::new();
            visited[start] = true;
            queue.push_back(start);
            while let Some(cell) = queue.pop_front() {
                edges |= edge_mask(cell);
                let x = cell & 15;
                let z = (cell >> 4) & 15;
                let y = (cell >> 8) & 15;
                let mut push = |n: usize, visited: &mut [bool; CELLS], queue: &mut VecDeque<usize>| {
                    if !opaque[n] && !visited[n] {
                        visited[n] = true;
                        queue.push_back(n);
                    }
                };
                if y > 0 {
                    push(cell - Y_STEP, &mut visited, &mut queue);
                }
                if y < 15 {
                    push(cell + Y_STEP, &mut visited, &mut queue);
                }
                if z > 0 {
                    push(cell - Z_STEP, &mut visited, &mut queue);
                }
                if z < 15 {
                    push(cell + Z_STEP, &mut visited, &mut queue);
                }
                if x > 0 {
                    push(cell - X_STEP, &mut visited, &mut queue);
                }
                if x < 15 {
                    push(cell + X_STEP, &mut visited, &mut queue);
                }
            }
            for a in 0..FACINGS {
                if edges & (1 << a) == 0 {
                    continue;
                }
                for b in 0..FACINGS {
                    if edges & (1 << b) != 0 {
                        pair_mask |= 1u64 << (a + b * FACINGS);
                    }
                }
            }
        }
        pair_mask
    }

    struct Rng(u64);

    impl Rng {
        fn next(&mut self) -> u64 {
            let mut x = self.0;
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            self.0 = x;
            x
        }
    }

    fn build_case(density: u64, rng: &mut Rng) -> ([u64; OPAQUE_WORDS], u32, [bool; CELLS]) {
        let mut words = [0u64; OPAQUE_WORDS];
        let mut bools = [false; CELLS];
        let mut open = 0u32;
        for cell in 0..CELLS {
            let opaque = (rng.next() % 100) < density;
            bools[cell] = opaque;
            if opaque {
                words[cell >> 6] |= 1u64 << (cell & 63);
            } else {
                open += 1;
            }
        }
        (words, open, bools)
    }

    #[test]
    fn random_densities_match_reference() {
        let mut rng = Rng(0x9E3779B97F4A7C15);
        let mut scratch = Scratch::new();
        for &density in &[0u64, 1, 5, 20, 40, 60, 80, 95, 99, 100] {
            for _ in 0..20 {
                let (words, open, bools) = build_case(density, &mut rng);
                assert_eq!(scratch.resolve(&words, open), reference_resolve(&bools), "density {density}");
            }
        }
    }

    #[test]
    fn structured_patterns_match_reference() {
        let mut scratch = Scratch::new();
        let patterns: [&dyn Fn(usize, usize, usize) -> bool; 5] = [
            &|_x, y, _z| y < 8,
            &|x, y, z| x == 0 || x == 15 || y == 0 || y == 15 || z == 0 || z == 15,
            &|x, _y, z| x == 0 || x == 15 || z == 0 || z == 15,
            &|x, y, z| ((x + y + z) & 1) == 0,
            &|_x, _y, _z| true,
        ];
        for (p, pattern) in patterns.iter().enumerate() {
            let mut words = [0u64; OPAQUE_WORDS];
            let mut bools = [false; CELLS];
            let mut open = 0u32;
            for x in 0..16 {
                for y in 0..16 {
                    for z in 0..16 {
                        let cell = index(x, y, z);
                        let opaque = pattern(x, y, z);
                        bools[cell] = opaque;
                        if opaque {
                            words[cell >> 6] |= 1u64 << (cell & 63);
                        } else {
                            open += 1;
                        }
                    }
                }
            }
            assert_eq!(scratch.resolve(&words, open), reference_resolve(&bools), "pattern {p}");
        }
    }

    #[test]
    fn boundary_has_expected_size() {
        assert_eq!(BOUNDARY.len(), 1352);
        // 16^3 - 14^3 = 1352 boundary cells
        assert_eq!(BOUNDARY.iter().filter(|&&c| edge_mask(c as usize) != 0).count(), 1352);
    }

    #[test]
    fn ffi_batch_matches_single_and_reference_across_profiles() {
        let mut rng = Rng(0xDEADBEEFCAFEF00D);
        let batches = 24usize;
        let mut input = vec![0u64; batches * OPAQUE_WORDS];
        let mut open = vec![0u32; batches];
        let mut expected = vec![0u64; batches];
        for b in 0..batches {
            let density = 10 + (b as u64 * 4) % 85;
            let (words, open_cells, bools) = build_case(density, &mut rng);
            input[b * OPAQUE_WORDS..(b + 1) * OPAQUE_WORDS].copy_from_slice(&words);
            open[b] = open_cells;
            expected[b] = reference_resolve(&bools);
        }
        for profile in 0..=2u32 {
            let engine = fcr_engine_create(4, profile);
            assert!(!engine.is_null());
            let mut out = vec![0u64; batches];
            let processed = fcr_engine_visibility_batch(
                engine,
                input.as_ptr(),
                open.as_ptr(),
                out.as_mut_ptr(),
                batches as u32,
            );
            assert_eq!(processed as usize, batches);
            assert_eq!(out, expected, "profile {profile}");
            assert!(fcr_engine_completed_sections(engine) >= batches as u64);
            assert!(fcr_engine_active_workers(engine) >= 1);
            assert!(fcr_engine_native_bytes(engine) > 0);
            for b in 0..batches {
                let single = fcr_engine_visibility_one(
                    engine,
                    input[b * OPAQUE_WORDS..].as_ptr(),
                    open[b],
                );
                assert_eq!(single, expected[b], "single {b} profile {profile}");
            }
            fcr_engine_destroy(engine);
        }
    }

    #[test]
    fn ffi_rejects_bad_input() {
        let engine = fcr_engine_create(2, 0);
        assert_eq!(fcr_engine_visibility_batch(engine, std::ptr::null(), std::ptr::null(), std::ptr::null_mut(), 1), 0);
        let input = [0u64; OPAQUE_WORDS];
        let open = [CELLS as u32 + 1];
        let mut out = [0u64; 1];
        assert_eq!(
            fcr_engine_visibility_batch(engine, input.as_ptr(), open.as_ptr(), out.as_mut_ptr(), 1),
            0
        );
        let mut buffer = [0u8; 128];
        let written = fcr_engine_last_error(engine, buffer.as_mut_ptr(), 128) as usize;
        assert!(written > 0);
        let message = std::str::from_utf8(&buffer[..written]).unwrap();
        assert!(message.contains("invalid open cell count"), "{message}");
        fcr_engine_destroy(engine);
        fcr_engine_destroy(std::ptr::null_mut());
        assert_eq!(fcr_engine_visibility_one(std::ptr::null_mut(), input.as_ptr(), 4096), 0);
    }

    #[test]
    fn profile_limits_active_threads() {
        let engine = fcr_engine_create(4, 2);
        let batches = 8usize;
        let input = vec![0u64; batches * OPAQUE_WORDS];
        let open = vec![CELLS as u32; batches];
        let mut out = vec![0u64; batches];
        fcr_engine_visibility_batch(engine, input.as_ptr(), open.as_ptr(), out.as_mut_ptr(), batches as u32);
        assert_eq!(fcr_engine_active_workers(engine), 1, "max efficiency profile uses the caller only");
        assert!(out.iter().all(|&m| m == ALL_PAIRS));
        fcr_engine_set_profile(engine, 1);
        assert_eq!(fcr_engine_profile(engine), 1);
        fcr_engine_destroy(engine);
    }
}
