use std::panic::{catch_unwind, AssertUnwindSafe};

use super::biome::{
    upscale_chunk_biomes, ClimateEntry, ClimatePoint, ClimateTable, ParamRange, PADDED_XZ,
    QUARTS_PER_SECTION, SECTION_BLOCKS,
};
use super::carver::CarvingMask;
use super::density::{
    BinaryOp, DensityBuffer, DensityNode, DensityProgram, DensityVolume, UnaryOp,
};

pub const WORLDGEN_ABI_VERSION: u32 = 1;
pub const WG_OK: i32 = 0;
pub const WG_ERR_NULL: i32 = -1;
pub const WG_ERR_BAD_ARG: i32 = -2;
pub const WG_ERR_PANIC: i32 = -3;

const CLIMATE_ENTRY_STRIDE_I64: usize = 13;
const PROGRAM_NODE_STRIDE_F32: usize = 6;

const OP_CONSTANT: u32 = 0;
const OP_Y_GRADIENT: u32 = 1;
const OP_UNARY: u32 = 2;
const OP_BINARY: u32 = 3;
const OP_CLAMP: u32 = 4;
const OP_LERP: u32 = 5;
const OP_DISTANCE_TO_POINT: u32 = 6;

#[no_mangle]
pub extern "C" fn fcr_worldgen_abi_version() -> u32 {
    WORLDGEN_ABI_VERSION
}

fn decode_density_program(raw_nodes: &[f32], node_count: usize) -> Option<DensityProgram> {
    if raw_nodes.len() < node_count * PROGRAM_NODE_STRIDE_F32 {
        return None;
    }
    let mut nodes = Vec::with_capacity(node_count);
    for i in 0..node_count {
        let b = i * PROGRAM_NODE_STRIDE_F32;
        let op = raw_nodes[b] as u32;
        let node = match op {
            OP_CONSTANT => DensityNode::Constant(raw_nodes[b + 1]),
            OP_Y_GRADIENT => DensityNode::YGradient {
                from_y: raw_nodes[b + 1] as i32,
                to_y: raw_nodes[b + 2] as i32,
                from_value: raw_nodes[b + 3],
                to_value: raw_nodes[b + 4],
            },
            OP_UNARY => {
                let uop = match raw_nodes[b + 1] as u32 {
                    0 => UnaryOp::Abs,
                    1 => UnaryOp::Square,
                    2 => UnaryOp::Cube,
                    3 => UnaryOp::HalfNegative,
                    4 => UnaryOp::QuarterNegative,
                    5 => UnaryOp::Squeeze,
                    6 => UnaryOp::Invert,
                    _ => return None,
                };
                let input = raw_nodes[b + 2] as usize;
                if input >= i {
                    return None;
                }
                DensityNode::Unary { op: uop, input }
            }
            OP_BINARY => {
                let bop = match raw_nodes[b + 1] as u32 {
                    0 => BinaryOp::Add,
                    1 => BinaryOp::Mul,
                    2 => BinaryOp::Min,
                    3 => BinaryOp::Max,
                    _ => return None,
                };
                let left = raw_nodes[b + 2] as usize;
                let right = raw_nodes[b + 3] as usize;
                if left >= i || right >= i {
                    return None;
                }
                DensityNode::Binary {
                    op: bop,
                    left,
                    right,
                }
            }
            OP_CLAMP => {
                let input = raw_nodes[b + 1] as usize;
                if input >= i {
                    return None;
                }
                DensityNode::Clamp {
                    input,
                    min: raw_nodes[b + 2],
                    max: raw_nodes[b + 3],
                }
            }
            OP_LERP => {
                let alpha = raw_nodes[b + 1] as usize;
                let a = raw_nodes[b + 2] as usize;
                let bv = raw_nodes[b + 3] as usize;
                if alpha >= i || a >= i || bv >= i {
                    return None;
                }
                DensityNode::Lerp { alpha, a, b: bv }
            }
            OP_DISTANCE_TO_POINT => DensityNode::DistanceToPoint {
                x: raw_nodes[b + 1],
                y: raw_nodes[b + 2],
                z: raw_nodes[b + 3],
            },
            _ => return None,
        };
        nodes.push(node);
    }
    Some(DensityProgram {
        noises: Vec::new(),
        nodes,
    })
}

