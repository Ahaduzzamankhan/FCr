//! Stable C ABI 3 exports for the chunk scheduler, native mesher and GPU terrain renderer.
//!
//! All buffers are primitive arrays owned by the Java caller for the duration of the call. Rust
//! never receives a Java object. Mesh vertex buffers stay in Rust memory until the mesh handle
//! is destroyed; Java copies them once into a RenderPearl GPU buffer when the renderer asks for
//! a buffer creation.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::Ordering;
use std::sync::Arc;

use crate::gpu::GpuCommand;
use crate::mesh;
use crate::render_pass::GpuDraw;
use crate::section::SectionMesh;
use crate::visibility::SIDE_CELLS;
use crate::Engine;

const CELLS: usize = 4096;
const TINTS: usize = CELLS * 3;

#[inline]
fn engine(ptr: *mut Engine) -> Option<&'static Engine> {
    crate::engine_from_ptr(ptr)
}

fn fail(engine: Option<&Engine>, message: &str) -> i32 {
    if let Some(e) = engine {
        e.set_error(message.to_string());
    }
    -1
}

// ---------------------------------------------------------------------------------------------
// Scheduler
// ---------------------------------------------------------------------------------------------

#[no_mangle]
pub extern "C" fn fcr_sched_configure(engine_ptr: *mut Engine, quota: u32, rekey_distance: f64) {
    let Some(engine) = engine(engine_ptr) else {
        return;
    };
    if let Ok(mut scheduler) = engine.scheduler.lock() {
        *scheduler = crate::scheduler::Scheduler::new(quota, rekey_distance);
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_add(
    engine_ptr: *mut Engine,
    task_id: u64,
    x: i32,
    y: i32,
    z: i32,
    recompile: u32,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    match engine.scheduler.lock() {
        Ok(mut scheduler) => {
            if scheduler.add(task_id, x, y, z, recompile != 0) {
                1
            } else {
                0
            }
        }
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_remove(engine_ptr: *mut Engine, task_id: u64) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    match engine.scheduler.lock() {
        Ok(mut scheduler) => scheduler.remove(task_id) as i32,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_set_camera(engine_ptr: *mut Engine, x: f64, y: f64, z: f64) {
    let Some(engine) = engine(engine_ptr) else {
        return;
    };
    if let Ok(mut scheduler) = engine.scheduler.lock() {
        scheduler.set_camera(x, y, z);
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_poll(
    engine_ptr: *mut Engine,
    out_id: *mut u64,
    out_recompile: *mut u32,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if out_id.is_null() {
        return 0;
    }
    let result = match engine.scheduler.lock() {
        Ok(mut scheduler) => scheduler.poll(),
        Err(_) => None,
    };
    if let Some((id, recompile)) = result {
        unsafe {
            *out_id = id;
            if !out_recompile.is_null() {
                *out_recompile = recompile as u32;
            }
        }
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_size(engine_ptr: *mut Engine) -> u32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    engine.scheduler.lock().map(|s| s.size() as u32).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_sched_clear(engine_ptr: *mut Engine) -> u32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    engine
        .scheduler
        .lock()
        .map(|mut s| s.clear().len() as u32)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_sched_set_camera_motion(
    engine_ptr: *mut Engine,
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
    let Some(engine) = engine(engine_ptr) else {
        return;
    };
    if let Ok(mut scheduler) = engine.scheduler.lock() {
        scheduler.set_camera_motion(x, y, z, look_x, look_y, look_z, vel_x, vel_y, vel_z);
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_report_frame_time(
    engine_ptr: *mut Engine,
    frame_ms: f64,
    target_frame_ms: f64,
) -> u32 {
    let Some(engine) = engine(engine_ptr) else {
        return 1;
    };
    match engine.scheduler.lock() {
        Ok(mut scheduler) => {
            scheduler.report_frame_time_ms(frame_ms, target_frame_ms);
            scheduler.recommended_batch()
        }
        Err(_) => 1,
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_set_pacing_limits(
    engine_ptr: *mut Engine,
    max_batch: u32,
    max_upload_budget_bytes: u32,
) {
    let Some(engine) = engine(engine_ptr) else {
        return;
    };
    if let Ok(mut scheduler) = engine.scheduler.lock() {
        scheduler.set_pacing_limits(max_batch, max_upload_budget_bytes as usize);
    }
}

#[no_mangle]
pub extern "C" fn fcr_sched_poll_batch(
    engine_ptr: *mut Engine,
    out_ids: *mut u64,
    out_recompile: *mut u32,
    max_count: u32,
    respect_budget: u32,
) -> u32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if out_ids.is_null() || out_recompile.is_null() || max_count == 0 {
        return 0;
    }
    let n = max_count as usize;
    let Ok(mut scheduler) = engine.scheduler.lock() else {
        return 0;
    };
    let ids = unsafe { std::slice::from_raw_parts_mut(out_ids, n) };
    let rec = unsafe { std::slice::from_raw_parts_mut(out_recompile, n) };
    scheduler.poll_batch(ids, rec, respect_budget != 0) as u32
}

#[no_mangle]
pub extern "C" fn fcr_sched_stats(
    engine_ptr: *mut Engine,
    out_queued: *mut u64,
    out_dedup: *mut u64,
    out_polled: *mut u64,
    out_recommended_batch: *mut u32,
    out_upload_budget_bytes: *mut u32,
    out_ewma_frame_ms: *mut f64,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    let Ok(scheduler) = engine.scheduler.lock() else {
        return 0;
    };
    let st = scheduler.stats();
    unsafe {
        if !out_queued.is_null() {
            *out_queued = st.queued;
        }
        if !out_dedup.is_null() {
            *out_dedup = st.deduplicated;
        }
        if !out_polled.is_null() {
            *out_polled = st.polled;
        }
        if !out_recommended_batch.is_null() {
            *out_recommended_batch = st.recommended_batch;
        }
        if !out_upload_budget_bytes.is_null() {
            *out_upload_budget_bytes = st.upload_budget_bytes;
        }
        if !out_ewma_frame_ms.is_null() {
            *out_ewma_frame_ms = st.ewma_frame_ms;
        }
    }
    1
}

/// Microsecond pre-filter for empty or fully opaque sections before meshing/uploading.
/// Returns:
///   0 = needs meshing
///   1 = skip (completely empty)
///   2 = skip (completely opaque interior, zero visible air faces)
#[no_mangle]
pub extern "C" fn fcr_section_should_skip(
    opaque_words: *const u64,
    non_air_blocks: u32,
) -> u32 {
    if non_air_blocks == 0 {
        return 1;
    }
    if opaque_words.is_null() {
        return 0;
    }
    let words = unsafe { std::slice::from_raw_parts(opaque_words, crate::OPAQUE_WORDS) };
    let mut all_opaque = true;
    for &w in words {
        if w != u64::MAX {
            all_opaque = false;
            break;
        }
    }
    if all_opaque {
        2
    } else {
        0
    }
}

// ---------------------------------------------------------------------------------------------
// Model templates
// ---------------------------------------------------------------------------------------------

#[no_mangle]
pub extern "C" fn fcr_model_register(
    engine_ptr: *mut Engine,
    model_id: u32,
    quad_count: u32,
    positions: *const f32,
    uvs: *const i64,
    meta: *const i32,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if positions.is_null() || uvs.is_null() || meta.is_null() {
        return fail(Some(engine), "model_register: null pointer");
    }
    let n = quad_count as usize;
    let result = catch_unwind(AssertUnwindSafe(|| {
        let pos = unsafe { std::slice::from_raw_parts(positions, n * 12) };
        let uv = unsafe { std::slice::from_raw_parts(uvs, n * 4) };
        let meta = unsafe { std::slice::from_raw_parts(meta, n * mesh::MODEL_META_STRIDE) };
        let mut store = engine
            .models
            .write()
            .map_err(|_| "model_register: model lock poisoned".to_string())?;
        mesh::register_model(&mut store, model_id, quad_count, pos, uv, meta)
    }));
    match result {
        Ok(Ok(())) => 1,
        Ok(Err(message)) => fail(Some(engine), &message),
        Err(_) => fail(Some(engine), "model_register: panic"),
    }
}

#[no_mangle]
pub extern "C" fn fcr_fluid_register(
    engine_ptr: *mut Engine,
    fluid_model_id: u32,
    layer: i32,
    color_argb: u32,
    uvs: *const f32,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if uvs.is_null() {
        return fail(Some(engine), "fluid_register: null pointer");
    }
    let result = catch_unwind(AssertUnwindSafe(|| {
        let uv = unsafe { std::slice::from_raw_parts(uvs, 8) };
        let mut store = engine
            .models
            .write()
            .map_err(|_| "fluid_register: model lock poisoned".to_string())?;
        mesh::register_fluid(&mut store, fluid_model_id, layer, color_argb, uv)
    }));
    match result {
        Ok(Ok(())) => 1,
        Ok(Err(message)) => fail(Some(engine), &message),
        Err(_) => fail(Some(engine), "fluid_register: panic"),
    }
}

// ---------------------------------------------------------------------------------------------
// Section compile and mesh storage
// ---------------------------------------------------------------------------------------------

#[no_mangle]
pub extern "C" fn fcr_section_compile(
    engine_ptr: *mut Engine,
    out_handle: *mut u64,
    _sx: i32,
    _sy: i32,
    _sz: i32,
    model_ids: *const u32,
    fluid_ids: *const u32,
    fluid_colors: *const u32,
    heights: *const u8,
    solid: *const u8,
    light: *const u16,
    tints: *const u32,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if out_handle.is_null() {
        return fail(Some(engine), "section_compile: null output handle");
    }
    if model_ids.is_null()
        || fluid_ids.is_null()
        || fluid_colors.is_null()
        || heights.is_null()
        || solid.is_null()
        || light.is_null()
        || tints.is_null()
    {
        return fail(Some(engine), "section_compile: null input buffer");
    }
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<u64, String> {
        let model_ids = unsafe { std::slice::from_raw_parts(model_ids, CELLS) };
        let fluid_ids = unsafe { std::slice::from_raw_parts(fluid_ids, CELLS) };
        let fluid_colors = unsafe { std::slice::from_raw_parts(fluid_colors, CELLS) };
        let heights = unsafe { std::slice::from_raw_parts(heights, CELLS) };
        let solid = unsafe { std::slice::from_raw_parts(solid, SIDE_CELLS) };
        let light = unsafe { std::slice::from_raw_parts(light, SIDE_CELLS) };
        let tints = unsafe { std::slice::from_raw_parts(tints, TINTS) };
        let (models, fluids) = engine
            .models
            .read()
            .map_err(|_| "section_compile: model lock poisoned".to_string())?
            .snapshot();
        let section = mesh::compile_section(
            &models, &fluids, model_ids, fluid_ids, fluid_colors, heights, solid, light, tints,
        )?;
        let handle = engine.next_mesh.fetch_add(1, Ordering::Relaxed).max(1);
        let mut store = engine
            .meshes
            .lock()
            .map_err(|_| "section_compile: mesh lock poisoned".to_string())?;
        store.insert(handle, Arc::new(section));
        Ok(handle)
    }));
    match result {
        Ok(Ok(handle)) => {
            unsafe {
                *out_handle = handle;
            }
            engine.completed_sections.fetch_add(1, Ordering::Relaxed);
            1
        }
        Ok(Err(message)) => fail(Some(engine), &message),
        Err(_) => fail(Some(engine), "section_compile: panic"),
    }
}

/// Compiles one section mesh with per-cell `blockState.getOffset(pos)` floats (`4096 * 3`).
/// Keeps `fcr_section_compile` intact for backwards compatibility with older callers.
#[no_mangle]
pub extern "C" fn fcr_section_compile_with_offsets(
    engine_ptr: *mut Engine,
    out_handle: *mut u64,
    _sx: i32,
    _sy: i32,
    _sz: i32,
    model_ids: *const u32,
    fluid_ids: *const u32,
    fluid_colors: *const u32,
    heights: *const u8,
    solid: *const u8,
    light: *const u16,
    tints: *const u32,
    offsets: *const f32,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if out_handle.is_null() {
        return fail(Some(engine), "section_compile_with_offsets: null output handle");
    }
    if model_ids.is_null()
        || fluid_ids.is_null()
        || fluid_colors.is_null()
        || heights.is_null()
        || solid.is_null()
        || light.is_null()
        || tints.is_null()
    {
        return fail(Some(engine), "section_compile_with_offsets: null input buffer");
    }
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<u64, String> {
        let model_ids = unsafe { std::slice::from_raw_parts(model_ids, CELLS) };
        let fluid_ids = unsafe { std::slice::from_raw_parts(fluid_ids, CELLS) };
        let fluid_colors = unsafe { std::slice::from_raw_parts(fluid_colors, CELLS) };
        let heights = unsafe { std::slice::from_raw_parts(heights, CELLS) };
        let solid = unsafe { std::slice::from_raw_parts(solid, SIDE_CELLS) };
        let light = unsafe { std::slice::from_raw_parts(light, SIDE_CELLS) };
        let tints = unsafe { std::slice::from_raw_parts(tints, TINTS) };
        let offsets_slice = if offsets.is_null() {
            None
        } else {
            Some(unsafe { std::slice::from_raw_parts(offsets, TINTS) })
        };
        let (models, fluids) = engine
            .models
            .read()
            .map_err(|_| "section_compile_with_offsets: model lock poisoned".to_string())?
            .snapshot();
        let section = mesh::compile_section_with_offsets(
            &models,
            &fluids,
            model_ids,
            fluid_ids,
            fluid_colors,
            heights,
            solid,
            light,
            tints,
            offsets_slice,
        )?;
        let handle = engine.next_mesh.fetch_add(1, Ordering::Relaxed).max(1);
        let mut store = engine
            .meshes
            .lock()
            .map_err(|_| "section_compile_with_offsets: mesh lock poisoned".to_string())?;
        store.insert(handle, Arc::new(section));
        Ok(handle)
    }));
    match result {
        Ok(Ok(handle)) => {
            unsafe {
                *out_handle = handle;
            }
            engine.completed_sections.fetch_add(1, Ordering::Relaxed);
            1
        }
        Ok(Err(message)) => fail(Some(engine), &message),
        Err(_) => fail(Some(engine), "section_compile_with_offsets: panic"),
    }
}

/// Compiles one section mesh with optional per-cell block offsets (`4096 * 3` floats) and
/// optional vanilla `Block.shouldRenderFace` face-culling bitmasks (`4096` bytes, bits 0..5).
#[no_mangle]
pub extern "C" fn fcr_section_compile_v2(
    engine_ptr: *mut Engine,
    out_handle: *mut u64,
    _sx: i32,
    _sy: i32,
    _sz: i32,
    model_ids: *const u32,
    fluid_ids: *const u32,
    fluid_colors: *const u32,
    heights: *const u8,
    solid: *const u8,
    light: *const u16,
    tints: *const u32,
    offsets: *const f32,
    cull_mask: *const u8,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if out_handle.is_null() {
        return fail(Some(engine), "section_compile_v2: null output handle");
    }
    if model_ids.is_null()
        || fluid_ids.is_null()
        || fluid_colors.is_null()
        || heights.is_null()
        || solid.is_null()
        || light.is_null()
        || tints.is_null()
    {
        return fail(Some(engine), "section_compile_v2: null input buffer");
    }
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<u64, String> {
        let model_ids = unsafe { std::slice::from_raw_parts(model_ids, CELLS) };
        let fluid_ids = unsafe { std::slice::from_raw_parts(fluid_ids, CELLS) };
        let fluid_colors = unsafe { std::slice::from_raw_parts(fluid_colors, CELLS) };
        let heights = unsafe { std::slice::from_raw_parts(heights, CELLS) };
        let solid = unsafe { std::slice::from_raw_parts(solid, SIDE_CELLS) };
        let light = unsafe { std::slice::from_raw_parts(light, SIDE_CELLS) };
        let tints = unsafe { std::slice::from_raw_parts(tints, TINTS) };
        let offsets_slice = if offsets.is_null() {
            None
        } else {
            Some(unsafe { std::slice::from_raw_parts(offsets, TINTS) })
        };
        let cull_slice = if cull_mask.is_null() {
            None
        } else {
            Some(unsafe { std::slice::from_raw_parts(cull_mask, CELLS) })
        };
        let (models, fluids) = engine
            .models
            .read()
            .map_err(|_| "section_compile_v2: model lock poisoned".to_string())?
            .snapshot();
        let section = mesh::compile_section_v2(
            &models,
            &fluids,
            model_ids,
            fluid_ids,
            fluid_colors,
            heights,
            solid,
            light,
            tints,
            offsets_slice,
            cull_slice,
        )?;
        let handle = engine.next_mesh.fetch_add(1, Ordering::Relaxed).max(1);
        let mut store = engine
            .meshes
            .lock()
            .map_err(|_| "section_compile_v2: mesh lock poisoned".to_string())?;
        store.insert(handle, Arc::new(section));
        Ok(handle)
    }));
    match result {
        Ok(Ok(handle)) => {
            unsafe {
                *out_handle = handle;
            }
            engine.completed_sections.fetch_add(1, Ordering::Relaxed);
            1
        }
        Ok(Err(message)) => fail(Some(engine), &message),
        Err(_) => fail(Some(engine), "section_compile_v2: panic"),
    }
}

/// Copies one mesh layer's vertex bytes into a caller-owned buffer while holding the mesh
/// store lock, so a concurrent `fcr_mesh_destroy` from a compile worker can never free the
/// bytes mid-copy. This is the safe replacement for the raw-pointer export below (kept for
/// ABI compatibility; Java must not read through it - the pointer and the lock were never
/// held together, which was a use-after-free on the GPU upload path).
/// Returns the number of bytes copied (the full layer length, or 0 when the mesh/layer is
/// unknown or the output buffer is too small; `out_len` then receives the required size).
#[no_mangle]
pub extern "C" fn fcr_mesh_layer_copy(
    engine_ptr: *mut Engine,
    mesh_handle: u64,
    layer: i32,
    out_buf: *mut u8,
    out_cap: u32,
    out_len: *mut u32,
) -> u32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if !(0..3).contains(&layer) || out_buf.is_null() {
        return 0;
    }
    let Ok(store) = engine.meshes.lock() else {
        return 0;
    };
    let Some(mesh) = store.get(&mesh_handle) else {
        return 0;
    };
    let bytes = &mesh.layers[layer as usize].bytes;
    unsafe {
        if !out_len.is_null() {
            *out_len = bytes.len() as u32;
        }
        if (out_cap as usize) < bytes.len() {
            return 0;
        }
        std::ptr::copy_nonoverlapping(bytes.as_ptr(), out_buf, bytes.len());
    }
    bytes.len() as u32
}

/// Returns the vertex bytes of one mesh layer. The pointer stays valid while the mesh handle is
/// alive. Java copies the bytes into a RenderPearl buffer immediately on the render thread.
#[no_mangle]
pub extern "C" fn fcr_mesh_layer_ptr(
    engine_ptr: *mut Engine,
    mesh_handle: u64,
    layer: i32,
    out_len: *mut u32,
) -> *const u8 {
    let Some(engine) = engine(engine_ptr) else {
        return std::ptr::null();
    };
    if !(0..3).contains(&layer) {
        return std::ptr::null();
    }
    let Ok(store) = engine.meshes.lock() else {
        return std::ptr::null();
    };
    let Some(mesh) = store.get(&mesh_handle) else {
        return std::ptr::null();
    };
    let bytes = &mesh.layers[layer as usize].bytes;
    unsafe {
        if !out_len.is_null() {
            *out_len = bytes.len() as u32;
        }
    }
    if bytes.is_empty() {
        std::ptr::null()
    } else {
        bytes.as_ptr()
    }
}

#[no_mangle]
pub extern "C" fn fcr_mesh_layer_len(
    engine_ptr: *mut Engine,
    mesh_handle: u64,
    layer: i32,
) -> u32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if !(0..3).contains(&layer) {
        return 0;
    }
    engine
        .meshes
        .lock()
        .ok()
        .and_then(|store| store.get(&mesh_handle).map(|m| m.layers[layer as usize].bytes.len() as u32))
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_mesh_destroy(engine_ptr: *mut Engine, mesh_handle: u64) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    engine
        .meshes
        .lock()
        .map(|mut store| store.remove(&mesh_handle).is_some() as i32)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_mesh_visibility(engine_ptr: *mut Engine, mesh_handle: u64) -> u64 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    engine
        .meshes
        .lock()
        .ok()
        .and_then(|store| store.get(&mesh_handle).map(|m| m.visibility))
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_mesh_quad_count(
    engine_ptr: *mut Engine,
    mesh_handle: u64,
    layer: i32,
) -> u32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if !(0..3).contains(&layer) {
        return 0;
    }
    engine
        .meshes
        .lock()
        .ok()
        .and_then(|store| store.get(&mesh_handle).map(|m| m.layers[layer as usize].quad_count))
        .unwrap_or(0)
}

// ---------------------------------------------------------------------------------------------
// Renderer: frame, attach/detach, GPU commands and draw list
// ---------------------------------------------------------------------------------------------

#[no_mangle]
pub extern "C" fn fcr_renderer_begin_frame(
    engine_ptr: *mut Engine,
    matrix: *const f32,
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if matrix.is_null() {
        return fail(Some(engine), "renderer_begin_frame: null matrix");
    }
    let values = unsafe { std::slice::from_raw_parts(matrix, 16) };
    let mut m = [0f32; 16];
    m.copy_from_slice(values);
    match engine.renderer.lock() {
        Ok(mut renderer) => {
            renderer.begin_frame(m, cam_x, cam_y, cam_z);
            1
        }
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "C" fn fcr_renderer_attach(
    engine_ptr: *mut Engine,
    mesh_handle: u64,
    x: i32,
    y: i32,
    z: i32,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    let mesh = match engine.meshes.lock() {
        Ok(store) => store.get(&mesh_handle).cloned(),
        Err(_) => None,
    };
    let Some(mesh) = mesh else {
        return fail(Some(engine), "renderer_attach: unknown mesh handle");
    };
    match engine.renderer.lock() {
        Ok(mut renderer) => {
            renderer.attach(mesh_handle, &mesh, x, y, z);
            1
        }
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "C" fn fcr_renderer_detach(engine_ptr: *mut Engine, mesh_handle: u64) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    match engine.renderer.lock() {
        Ok(mut renderer) => renderer.detach(mesh_handle) as i32,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "C" fn fcr_renderer_gpu_command(
    engine_ptr: *mut Engine,
    out: *mut GpuCommand,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if out.is_null() {
        return 0;
    }
    let command = match engine.renderer.lock() {
        Ok(mut renderer) => renderer.next_gpu_command(),
        Err(_) => None,
    };
    if let Some(command) = command {
        unsafe {
            *out = command;
        }
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn fcr_renderer_gpu_ready(
    engine_ptr: *mut Engine,
    resource_id: u64,
    ok: u32,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    match engine.renderer.lock() {
        Ok(mut renderer) => {
            renderer.mark_gpu_ready(resource_id, ok != 0);
            1
        }
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "C" fn fcr_renderer_build_layer(
    engine_ptr: *mut Engine,
    layer: u32,
    out_count: *mut u32,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if layer > 2 {
        return fail(Some(engine), "renderer_build_layer: invalid layer");
    }
    match engine.renderer.lock() {
        Ok(mut renderer) => {
            let count = renderer.build_layer(layer as u8);
            unsafe {
                if !out_count.is_null() {
                    *out_count = count as u32;
                }
            }
            1
        }
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "C" fn fcr_renderer_draw(
    engine_ptr: *mut Engine,
    index: u32,
    out: *mut GpuDraw,
) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if out.is_null() {
        return 0;
    }
    let draw = engine
        .renderer
        .lock()
        .ok()
        .and_then(|renderer| renderer.draw(index as usize));
    if let Some(draw) = draw {
        unsafe {
            *out = draw;
        }
        1
    } else {
        0
    }
}

/// Detaches every resident section and queues destroy commands for all GPU resources.
/// Java must drain the GPU command queue before releasing its buffer map.
#[no_mangle]
pub extern "C" fn fcr_renderer_shutdown(engine_ptr: *mut Engine) -> u32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    engine
        .renderer
        .lock()
        .map(|mut renderer| renderer.detach_all() as u32)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn fcr_renderer_stats(engine_ptr: *mut Engine, out: *mut u64) -> i32 {
    let Some(engine) = engine(engine_ptr) else {
        return 0;
    };
    if out.is_null() {
        return 0;
    }
    let stats = match engine.renderer.lock() {
        Ok(renderer) => renderer.stats(),
        Err(_) => return 0,
    };
    unsafe {
        for (i, value) in stats.iter().enumerate() {
            *out.add(i) = *value;
        }
    }
    1
}

// Keep the concrete SectionMesh type linked for tests and diagnostics.
#[allow(dead_code)]
fn _assert_mesh_type(_mesh: &SectionMesh) {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mesh_layer_copy_copies_bytes_under_lock_and_reports_size() {
        // Compile one tiny section through the C ABI, copy its layer bytes out, then destroy
        // the mesh and verify the copy export reports the mesh as gone instead of crashing.
        let engine = crate::fcr_engine_create(1, 0);
        assert!(!engine.is_null());
        let mut model_ids = vec![0u32; CELLS];
        let mut fluid_ids = vec![0u32; CELLS];
        let mut fluid_colors = vec![0u32; CELLS];
        let mut heights = vec![0u8; CELLS];
        let solid = vec![0u8; SIDE_CELLS];
        let light = vec![0u16; SIDE_CELLS];
        let tints = vec![0u32; TINTS];
        // Register a one-quad model so the section compiles to a non-empty layer.
        let positions: [f32; 12] = [
            0.0, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 0.0,
        ];
        let uvs = [0i64; 4];
        let meta = [1i32, 0, -1, 0, 1];
        assert_eq!(
            fcr_model_register(
                engine,
                9,
                1,
                positions.as_ptr(),
                uvs.as_ptr(),
                meta.as_ptr()
            ),
            1
        );
        model_ids[0] = 9;
        let mut handle = 0u64;
        let rc = fcr_section_compile(
            engine,
            &mut handle,
            0,
            0,
            0,
            model_ids.as_ptr(),
            fluid_ids.as_ptr(),
            fluid_colors.as_ptr(),
            heights.as_ptr(),
            solid.as_ptr(),
            light.as_ptr(),
            tints.as_ptr(),
        );
        assert_eq!(rc, 1, "section compile must succeed");
        assert!(handle > 0);
        fluid_ids.clear();
        fluid_colors.clear();
        heights.clear();

        let mut len = 0u32;
        let mut buf = vec![0u8; 4096];
        let copied = fcr_mesh_layer_copy(engine, handle, 0, buf.as_mut_ptr(), buf.len() as u32, &mut len);
        assert_eq!(copied, 160, "one quad packs to 160 bytes");
        assert_eq!(len, 160);
        assert!(buf[..160].iter().any(|b| *b != 0), "copied bytes are not blank");

        // Too-small output buffer: reports the required size, copies nothing.
        let mut small = [0u8; 8];
        let mut needed = 0u32;
        assert_eq!(
            fcr_mesh_layer_copy(engine, handle, 0, small.as_mut_ptr(), small.len() as u32, &mut needed),
            0
        );
        assert_eq!(needed, 160);

        // After destroy the same call must fail cleanly (no dangling read).
        assert_eq!(fcr_mesh_destroy(engine, handle), 1);
        assert_eq!(
            fcr_mesh_layer_copy(engine, handle, 0, buf.as_mut_ptr(), buf.len() as u32, &mut len),
            0
        );
        crate::fcr_engine_destroy(engine);
    }
}
