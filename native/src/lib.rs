pub mod api;
pub mod chunk;
pub mod cpu;
pub mod facp;
pub mod frame;
pub mod frustum;
pub mod gpu;
pub mod memory;
pub mod opengl;
pub mod redstone;
pub mod scheduler;
pub mod section;
pub mod visibility;
pub mod vulkan;
pub mod worker;
pub mod worldgen;

use std::collections::VecDeque;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};

pub const ABI_VERSION: u32 = 6;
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

struct Scratch {
    visited: [u64; OPAQUE_WORDS],
    queue: [u16; CELLS],
    stack_cells: [u16; CELLS],
    stack_dirs: [u8; CELLS],
}

impl Scratch {
    fn new() -> Self {
        Scratch {
            visited: [0u64; OPAQUE_WORDS],
            queue: [0u16; CELLS],
            stack_cells: [0u16; CELLS],
            stack_dirs: [0u8; CELLS],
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
            if pair_mask == ALL_PAIRS {
                return ALL_PAIRS;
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

#[derive(Clone, Copy)]
struct Task {
    input: usize,
    open: usize,
    out: usize,
    start: usize,
    end: usize,
}

unsafe impl Send for Task {}

fn run_task(task: Task) {
    let input = task.input as *const u64;
    let open = task.open as *const u32;
    let out = task.out as *mut u64;
    for i in task.start..task.end {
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

struct PoolState {
    remaining: usize,
    epoch: u64,
    shutdown: bool,
}

struct Worker {
    queue: Arc<Mutex<VecDeque<Task>>>,
    handle: Option<JoinHandle<()>>,
}

struct Pool {
    workers: Vec<Worker>,
    queues: Vec<Arc<Mutex<VecDeque<Task>>>>,
    state: Arc<(Mutex<PoolState>, Condvar)>,
}

impl Pool {
    fn new(max_workers: usize) -> Pool {
        let state = Arc::new((
            Mutex::new(PoolState {
                remaining: 0,
                epoch: 0,
                shutdown: false,
            }),
            Condvar::new(),
        ));
        let mut queues = Vec::with_capacity(max_workers);
        for _ in 0..max_workers {
            queues.push(Arc::new(Mutex::new(VecDeque::with_capacity(16))));
        }
        let mut workers = Vec::with_capacity(max_workers);
        for index in 0..max_workers {
            let worker_queues: Vec<Arc<Mutex<VecDeque<Task>>>> =
                queues.iter().map(Arc::clone).collect();
            let worker_state = Arc::clone(&state);
            let queue = Arc::clone(&queues[index]);
            let handle = thread::Builder::new()
                .name(format!("fcr-native-worker-{index}"))
                .spawn(move || worker_loop(index, worker_queues, worker_state))
                .ok();
            workers.push(Worker { queue, handle });
        }
        Pool {
            workers,
            queues,
            state,
        }
    }

    fn worker_count(&self) -> usize {
        self.workers.iter().filter(|w| w.handle.is_some()).count()
    }

    fn try_steal_from(&self, start_idx: usize) -> Option<Task> {
        let n = self.queues.len();
        for offset in 0..n {
            let idx = (start_idx + offset) % n;
            if let Ok(mut q) = self.queues[idx].try_lock() {
                if let Some(task) = q.pop_back() {
                    return Some(task);
                }
            }
        }
        None
    }

    fn run(&self, input: usize, open: usize, out: usize, batches: usize, slice_count: usize) {
        if batches == 0 {
            return;
        }
        let active = slice_count.min(batches).max(1);
        let worker_count = self.worker_count();
        if active <= 1 || worker_count == 0 {
            run_task(Task {
                input,
                open,
                out,
                start: 0,
                end: batches,
            });
            return;
        }
        let slice_len = batches.div_ceil(active);
        let mut first_task: Option<Task> = None;
        let mut dispatched = 0usize;
        let mut worker_idx = 0usize;
        let mut start = 0usize;
        while start < batches {
            let end = (start + slice_len).min(batches);
            let task = Task {
                input,
                open,
                out,
                start,
                end,
            };
            start = end;
            if first_task.is_none() {
                first_task = Some(task);
                continue;
            }
            let target = worker_idx % self.workers.len();
            worker_idx += 1;
            if self.workers[target].handle.is_none() {
                run_task(task);
                continue;
            }
            let mut q = self.workers[target]
                .queue
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            q.push_back(task);
            dispatched += 1;
        }
        if dispatched > 0 {
            let (lock, cv) = &*self.state;
            {
                let mut st = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                st.remaining += dispatched;
                st.epoch = st.epoch.wrapping_add(1);
                cv.notify_all();
            }
        }
        if let Some(task) = first_task {
            run_task(task);
        }
        if dispatched > 0 {
            let (lock, cv) = &*self.state;
            loop {
                if let Some(stolen) = self.try_steal_from(0) {
                    run_task(stolen);
                    let mut st = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                    st.remaining = st.remaining.saturating_sub(1);
                    if st.remaining == 0 {
                        cv.notify_all();
                        break;
                    }
                    continue;
                }
                let mut st = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                if st.remaining == 0 {
                    break;
                }
                st = cv.wait(st).unwrap_or_else(|poisoned| poisoned.into_inner());
                if st.remaining == 0 {
                    break;
                }
            }
        }
    }
}

fn next_task_for_worker(index: usize, queues: &[Arc<Mutex<VecDeque<Task>>>]) -> Option<Task> {
    if let Ok(mut local) = queues[index].lock() {
        if let Some(task) = local.pop_front() {
            return Some(task);
        }
    }
    let n = queues.len();
    for offset in 1..n {
        let victim = (index + offset) % n;
        if let Ok(mut other) = queues[victim].try_lock() {
            if let Some(task) = other.pop_back() {
                return Some(task);
            }
        }
    }
    None
}

fn worker_loop(
    index: usize,
    queues: Vec<Arc<Mutex<VecDeque<Task>>>>,
    state: Arc<(Mutex<PoolState>, Condvar)>,
) {
    let (lock, cv) = &*state;
    let mut seen_epoch = 0u64;
    loop {
        if let Some(task) = next_task_for_worker(index, &queues) {
            run_task(task);
            let mut st = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            st.remaining = st.remaining.saturating_sub(1);
            if st.remaining == 0 {
                cv.notify_all();
            }
            continue;
        }
        let mut st = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        loop {
            if st.shutdown {
                return;
            }
            if st.epoch != seen_epoch || st.remaining > 0 {
                seen_epoch = st.epoch;
                break;
            }
            st = cv.wait(st).unwrap_or_else(|poisoned| poisoned.into_inner());
        }
    }
}

impl Drop for Pool {
    fn drop(&mut self) {
        {
            let (lock, cv) = &*self.state;
            let mut st = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            st.shutdown = true;
            cv.notify_all();
        }
        for worker in &mut self.workers {
            if let Some(handle) = worker.handle.take() {
                let _ = handle.join();
            }
        }
    }
}

pub struct Engine {
    pool: Pool,
    max_workers: usize,
    profile: AtomicU32,
    completed_sections: AtomicU64,
    completed_batches: AtomicU64,
    last_active_workers: AtomicU32,
    last_error: Mutex<String>,
    graphics_backend: AtomicU32,
    pub(crate) scheduler: Mutex<scheduler::Scheduler>,
    pub(crate) redstone: Mutex<redstone::RedstoneCoalescer>,
    pub(crate) facp: Mutex<facp::FacpScheduler>,
}

impl Engine {
    fn new(requested_workers: u32, profile: u32) -> Engine {
        let available = thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(1);
        let profile = profile.min(2);
        let workers = cpu::cap_workers(available, requested_workers as usize, profile);
        let pool = Pool::new(workers);
        let created = pool.worker_count().max(1);
        Engine {
            pool,
            max_workers: created,
            profile: AtomicU32::new(profile),
            completed_sections: AtomicU64::new(0),
            completed_batches: AtomicU64::new(0),
            last_active_workers: AtomicU32::new(1),
            last_error: Mutex::new(String::new()),
            graphics_backend: AtomicU32::new(2),
            scheduler: Mutex::new(scheduler::Scheduler::new(4, 32.0)),
            redstone: Mutex::new(redstone::RedstoneCoalescer::new()),
            facp: Mutex::new(facp::FacpScheduler::new()),
        }
    }

    fn threads_for_batch(&self, batches: usize) -> usize {
        let available = thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(1)
            .max(1);
        worker::threads_for_batch(
            self.profile.load(Ordering::Relaxed),
            available,
            self.max_workers.min(self.worker_count_hint()),
            batches,
        )
    }

    fn worker_count_hint(&self) -> usize {
        self.max_workers.max(1)
    }

    pub(crate) fn set_error(&self, message: String) {
        if let Ok(mut guard) = self.last_error.lock() {
            *guard = message;
        }
    }

    fn native_bytes(&self) -> u64 {
        memory::scratch_bytes(self.max_workers as u64)
    }
}

pub(crate) fn engine_from_ptr<'a>(engine: *mut Engine) -> Option<&'a Engine> {
    if engine.is_null() {
        None
    } else {
        Some(unsafe { &*engine })
    }
}

#[no_mangle]
pub extern "C" fn fcr_native_abi_version() -> u32 {
    ABI_VERSION
}

#[no_mangle]
pub extern "C" fn fcr_engine_create(max_workers: u32, profile: u32) -> *mut Engine {
    match catch_unwind(AssertUnwindSafe(|| {
        Box::into_raw(Box::new(Engine::new(max_workers, profile)))
    })) {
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
        drop(unsafe { Box::from_raw(engine) });
    }));
}

#[no_mangle]
pub extern "C" fn fcr_engine_set_profile(engine: *mut Engine, profile: u32) {
    if let Some(engine) = engine_from_ptr(engine) {
        engine.profile.store(profile.min(2), Ordering::Relaxed);
    }
}

#[no_mangle]
pub extern "C" fn fcr_engine_set_graphics_backend(engine: *mut Engine, kind: u32) {
    if let Some(engine) = engine_from_ptr(engine) {
        let backend = gpu::GraphicsBackend::from_code(kind);
        engine
            .graphics_backend
            .store(backend.code(), Ordering::Relaxed);
        if let Ok(mut scheduler) = engine.scheduler.lock() {
            scheduler.set_graphics_backend(kind);
        }
    }
}

#[no_mangle]
pub extern "C" fn fcr_engine_set_cell_size(_engine: *mut Engine, value: i32) {
    worldgen::v2_plan::set_cell_size(value.max(0) as usize);
}

#[no_mangle]
pub extern "C" fn fcr_engine_cell_size(_engine: *mut Engine) -> i32 {
    worldgen::v2_plan::cell_size() as i32
}

#[no_mangle]
pub extern "C" fn fcr_engine_set_loading_mode(engine: *mut Engine, kind: u32) {
    if let Some(engine) = engine_from_ptr(engine) {
        if let Ok(mut facp) = engine.facp.lock() {
            facp.set_loading_mode(kind);
        }
    }
}

#[no_mangle]
pub extern "C" fn fcr_engine_loading_mode(engine: *mut Engine) -> u32 {
    match engine_from_ptr(engine) {
        Some(engine) => match engine.facp.lock() {
            Ok(facp) => facp.loading_mode(),
            Err(_) => 1,
        },
        None => 1,
    }
}

#[no_mangle]
pub extern "C" fn fcr_engine_set_csp_enabled(_engine: *mut Engine, enabled: i32) {
    worldgen::v2_plan::set_csp_global(enabled != 0);
}

#[no_mangle]
pub extern "C" fn fcr_engine_csp_enabled(_engine: *mut Engine) -> i32 {
    if worldgen::v2_plan::CSP_GLOBAL.load(std::sync::atomic::Ordering::Relaxed) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn fcr_engine_graphics_backend(engine: *mut Engine) -> u32 {
    engine_from_ptr(engine)
        .map(|e| e.graphics_backend.load(Ordering::Relaxed))
        .unwrap_or(2)
}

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
                engine.set_error(format!(
                    "visibility_batch: batch {i} has invalid open cell count {open}"
                ));
                return 0u32;
            }
        }
        let active = engine.threads_for_batch(total).max(1);
        engine
            .last_active_workers
            .store(active as u32, Ordering::Relaxed);
        engine.pool.run(
            opaque_bits as usize,
            open_cells as usize,
            out as usize,
            total,
            active,
        );
        engine
            .completed_sections
            .fetch_add(total as u64, Ordering::Relaxed);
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

const VISGRAPH_DIRECTION_SETS: [u32; 4] = [21, 22, 25, 37];
const VISGRAPH_DELTAS: [i32; 6] = [-256, 256, -16, 16, -1, 1];

#[inline]
fn visgraph_out_of_bounds(cell: usize, direction: usize) -> bool {
    match direction {
        0 => (cell >> 8) & 15 == 0,
        1 => (cell >> 8) & 15 == 15,
        2 => (cell >> 4) & 15 == 0,
        3 => (cell >> 4) & 15 == 15,
        4 => cell & 15 == 0,
        _ => cell & 15 == 15,
    }
}

#[inline]
fn visgraph_face_cell(source: usize, a: usize, b: usize) -> usize {
    match source {
        0 => a | (b << 4),
        1 => a | (b << 4) | (15 << 8),
        2 => a | (b << 8),
        3 => a | (15 << 4) | (b << 8),
        4 => (a << 4) | (b << 8),
        _ => 15 | (a << 4) | (b << 8),
    }
}

fn visgraph_buckets(opaque: &[u64; OPAQUE_WORDS], out: &mut [u64; 4]) {
    if opaque.iter().all(|&w| w == u64::MAX) {
        *out = [0u64; 4];
        return;
    }
    if opaque.iter().all(|&w| w == 0) {
        *out = [ALL_PAIRS; 4];
        return;
    }
    THREAD_SCRATCH.with(|cell| {
        let mut scratch = cell.borrow_mut();
        for (bucket, &direction_set) in VISGRAPH_DIRECTION_SETS.iter().enumerate() {
            let mut pair_mask = 0u64;
            let complement = (!direction_set) & 63;
            for source in 0..6usize {
                if complement & (1 << source) == 0 {
                    continue;
                }
                if pair_mask == ALL_PAIRS {
                    break;
                }
                scratch.visited = *opaque;
                for a in 0..16usize {
                    for b in 0..16usize {
                        let cell_idx = visgraph_face_cell(source, a, b);
                        let word = cell_idx >> 6;
                        let bit = 1u64 << (cell_idx & 63);
                        if scratch.visited[word] & bit != 0 {
                            continue;
                        }
                        scratch.visited[word] |= bit;
                        let mut exits = 0u32;
                        scratch.stack_cells[0] = cell_idx as u16;
                        scratch.stack_dirs[0] = direction_set as u8;
                        let mut sp = 1usize;
                        while sp > 0 {
                            let frame = sp - 1;
                            let mask = scratch.stack_dirs[frame];
                            if mask == 0 {
                                sp -= 1;
                                continue;
                            }
                            let direction = mask.trailing_zeros() as usize;
                            scratch.stack_dirs[frame] = mask & !(1u8 << direction);
                            let current = scratch.stack_cells[frame] as usize;
                            if visgraph_out_of_bounds(current, direction) {
                                exits |= 1u32 << direction;
                                continue;
                            }
                            let neighbor = (current as i32 + VISGRAPH_DELTAS[direction]) as usize;
                            let neighbor_word = neighbor >> 6;
                            let neighbor_bit = 1u64 << (neighbor & 63);
                            if scratch.visited[neighbor_word] & neighbor_bit != 0 {
                                continue;
                            }
                            scratch.visited[neighbor_word] |= neighbor_bit;
                            scratch.stack_cells[sp] = neighbor as u16;
                            scratch.stack_dirs[sp] = direction_set as u8;
                            sp += 1;
                        }
                        for to in 0..6usize {
                            if exits & (1 << to) != 0 {
                                pair_mask |= 1u64 << (source + to * 6);
                                pair_mask |= 1u64 << (to + source * 6);
                            }
                        }
                        pair_mask |= 1u64 << (source + source * 6);
                    }
                }
            }
            out[bucket] = pair_mask;
        }
    });
}

#[no_mangle]
pub extern "C" fn fcr_engine_visgraph_buckets(
    engine: *mut Engine,
    opaque_bits: *const u64,
    out: *mut u64,
) -> i32 {
    let Some(engine) = engine_from_ptr(engine) else {
        return 0;
    };
    if opaque_bits.is_null() || out.is_null() {
        engine.set_error("visgraph_buckets: null pointer".to_string());
        return 0;
    }
    match catch_unwind(AssertUnwindSafe(|| {
        let slice = unsafe { std::slice::from_raw_parts(opaque_bits, OPAQUE_WORDS) };
        let mut words = [0u64; OPAQUE_WORDS];
        words.copy_from_slice(slice);
        let mut buckets = [0u64; 4];
        visgraph_buckets(&words, &mut buckets);
        for (i, bucket) in buckets.iter().enumerate() {
            unsafe { *out.add(i) = *bucket };
        }
        engine.completed_batches.fetch_add(1, Ordering::Relaxed);
        engine.completed_sections.fetch_add(1, Ordering::Relaxed);
        engine.last_active_workers.store(1, Ordering::Relaxed);
        4i32
    })) {
        Ok(value) => value,
        Err(_) => {
            engine.set_error("visgraph_buckets: panic inside native engine".to_string());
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
    engine_from_ptr(engine)
        .map(|e| e.max_workers as u32)
        .unwrap_or(0)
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
    engine_from_ptr(engine)
        .map(|e| e.native_bytes())
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_frustum_test_aabb(
    _engine: *mut Engine,
    matrix: *const f32,
    min_x: f64,
    min_y: f64,
    min_z: f64,
    max_x: f64,
    max_y: f64,
    max_z: f64,
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
) -> i32 {
    if matrix.is_null() {
        return -3;
    }
    let values = unsafe { std::slice::from_raw_parts(matrix, 16) };
    let mut m = [0f32; 16];
    m.copy_from_slice(values);
    let all_finite = m.iter().all(|v| v.is_finite())
        && [
            min_x, min_y, min_z, max_x, max_y, max_z, cam_x, cam_y, cam_z,
        ]
        .iter()
        .all(|v| v.is_finite());
    if !all_finite {
        return -3;
    }
    let x0 = (min_x - cam_x) as f32;
    let y0 = (min_y - cam_y) as f32;
    let z0 = (min_z - cam_z) as f32;
    let x1 = (max_x - cam_x) as f32;
    let y1 = (max_y - cam_y) as f32;
    let z1 = (max_z - cam_z) as f32;
    if x0 > x1 || y0 > y1 || z0 > z1 {
        return -3;
    }
    let r0 = [m[0], m[4], m[8], m[12]];
    let r1 = [m[1], m[5], m[9], m[13]];
    let r2 = [m[2], m[6], m[10], m[14]];
    let r3 = [m[3], m[7], m[11], m[15]];
    let mut planes = [[0f32; 4]; 6];
    for index in 0..3 {
        let row = if index == 0 {
            r0
        } else if index == 1 {
            r1
        } else {
            r2
        };
        let negative = [
            r3[0] + row[0],
            r3[1] + row[1],
            r3[2] + row[2],
            r3[3] + row[3],
        ];
        let positive = [
            r3[0] - row[0],
            r3[1] - row[1],
            r3[2] - row[2],
            r3[3] - row[3],
        ];
        planes[index * 2] = normalize_plane(negative);
        planes[index * 2 + 1] = normalize_plane(positive);
    }
    let mut fully_inside = true;
    for plane in planes.iter() {
        let nx = plane[0];
        let ny = plane[1];
        let nz = plane[2];
        let w = plane[3];
        let px = if nx >= 0.0 { x1 } else { x0 };
        let py = if ny >= 0.0 { y1 } else { y0 };
        let pz = if nz >= 0.0 { z1 } else { z0 };
        if nx * px + ny * py + nz * pz + w < 0.0 {
            return 0;
        }
        let qx = if nx >= 0.0 { x0 } else { x1 };
        let qy = if ny >= 0.0 { y0 } else { y1 };
        let qz = if nz >= 0.0 { z0 } else { z1 };
        if nx * qx + ny * qy + nz * qz + w < 0.0 {
            fully_inside = false;
        }
    }
    if fully_inside {
        -2
    } else {
        -1
    }
}

#[inline]
fn normalize_plane(plane: [f32; 4]) -> [f32; 4] {
    let length_sq = plane[0] * plane[0] + plane[1] * plane[1] + plane[2] * plane[2];
    if length_sq <= 0.0 || !length_sq.is_finite() {
        return plane;
    }
    let inv = 1.0 / length_sq.sqrt();
    [
        plane[0] * inv,
        plane[1] * inv,
        plane[2] * inv,
        plane[3] * inv,
    ]
}

#[no_mangle]
pub extern "C" fn fcr_tasks_distances(
    _engine: *mut Engine,
    origins: *const i32,
    count: u32,
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    out: *mut f64,
) -> u32 {
    if origins.is_null() || out.is_null() || count == 0 || count > 1_000_000 {
        return 0;
    }
    if !cam_x.is_finite() || !cam_y.is_finite() || !cam_z.is_finite() {
        return 0;
    }
    let total = count as usize;
    match catch_unwind(AssertUnwindSafe(|| {
        let input = unsafe { std::slice::from_raw_parts(origins, total * 3) };
        let output = unsafe { std::slice::from_raw_parts_mut(out, total) };
        for index in 0..total {
            let x = input[index * 3] as f64 + 0.5 - cam_x;
            let y = input[index * 3 + 1] as f64 + 0.5 - cam_y;
            let z = input[index * 3 + 2] as f64 + 0.5 - cam_z;
            output[index] = x * x + y * y + z * z;
        }
        count
    })) {
        Ok(value) => value,
        Err(_) => 0,
    }
}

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
                let push = |n: usize, visited: &mut [bool; CELLS], queue: &mut VecDeque<usize>| {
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
                assert_eq!(
                    scratch.resolve(&words, open),
                    reference_resolve(&bools),
                    "density {density}"
                );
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
            assert_eq!(
                scratch.resolve(&words, open),
                reference_resolve(&bools),
                "pattern {p}"
            );
        }
    }

    #[test]
    fn boundary_has_expected_size() {
        assert_eq!(BOUNDARY.len(), 1352);
        assert_eq!(
            BOUNDARY
                .iter()
                .filter(|&&c| edge_mask(c as usize) != 0)
                .count(),
            1352
        );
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
                let single =
                    fcr_engine_visibility_one(engine, input[b * OPAQUE_WORDS..].as_ptr(), open[b]);
                assert_eq!(single, expected[b], "single {b} profile {profile}");
            }
            fcr_engine_destroy(engine);
        }
    }

    #[test]
    fn ffi_rejects_bad_input() {
        let engine = fcr_engine_create(2, 0);
        assert_eq!(
            fcr_engine_visibility_batch(
                engine,
                std::ptr::null(),
                std::ptr::null(),
                std::ptr::null_mut(),
                1
            ),
            0
        );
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
        assert_eq!(
            fcr_engine_visibility_one(std::ptr::null_mut(), input.as_ptr(), 4096),
            0
        );
    }

    #[test]
    fn frustum_aabb_test_matches_identity_frustum() {
        let identity: [f32; 16] = [
            1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0,
        ];
        let inside = fcr_frustum_test_aabb(
            std::ptr::null_mut(),
            identity.as_ptr(),
            -0.5,
            -0.5,
            -0.5,
            0.5,
            0.5,
            0.5,
            0.0,
            0.0,
            0.0,
        );
        assert_eq!(inside, -2);
        let crossing = fcr_frustum_test_aabb(
            std::ptr::null_mut(),
            identity.as_ptr(),
            0.5,
            -0.5,
            -0.5,
            1.5,
            0.5,
            0.5,
            0.0,
            0.0,
            0.0,
        );
        assert_eq!(crossing, -1);
        let outside = fcr_frustum_test_aabb(
            std::ptr::null_mut(),
            identity.as_ptr(),
            2.0,
            2.0,
            2.0,
            3.0,
            3.0,
            3.0,
            0.0,
            0.0,
            0.0,
        );
        assert_eq!(outside, 0);
        let offset = fcr_frustum_test_aabb(
            std::ptr::null_mut(),
            identity.as_ptr(),
            9.5,
            -0.5,
            -0.5,
            10.5,
            0.5,
            0.5,
            10.0,
            0.0,
            0.0,
        );
        assert_eq!(offset, -2);
        assert_eq!(
            fcr_frustum_test_aabb(
                std::ptr::null_mut(),
                std::ptr::null(),
                0.0,
                0.0,
                0.0,
                1.0,
                1.0,
                1.0,
                0.0,
                0.0,
                0.0
            ),
            -3
        );
        assert_eq!(
            fcr_frustum_test_aabb(
                std::ptr::null_mut(),
                identity.as_ptr(),
                1.0,
                0.0,
                0.0,
                0.0,
                1.0,
                1.0,
                0.0,
                0.0,
                0.0
            ),
            -3
        );
    }

    #[test]
    fn task_distance_batch_matches_formula() {
        let origins: [i32; 9] = [0, 0, 0, 16, 32, -16, -5, 100, 7];
        let mut out = [0.0f64; 3];
        let processed = fcr_tasks_distances(
            std::ptr::null_mut(),
            origins.as_ptr(),
            3,
            1.5,
            2.5,
            3.5,
            out.as_mut_ptr(),
        );
        assert_eq!(processed, 3);
        let sq = |value: f64| value * value;
        let expected = [
            sq(0.5 - 1.5) + sq(0.5 - 2.5) + sq(0.5 - 3.5),
            sq(16.5 - 1.5) + sq(32.5 - 2.5) + sq(-15.5 - 3.5),
            sq(-4.5 - 1.5) + sq(100.5 - 2.5) + sq(7.5 - 3.5),
        ];
        for i in 0..3 {
            assert!(
                (out[i] - expected[i]).abs() < 1e-9,
                "index {i}: {} vs {}",
                out[i],
                expected[i]
            );
        }
        assert_eq!(
            fcr_tasks_distances(
                std::ptr::null_mut(),
                std::ptr::null(),
                1,
                0.0,
                0.0,
                0.0,
                out.as_mut_ptr()
            ),
            0
        );
        assert_eq!(
            fcr_tasks_distances(
                std::ptr::null_mut(),
                origins.as_ptr(),
                0,
                0.0,
                0.0,
                0.0,
                out.as_mut_ptr()
            ),
            0
        );
        assert_eq!(
            fcr_tasks_distances(
                std::ptr::null_mut(),
                origins.as_ptr(),
                1,
                f64::NAN,
                0.0,
                0.0,
                out.as_mut_ptr()
            ),
            0
        );
    }

    #[test]
    fn profile_limits_active_threads() {
        let engine = fcr_engine_create(4, 2);
        let batches = 8usize;
        let input = vec![0u64; batches * OPAQUE_WORDS];
        let open = vec![CELLS as u32; batches];
        let mut out = vec![0u64; batches];
        fcr_engine_visibility_batch(
            engine,
            input.as_ptr(),
            open.as_ptr(),
            out.as_mut_ptr(),
            batches as u32,
        );
        assert_eq!(
            fcr_engine_active_workers(engine),
            1,
            "max efficiency profile uses the caller only"
        );
        assert!(out.iter().all(|&m| m == ALL_PAIRS));
        fcr_engine_set_profile(engine, 1);
        assert_eq!(fcr_engine_profile(engine), 1);
        fcr_engine_destroy(engine);
    }
}