fn decode_climate_table(raw_params: &[i64], raw_ids: &[u32], entry_count: usize) -> ClimateTable {
    let mut entries = Vec::with_capacity(entry_count);
    for i in 0..entry_count {
        let b = i * CLIMATE_ENTRY_STRIDE_I64;
        entries.push(ClimateEntry {
            temperature: ParamRange {
                min: raw_params[b],
                max: raw_params[b + 1],
            },
            humidity: ParamRange {
                min: raw_params[b + 2],
                max: raw_params[b + 3],
            },
            continentalness: ParamRange {
                min: raw_params[b + 4],
                max: raw_params[b + 5],
            },
            erosion: ParamRange {
                min: raw_params[b + 6],
                max: raw_params[b + 7],
            },
            depth: ParamRange {
                min: raw_params[b + 8],
                max: raw_params[b + 9],
            },
            weirdness: ParamRange {
                min: raw_params[b + 10],
                max: raw_params[b + 11],
            },
            offset: raw_params[b + 12],
            biome_id: raw_ids[i],
        });
    }
    ClimateTable { entries }
}

#[inline]
fn quantize_climate(v: f32) -> i64 {
    (v as f64 * 10000.0) as i64
}

#[no_mangle]
pub unsafe extern "C" fn fcr_chunk_gen_noise_biomes_with_program(
    program_nodes_f32: *const f32,
    node_count: u32,
    channel_roots_6: *const u32,
    climate_params_i64: *const i64,
    climate_biome_ids: *const u32,
    entry_count: u32,
    size_x: u32,
    size_y: u32,
    size_z: u32,
    min_block_x: i32,
    min_block_y: i32,
    min_block_z: i32,
    out_biome_ids: *mut u32,
) -> i32 {
    if program_nodes_f32.is_null()
        || channel_roots_6.is_null()
        || climate_params_i64.is_null()
        || climate_biome_ids.is_null()
        || out_biome_ids.is_null()
    {
        return WG_ERR_NULL;
    }
    if node_count == 0 || entry_count == 0 || size_x == 0 || size_y == 0 || size_z == 0 {
        return WG_ERR_BAD_ARG;
    }
    let res = catch_unwind(AssertUnwindSafe(|| {
        let nc = node_count as usize;
        let ec = entry_count as usize;
        let raw_nodes = std::slice::from_raw_parts(program_nodes_f32, nc * PROGRAM_NODE_STRIDE_F32);
        let program = match decode_density_program(raw_nodes, nc) {
            Some(p) => p,
            None => return WG_ERR_BAD_ARG,
        };
        let roots = std::slice::from_raw_parts(channel_roots_6, 6);
        let mut max_root = 0usize;
        for &r in roots {
            let ri = r as usize;
            if ri >= nc {
                return WG_ERR_BAD_ARG;
            }
            if ri > max_root {
                max_root = ri;
            }
        }
        let raw_params =
            std::slice::from_raw_parts(climate_params_i64, ec * CLIMATE_ENTRY_STRIDE_I64);
        let raw_ids = std::slice::from_raw_parts(climate_biome_ids, ec);
        let table = decode_climate_table(raw_params, raw_ids, ec);
        let vol = DensityVolume::with_step(
            size_x as usize,
            size_y as usize,
            size_z as usize,
            min_block_x,
            min_block_y,
            min_block_z,
            4,
            4,
            4,
        );
        let total = vol.size();
        let mut pool: Vec<DensityBuffer> = Vec::new();
        program.eval_volume(&vol, max_root, &mut pool);
        let out = std::slice::from_raw_parts_mut(out_biome_ids, total);
        let rt = roots[0] as usize;
        let rh = roots[1] as usize;
        let rc = roots[2] as usize;
        let re = roots[3] as usize;
        let rd = roots[4] as usize;
        let rw = roots[5] as usize;
        for i in 0..total {
            out[i] = table.find_nearest(ClimatePoint {
                temperature: quantize_climate(pool[rt].data[i]),
                humidity: quantize_climate(pool[rh].data[i]),
                continentalness: quantize_climate(pool[rc].data[i]),
                erosion: quantize_climate(pool[re].data[i]),
                depth: quantize_climate(pool[rd].data[i]),
                weirdness: quantize_climate(pool[rw].data[i]),
            });
        }
        WG_OK
    }));
    match res {
        Ok(code) => code,
        Err(_) => WG_ERR_PANIC,
    }
}

