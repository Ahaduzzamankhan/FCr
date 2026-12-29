use std::panic::{catch_unwind, AssertUnwindSafe};

use super::biome::{
    upscale_chunk_biomes, ClimateEntry, ClimatePoint, ClimateTable, ParamRange, PADDED_XZ,
    QUARTS_PER_SECTION, SECTION_BLOCKS,
};
use super::carver::CarvingMask;

pub const WORLDGEN_ABI_VERSION: u32 = 1;
pub const WG_OK: i32 = 0;
pub const WG_ERR_NULL: i32 = -1;
pub const WG_ERR_BAD_ARG: i32 = -2;
pub const WG_ERR_PANIC: i32 = -3;

const CLIMATE_ENTRY_STRIDE_I64: usize = 13;

#[no_mangle]
pub extern "C" fn fcr_worldgen_abi_version() -> u32 {
    WORLDGEN_ABI_VERSION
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
        let mut entries = Vec::with_capacity(n_entries);
        for i in 0..n_entries {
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
        let table = ClimateTable { entries };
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn noise_biomes_ffi_resolves_nearest_entry() {
        let params: [i64; 26] = [
            -100, 0, -100, 0, -100, 100, -100, 100, 0, 0, -100, 100, 0,
            10, 100, 10, 100, -100, 100, -100, 100, 0, 0, -100, 100, 0,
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
}