#[no_mangle]
pub unsafe extern "C" fn fcr_chunk_gen_noise_biomes(
    climate_params_i64: *const i64,
    climate_biome_ids: *const u32,
    entry_count: u32,
    samples_temp: *const i64,
    samples_hum: *const i64,
    samples_cont: *const i64,
    samples_eros: *const i64,
    samples_depth: *const i64,
    samples_weird: *const i64,
    sample_count: u32,
    out_biome_ids: *mut u32,
) -> i32 {
    if sample_count == 0 {
        return WG_OK;
    }
    if climate_params_i64.is_null()
        || climate_biome_ids.is_null()
        || samples_temp.is_null()
        || samples_hum.is_null()
        || samples_cont.is_null()
        || samples_eros.is_null()
        || samples_depth.is_null()
        || samples_weird.is_null()
        || out_biome_ids.is_null()
    {
        return WG_ERR_NULL;
    }
    if entry_count == 0 {
        return WG_ERR_BAD_ARG;
    }
    let res = catch_unwind(AssertUnwindSafe(|| {
        let n_entries = entry_count as usize;
        let n_samples = sample_count as usize;
        let raw_params =
            std::slice::from_raw_parts(climate_params_i64, n_entries * CLIMATE_ENTRY_STRIDE_I64);
        let raw_ids = std::slice::from_raw_parts(climate_biome_ids, n_entries);
        let table = decode_climate_table(raw_params, raw_ids, n_entries);
        let temp = std::slice::from_raw_parts(samples_temp, n_samples);
        let hum = std::slice::from_raw_parts(samples_hum, n_samples);
        let cont = std::slice::from_raw_parts(samples_cont, n_samples);
        let eros = std::slice::from_raw_parts(samples_eros, n_samples);
        let depth = std::slice::from_raw_parts(samples_depth, n_samples);
        let weird = std::slice::from_raw_parts(samples_weird, n_samples);
        let out = std::slice::from_raw_parts_mut(out_biome_ids, n_samples);
        for i in 0..n_samples {
            out[i] = table.find_nearest(ClimatePoint {
                temperature: temp[i],
                humidity: hum[i],
                continentalness: cont[i],
                erosion: eros[i],
                depth: depth[i],
                weirdness: weird[i],
            });
        }
    }));
    if res.is_ok() {
        WG_OK
    } else {
        WG_ERR_PANIC
    }
}

#[no_mangle]
pub unsafe extern "C" fn fcr_worldgen_upscale_biomes(
    padded_noise_biomes: *const u32,
    sections_count: u32,
    min_quart_x: i32,
    min_quart_y: i32,
    min_quart_z: i32,
    biome_zoom_seed: i64,
    out_sections: *mut u32,
) -> i32 {
    if padded_noise_biomes.is_null() || out_sections.is_null() {
        return WG_ERR_NULL;
    }
    if sections_count == 0 {
        return WG_ERR_BAD_ARG;
    }
    let res = catch_unwind(AssertUnwindSafe(|| {
        let sc = sections_count as usize;
        let y_size = sc * QUARTS_PER_SECTION + 2;
        let in_len = PADDED_XZ * PADDED_XZ * y_size;
        let out_len = sc * SECTION_BLOCKS;
        let input = std::slice::from_raw_parts(padded_noise_biomes, in_len);
        let output = std::slice::from_raw_parts_mut(out_sections, out_len);
        upscale_chunk_biomes(
            input,
            sc,
            min_quart_x,
            min_quart_y,
            min_quart_z,
            biome_zoom_seed,
            output,
        );
    }));
    if res.is_ok() {
        WG_OK
    } else {
        WG_ERR_PANIC
    }
}

#[no_mangle]
pub unsafe extern "C" fn fcr_worldgen_carve_ellipsoid_batch(
    min_y: i32,
    max_y: i32,
    chunk_min_x: i32,
    chunk_min_z: i32,
    ellipsoids: *const f64,
    count: u32,
    out_carved_cells: *mut u32,
) -> i32 {
    if count == 0 {
        return WG_OK;
    }
    if ellipsoids.is_null() || out_carved_cells.is_null() || max_y < min_y {
        return WG_ERR_NULL;
    }
    let res = catch_unwind(AssertUnwindSafe(|| {
        let mut mask = CarvingMask::new(min_y, max_y);
        let params = std::slice::from_raw_parts(ellipsoids, count as usize * 5);
        let mut total = 0usize;
        for i in 0..count as usize {
            let base = i * 5;
            total += mask.carve_ellipsoid(
                chunk_min_x,
                chunk_min_z,
                params[base],
                params[base + 1],
                params[base + 2],
                params[base + 3],
                params[base + 4],
            );
        }
        *out_carved_cells = total as u32;
    }));
    if res.is_ok() {
        WG_OK
    } else {
        WG_ERR_PANIC
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn fcr_worldgen_build_terrain_plan(
    stack_layer_counts: *const u32,
    stack_count: u32,
    layers_f64: *const f64,
    total_layers: u32,
    program_nodes_f32: *const f32,
    node_count: u32,
    final_density_root: u32,
    surface_ops_i32: *const i32,
    surface_op_count: u32,
    block_flags_u8: *const u8,
    block_flag_count: u32,
    sea_level: i32,
    lava_level: i32,
    water_state_id: u32,
    lava_state_id: u32,
    fluids_enabled: u8,
    default_block_id: u32,
    sections_count: u32,
    chunk_min_x: i32,
    min_y: i32,
    chunk_min_z: i32,
    out_blocks: *mut u32,
    out_counters: *mut u16,
    out_heightmaps: *mut i32,
) -> i32 {
    if program_nodes_f32.is_null()
        || surface_ops_i32.is_null()
        || block_flags_u8.is_null()
        || out_blocks.is_null()
        || out_counters.is_null()
        || out_heightmaps.is_null()
    {
        return WG_ERR_NULL;
    }
    if node_count == 0 || sections_count == 0 {
        return WG_ERR_BAD_ARG;
    }
    if stack_count > 0
        && (stack_layer_counts.is_null() || (total_layers > 0 && layers_f64.is_null()))
    {
        return WG_ERR_NULL;
    }
    let res = catch_unwind(AssertUnwindSafe(|| {
        let noises = if stack_count == 0 {
            Vec::new()
        } else {
            let counts = std::slice::from_raw_parts(stack_layer_counts, stack_count as usize);
            let raw_layers = if total_layers == 0 {
                &[]
            } else {
                std::slice::from_raw_parts(
                    layers_f64,
                    total_layers as usize * super::plan::NOISE_LAYER_STRIDE_F64,
                )
            };
            match super::plan::decode_noise_stacks(counts, raw_layers) {
                Some(v) => v,
                None => return WG_ERR_BAD_ARG,
            }
        };
        let raw_nodes = std::slice::from_raw_parts(
            program_nodes_f32,
            node_count as usize * super::plan::NODE_STRIDE_F32,
        );
        let program = match super::plan::decode_density_program_full(
            noises,
            raw_nodes,
            node_count as usize,
        ) {
            Some(p) => p,
            None => return WG_ERR_BAD_ARG,
        };
        let raw_ops = if surface_op_count == 0 {
            &[]
        } else {
            std::slice::from_raw_parts(
                surface_ops_i32,
                surface_op_count as usize * super::plan::SURFACE_OP_STRIDE_I32,
            )
        };
        let surface = match super::plan::decode_surface_program(raw_ops, surface_op_count as usize)
        {
            Some(s) => s,
            None => return WG_ERR_BAD_ARG,
        };
        let raw_flags = if block_flag_count == 0 {
            &[]
        } else {
            std::slice::from_raw_parts(
                block_flags_u8,
                block_flag_count as usize * super::plan::BLOCK_FLAG_STRIDE_U8,
            )
        };
        let flags = match super::plan::decode_block_flags(raw_flags, block_flag_count as usize) {
            Some(f) => f,
            None => return WG_ERR_BAD_ARG,
        };
        let aq = super::aquifer::AquiferConfig {
            sea_level,
            lava_level,
            water_state_id,
            lava_state_id,
            fluids_enabled: fluids_enabled != 0,
        };
        let sc = sections_count as usize;
        let blocks = std::slice::from_raw_parts_mut(out_blocks, sc * SECTION_BLOCKS);
        let counters = std::slice::from_raw_parts_mut(out_counters, sc * 4);
        let heightmaps = std::slice::from_raw_parts_mut(out_heightmaps, 256 * 4);
        if super::plan::build_terrain_chunk(
            &program,
            final_density_root as usize,
            &surface,
            &aq,
            &flags,
            default_block_id,
            sc,
            chunk_min_x,
            min_y,
            chunk_min_z,
            blocks,
            counters,
            heightmaps,
        ) {
            WG_OK
        } else {
            WG_ERR_BAD_ARG
        }
    }));
    match res {
        Ok(code) => code,
        Err(_) => WG_ERR_PANIC,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn noise_biomes_ffi_resolves_nearest_entry() {
        let params: [i64; 26] = [
            -100, 0, -100, 0, -100, 100, -100, 100, 0, 0, -100, 100, 0, 10, 100, 10, 100, -100,
            100, -100, 100, 0, 0, -100, 100, 0,
        ];
        let ids: [u32; 2] = [7, 42];
        let temp = [-50i64, 50i64];
        let hum = [-50i64, 50i64];
        let zeros = [0i64, 0i64];
        let mut out = [0u32; 2];
        let rc = unsafe {
            fcr_chunk_gen_noise_biomes(
                params.as_ptr(),
                ids.as_ptr(),
                2,
                temp.as_ptr(),
                hum.as_ptr(),
                zeros.as_ptr(),
                zeros.as_ptr(),
                zeros.as_ptr(),
                zeros.as_ptr(),
                2,
                out.as_mut_ptr(),
            )
        };
        assert_eq!(rc, WG_OK);
        assert_eq!(out, [7, 42]);
    }

    #[test]
    fn noise_biomes_with_program_evaluates_and_resolves() {
        let nodes: [f32; 12] = [
            OP_CONSTANT as f32,
            -0.5,
            0.0,
            0.0,
            0.0,
            0.0,
            OP_CONSTANT as f32,
            0.0,
            0.0,
            0.0,
            0.0,
            0.0,
        ];
        let roots: [u32; 6] = [0, 0, 1, 1, 1, 1];
        let params: [i64; 26] = [
            -10000, -1000, -10000, -1000, -10000, 10000, -10000, 10000, 0, 0, -10000, 10000, 0,
            1000, 10000, 1000, 10000, -10000, 10000, -10000, 10000, 0, 0, -10000, 10000, 0,
        ];
        let ids: [u32; 2] = [11, 99];
        let mut out = [0u32; 4];
        let rc = unsafe {
            fcr_chunk_gen_noise_biomes_with_program(
                nodes.as_ptr(),
                2,
                roots.as_ptr(),
                params.as_ptr(),
                ids.as_ptr(),
                2,
                2,
                1,
                2,
                0,
                0,
                0,
                out.as_mut_ptr(),
            )
        };
        assert_eq!(rc, WG_OK);
        assert_eq!(out, [11, 11, 11, 11]);
    }
}

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

static V2_PLANS: Mutex<Option<HashMap<u64, Arc<super::v2_plan::PlanV2>>>> = Mutex::new(None);
static V2_NEXT_HANDLE: AtomicU64 = AtomicU64::new(1);

#[no_mangle]
pub unsafe extern "C" fn fcr_worldgen_create_terrain_plan(data: *const u8, len: u32) -> u64 {
    if data.is_null() || len == 0 {
        return 0;
    }
    let bytes = std::slice::from_raw_parts(data, len as usize);
    let plan = match catch_unwind(AssertUnwindSafe(|| super::v2_plan::decode_plan(bytes))) {
        Ok(Ok(p)) => p,
        _ => return 0,
    };
    let handle = V2_NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    let mut guard = match V2_PLANS.lock() {
        Ok(g) => g,
        Err(_) => return 0,
    };
    let map = guard.get_or_insert_with(HashMap::new);
    map.insert(handle, Arc::new(plan));
    handle
}

#[no_mangle]
pub extern "C" fn fcr_worldgen_destroy_terrain_plan(handle: u64) -> i32 {
    if handle == 0 {
        return WG_OK;
    }
    if let Ok(mut guard) = V2_PLANS.lock() {
        if let Some(map) = guard.as_mut() {
            map.remove(&handle);
        }
    }
    WG_OK
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn fcr_worldgen_build_chunk_v2(
    handle: u64,
    chunk_min_x: i32,
    chunk_min_z: i32,
    sections_count: i32,
    carve_words: *const u64,
    carve_words_per_col: i32,
    biome_ids: *const u16,
    biome_hashes: *const u64,
    biome_temps: *const f32,
    biome_mods: *const u8,
    palette_len: i32,
    out_blocks: *mut u32,
    out_post: *mut u64,
    out_post_words: i32,
) -> i32 {
    build_chunk_impl(
        handle,
        chunk_min_x,
        chunk_min_z,
        sections_count,
        carve_words,
        carve_words_per_col,
        biome_ids,
        biome_hashes,
        biome_temps,
        biome_mods,
        palette_len,
        out_blocks,
        out_post,
        out_post_words,
        0,
        std::ptr::null(),
        0,
    )
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn fcr_worldgen_build_chunk_v3(
    handle: u64,
    chunk_min_x: i32,
    chunk_min_z: i32,
    sections_count: i32,
    carve_words: *const u64,
    carve_words_per_col: i32,
    biome_ids: *const u16,
    biome_hashes: *const u64,
    biome_temps: *const f32,
    biome_mods: *const u8,
    palette_len: i32,
    out_blocks: *mut u32,
    out_post: *mut u64,
    out_post_words: i32,
    chunk_min_y: i32,
    beardier_words: *const f32,
    beardier_len: i32,
) -> i32 {
    build_chunk_impl(
        handle,
        chunk_min_x,
        chunk_min_z,
        sections_count,
        carve_words,
        carve_words_per_col,
        biome_ids,
        biome_hashes,
        biome_temps,
        biome_mods,
        palette_len,
        out_blocks,
        out_post,
        out_post_words,
        chunk_min_y,
        beardier_words,
        beardier_len,
    )
}

struct BeardierGridGuard;

impl Drop for BeardierGridGuard {
    fn drop(&mut self) {
        super::v2_density::clear_beardier_grid();
    }
}

#[allow(clippy::too_many_arguments)]
unsafe fn build_chunk_impl(
    handle: u64,
    chunk_min_x: i32,
    chunk_min_z: i32,
    sections_count: i32,
    carve_words: *const u64,
    carve_words_per_col: i32,
    biome_ids: *const u16,
    biome_hashes: *const u64,
    biome_temps: *const f32,
    biome_mods: *const u8,
    palette_len: i32,
    out_blocks: *mut u32,
    out_post: *mut u64,
    out_post_words: i32,
    chunk_min_y: i32,
    beardier_words: *const f32,
    beardier_len: i32,
) -> i32 {
    if sections_count <= 0 || palette_len <= 0 || out_post_words <= 0 {
        return WG_ERR_BAD_ARG;
    }
    if biome_ids.is_null()
        || biome_hashes.is_null()
        || biome_temps.is_null()
        || biome_mods.is_null()
        || out_blocks.is_null()
        || out_post.is_null()
    {
        return WG_ERR_NULL;
    }
    let res = catch_unwind(AssertUnwindSafe(|| {
        let block_count = sections_count as usize * 4096;
        let mut props = Vec::with_capacity(palette_len as usize);
        let hashes = std::slice::from_raw_parts(biome_hashes, palette_len as usize);
        let temps = std::slice::from_raw_parts(biome_temps, palette_len as usize);
        let mods = std::slice::from_raw_parts(biome_mods, palette_len as usize);
        for i in 0..palette_len as usize {
            props.push(super::v2_surface::BiomeProps {
                hash: hashes[i],
                temperature: temps[i],
                modifier: mods[i],
            });
        }
        let ids = std::slice::from_raw_parts(biome_ids, block_count);
        let blocks = std::slice::from_raw_parts_mut(out_blocks, block_count);
        let post = std::slice::from_raw_parts_mut(out_post, out_post_words as usize);
        let carve = if carve_words.is_null() || carve_words_per_col <= 0 {
            None
        } else {
            let words = carve_words_per_col as usize * 256;
            Some(std::slice::from_raw_parts(carve_words, words))
        };
        let plan = {
            let guard = match V2_PLANS.lock() {
                Ok(g) => g,
                Err(_) => return WG_ERR_PANIC,
            };
            let map = match guard.as_ref() {
                Some(m) => m,
                None => return WG_ERR_BAD_ARG,
            };
            match map.get(&handle) {
                Some(p) => Arc::clone(p),
                None => return WG_ERR_BAD_ARG,
            }
        };
        let height = sections_count as usize * 16;
        super::v2_density::clear_beardier_grid();
        let _beardier_guard = BeardierGridGuard;
        if !beardier_words.is_null() && beardier_len > 0 {
            let grid = std::slice::from_raw_parts(beardier_words, beardier_len as usize).to_vec();
            super::v2_density::set_beardier_grid(
                grid,
                chunk_min_x,
                chunk_min_y,
                chunk_min_z,
                height,
            );
        }
        let rc = match plan.build_chunk(
            chunk_min_x,
            chunk_min_z,
            carve,
            carve_words_per_col.max(0) as usize,
            ids,
            &props,
            blocks,
            post,
        ) {
            Ok(()) => WG_OK,
            Err(_) => WG_ERR_BAD_ARG,
        };
        rc
    }));
    match res {
        Ok(rc) => rc,
        Err(_) => WG_ERR_PANIC,
    }
}

static V2_BIOME_PLANS: Mutex<Option<HashMap<u64, Arc<super::v2_biome::BiomePlanV2>>>> =
    Mutex::new(None);
static V2_BIOME_NEXT_HANDLE: AtomicU64 = AtomicU64::new(1);

#[no_mangle]
pub unsafe extern "C" fn fcr_worldgen_create_biome_plan(data: *const u8, len: u32) -> u64 {
    if data.is_null() || len == 0 {
        return 0;
    }
    let bytes = std::slice::from_raw_parts(data, len as usize);
    let plan = match catch_unwind(AssertUnwindSafe(|| {
        super::v2_biome::decode_biome_plan(bytes)
    })) {
        Ok(Ok(p)) => p,
        _ => return 0,
    };
    let handle = V2_BIOME_NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    let mut guard = match V2_BIOME_PLANS.lock() {
        Ok(g) => g,
        Err(_) => return 0,
    };
    let map = guard.get_or_insert_with(HashMap::new);
    map.insert(handle, Arc::new(plan));
    handle
}

#[no_mangle]
pub extern "C" fn fcr_worldgen_destroy_biome_plan(handle: u64) -> i32 {
    if handle == 0 {
        return WG_OK;
    }
    if let Ok(mut guard) = V2_BIOME_PLANS.lock() {
        if let Some(map) = guard.as_mut() {
            map.remove(&handle);
        }
    }
    WG_OK
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn fcr_worldgen_resolve_noise_biomes_v2(
    handle: u64,
    min_quart_x: i32,
    min_quart_y: i32,
    min_quart_z: i32,
    size_x: i32,
    size_y: i32,
    size_z: i32,
    out_ids: *mut i32,
) -> i32 {
    if size_x <= 0 || size_y <= 0 || size_z <= 0 || out_ids.is_null() {
        return WG_ERR_BAD_ARG;
    }
    let res = catch_unwind(AssertUnwindSafe(|| {
        let total = size_x as usize * size_y as usize * size_z as usize;
        let out = std::slice::from_raw_parts_mut(out_ids, total);
        let plan = {
            let guard = match V2_BIOME_PLANS.lock() {
                Ok(g) => g,
                Err(_) => return WG_ERR_PANIC,
            };
            let map = match guard.as_ref() {
                Some(m) => m,
                None => return WG_ERR_BAD_ARG,
            };
            match map.get(&handle) {
                Some(p) => Arc::clone(p),
                None => return WG_ERR_BAD_ARG,
            }
        };
        match plan.resolve(
            min_quart_x,
            min_quart_y,
            min_quart_z,
            size_x as usize,
            size_y as usize,
            size_z as usize,
            out,
        ) {
            Ok(()) => WG_OK,
            Err(_) => WG_ERR_BAD_ARG,
        }
    }));
    match res {
        Ok(rc) => rc,
        Err(_) => WG_ERR_PANIC,
    }
}
