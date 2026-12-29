pub const QUARTS_PER_SECTION: usize = 4;
pub const PADDED_XZ: usize = 6;
pub const SECTION_SIZE: usize = 16;
pub const SECTION_BLOCKS: usize = SECTION_SIZE * SECTION_SIZE * SECTION_SIZE;

const LCG_MULT: i64 = 6364136223846793005;
const LCG_INC: i64 = 1442695040888963407;

#[inline]
pub fn lcg_next(seed: i64, salt: i64) -> i64 {
    seed.wrapping_mul(seed.wrapping_mul(LCG_MULT).wrapping_add(LCG_INC))
        .wrapping_add(salt)
}

#[inline]
pub fn prepare_fiddle_seed(seed: i64, x: i32, y: i32, z: i32) -> i64 {
    let mut s = seed;
    s = lcg_next(s, x as i64);
    s = lcg_next(s, y as i64);
    s = lcg_next(s, z as i64);
    s = lcg_next(s, x as i64);
    s = lcg_next(s, y as i64);
    s = lcg_next(s, z as i64);
    s
}

#[inline]
pub fn next_fiddle_seed(seed: i64, fiddle_seed: i64) -> i64 {
    lcg_next(fiddle_seed, seed)
}

#[inline]
pub fn get_fiddle(rval: i64) -> f64 {
    let uniform = (rval >> 24).rem_euclid(1024) as f64 / 1024.0;
    (uniform - 0.5) * 0.9
}

#[inline]
pub fn section_block_index(x: usize, y: usize, z: usize) -> usize {
    (y << 8) | (z << 4) | x
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ClimatePoint {
    pub temperature: i64,
    pub humidity: i64,
    pub continentalness: i64,
    pub erosion: i64,
    pub depth: i64,
    pub weirdness: i64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ParamRange {
    pub min: i64,
    pub max: i64,
}

impl ParamRange {
    #[inline]
    pub fn distance(self, value: i64) -> i64 {
        let above = value - self.max + 1;
        let below = self.min - value;
        if above > 0 {
            above
        } else if below > 0 {
            below
        } else {
            0
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct ClimateEntry {
    pub temperature: ParamRange,
    pub humidity: ParamRange,
    pub continentalness: ParamRange,
    pub erosion: ParamRange,
    pub depth: ParamRange,
    pub weirdness: ParamRange,
    pub offset: i64,
    pub biome_id: u32,
}

impl ClimateEntry {
    #[inline]
    pub fn fitness(&self, target: ClimatePoint) -> i128 {
        let dt = self.temperature.distance(target.temperature) as i128;
        let dh = self.humidity.distance(target.humidity) as i128;
        let dc = self.continentalness.distance(target.continentalness) as i128;
        let de = self.erosion.distance(target.erosion) as i128;
        let dd = self.depth.distance(target.depth) as i128;
        let dw = self.weirdness.distance(target.weirdness) as i128;
        let dof = self.offset as i128;
        dt * dt + dh * dh + dc * dc + de * de + dd * dd + dw * dw + dof * dof
    }
}

#[derive(Clone, Debug, Default)]
pub struct ClimateTable {
    pub entries: Vec<ClimateEntry>,
}

impl ClimateTable {
    pub fn find_nearest(&self, target: ClimatePoint) -> u32 {
        let mut best_id = 0u32;
        let mut best_dist = i128::MAX;
        for entry in &self.entries {
            let d = entry.fitness(target);
            if d < best_dist {
                best_dist = d;
                best_id = entry.biome_id;
                if d == 0 {
                    break;
                }
            }
        }
        best_id
    }
}

pub fn upscale_chunk_biomes(
    padded_noise_biomes: &[u32],
    sections_count: usize,
    min_quart_x: i32,
    min_quart_y: i32,
    min_quart_z: i32,
    biome_zoom_seed: i64,
    out_sections: &mut [u32],
) {
    let y_size = sections_count * QUARTS_PER_SECTION + 2;
    let total_quarts = PADDED_XZ * PADDED_XZ * y_size;
    assert_eq!(padded_noise_biomes.len(), total_quarts);
    assert_eq!(out_sections.len(), sections_count * SECTION_BLOCKS);

    let first_chunk = padded_noise_biomes[0];
    if padded_noise_biomes.iter().all(|&b| b == first_chunk) {
        out_sections.fill(first_chunk);
        return;
    }

    let q_index =
        |qx: usize, qy: usize, qz: usize| -> usize { (qx * PADDED_XZ + qz) * y_size + qy };

    thread_local! {
        static FIDDLE_SCRATCH: std::cell::RefCell<Vec<f64>> = const { std::cell::RefCell::new(Vec::new()) };
    }

    FIDDLE_SCRATCH.with(|cell| {
        let mut fiddle = cell.borrow_mut();
        let needed = total_quarts * 3;
        if fiddle.len() < needed {
            fiddle.resize(needed, 0.0);
        }
        let mut fiddle_ready = false;

        for sec in 0..sections_count {
            let sec_min_qy = 1 + sec * QUARTS_PER_SECTION;
            let first = padded_noise_biomes[q_index(0, sec_min_qy - 1, 0)];
            let mut uniform_section = true;
            'check_uniform: for qx in 0..PADDED_XZ {
                for qz in 0..PADDED_XZ {
                    let base = (qx * PADDED_XZ + qz) * y_size + (sec_min_qy - 1);
                    let slice = &padded_noise_biomes[base..base + PADDED_XZ];
                    if slice.iter().any(|&b| b != first) {
                        uniform_section = false;
                        break 'check_uniform;
                    }
                }
            }

            let sec_out = &mut out_sections[sec * SECTION_BLOCKS..(sec + 1) * SECTION_BLOCKS];
            if uniform_section {
                sec_out.fill(first);
                continue;
            }

            if !fiddle_ready {
                for qx in 0..PADDED_XZ {
                    let abs_qx = min_quart_x + qx as i32;
                    for qz in 0..PADDED_XZ {
                        let abs_qz = min_quart_z + qz as i32;
                        let col_base = (qx * PADDED_XZ + qz) * y_size;
                        for qy in 0..y_size {
                            let abs_qy = min_quart_y + qy as i32;
                            let fi = (col_base + qy) * 3;
                            let mut fs =
                                prepare_fiddle_seed(biome_zoom_seed, abs_qx, abs_qy, abs_qz);
                            fiddle[fi] = get_fiddle(fs);
                            fs = next_fiddle_seed(biome_zoom_seed, fs);
                            fiddle[fi + 1] = get_fiddle(fs);
                            fs = next_fiddle_seed(biome_zoom_seed, fs);
                            fiddle[fi + 2] = get_fiddle(fs);
                        }
                    }
                }
                fiddle_ready = true;
            }

            let min_block_x = (min_quart_x + 1) * 4;
            let min_block_y = (min_quart_y + sec_min_qy as i32) * 4;
            let min_block_z = (min_quart_z + 1) * 4;
            let base_qy = sec_min_qy - 1;

            for qx in 0..5usize {
                let from_x = (qx as i32 * 4 - 2).max(0) as usize;
                let to_x = ((qx as i32 * 4 + 2).min(16) - 1) as usize;
                for qz in 0..5usize {
                    let from_z = (qz as i32 * 4 - 2).max(0) as usize;
                    let to_z = ((qz as i32 * 4 + 2).min(16) - 1) as usize;
                    for qy in 0..5usize {
                        let from_y = (qy as i32 * 4 - 2).max(0) as usize;
                        let to_y = ((qy as i32 * 4 + 2).min(16) - 1) as usize;
                        let cy = base_qy + qy;
                        let b000 = padded_noise_biomes[q_index(qx, cy, qz)];
                        let cell_uniform = b000 == padded_noise_biomes[q_index(qx, cy, qz + 1)]
                            && b000 == padded_noise_biomes[q_index(qx, cy + 1, qz)]
                            && b000 == padded_noise_biomes[q_index(qx, cy + 1, qz + 1)]
                            && b000 == padded_noise_biomes[q_index(qx + 1, cy, qz)]
                            && b000 == padded_noise_biomes[q_index(qx + 1, cy, qz + 1)]
                            && b000 == padded_noise_biomes[q_index(qx + 1, cy + 1, qz)]
                            && b000 == padded_noise_biomes[q_index(qx + 1, cy + 1, qz + 1)];

                        if cell_uniform {
                            for ly in from_y..=to_y {
                                for lz in from_z..=to_z {
                                    let row = (ly << 8) | (lz << 4);
                                    sec_out[row + from_x..=row + to_x].fill(b000);
                                }
                            }
                            continue;
                        }

                        for lx in from_x..=to_x {
                            let abs_x = min_block_x + lx as i32 - 2;
                            let px = ((abs_x >> 2) - min_quart_x) as usize;
                            let fx = (abs_x & 3) as f64 * 0.25;
                            for lz in from_z..=to_z {
                                let abs_z = min_block_z + lz as i32 - 2;
                                let pz = ((abs_z >> 2) - min_quart_z) as usize;
                                let fz = (abs_z & 3) as f64 * 0.25;
                                for ly in from_y..=to_y {
                                    let abs_y = min_block_y + ly as i32 - 2;
                                    let py = ((abs_y >> 2) - min_quart_y) as usize;
                                    let fy = (abs_y & 3) as f64 * 0.25;

                                    let mut min_i = 0usize;
                                    let mut min_dist = f64::INFINITY;
                                    for i in 0..8usize {
                                        let x_even = (i & 4) == 0;
                                        let y_even = (i & 2) == 0;
                                        let z_even = (i & 1) == 0;
                                        let cx = if x_even { px } else { px + 1 };
                                        let ccy = if y_even { py } else { py + 1 };
                                        let cz = if z_even { pz } else { pz + 1 };
                                        let dx = if x_even { fx } else { fx - 1.0 };
                                        let dy = if y_even { fy } else { fy - 1.0 };
                                        let dz = if z_even { fz } else { fz - 1.0 };
                                        let fi = q_index(cx, ccy, cz) * 3;
                                        let tx = dx + fiddle[fi];
                                        let ty = dy + fiddle[fi + 1];
                                        let tz = dz + fiddle[fi + 2];
                                        let dist = tx * tx + ty * ty + tz * tz;
                                        if min_dist > dist {
                                            min_dist = dist;
                                            min_i = i;
                                        }
                                    }

                                    let bx = if (min_i & 4) == 0 { px } else { px + 1 };
                                    let by = if (min_i & 2) == 0 { py } else { py + 1 };
                                    let bz = if (min_i & 1) == 0 { pz } else { pz + 1 };
                                    sec_out[section_block_index(lx, ly, lz)] =
                                        padded_noise_biomes[q_index(bx, by, bz)];
                                }
                            }
                        }
                    }
                }
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn uniform_noise_biomes_upscale_fast_path() {
        let sections = 2usize;
        let y_size = sections * 4 + 2;
        let padded = vec![7u32; 6 * 6 * y_size];
        let mut out = vec![0u32; sections * SECTION_BLOCKS];
        upscale_chunk_biomes(&padded, sections, -1, -1, -1, 12345, &mut out);
        assert!(out.iter().all(|&b| b == 7));
    }

    #[test]
    fn non_uniform_noise_biomes_stay_within_input_set() {
        let sections = 1usize;
        let y_size = sections * 4 + 2;
        let mut padded = vec![1u32; 6 * 6 * y_size];
        for qx in 3..6 {
            for qz in 0..6 {
                for qy in 0..y_size {
                    padded[(qx * 6 + qz) * y_size + qy] = 2;
                }
            }
        }
        let mut out = vec![0u32; SECTION_BLOCKS];
        upscale_chunk_biomes(&padded, sections, -1, -1, -1, 999, &mut out);
        assert!(out.iter().any(|&b| b == 1));
        assert!(out.iter().any(|&b| b == 2));
        assert!(out.iter().all(|&b| b == 1 || b == 2));
    }

    #[test]
    fn climate_table_selects_closest_entry() {
        let table = ClimateTable {
            entries: vec![
                ClimateEntry {
                    temperature: ParamRange { min: -100, max: 0 },
                    humidity: ParamRange { min: 0, max: 100 },
                    continentalness: ParamRange { min: 0, max: 100 },
                    erosion: ParamRange { min: 0, max: 100 },
                    depth: ParamRange { min: 0, max: 100 },
                    weirdness: ParamRange { min: 0, max: 100 },
                    offset: 0,
                    biome_id: 10,
                },
                ClimateEntry {
                    temperature: ParamRange { min: 50, max: 150 },
                    humidity: ParamRange { min: 0, max: 100 },
                    continentalness: ParamRange { min: 0, max: 100 },
                    erosion: ParamRange { min: 0, max: 100 },
                    depth: ParamRange { min: 0, max: 100 },
                    weirdness: ParamRange { min: 0, max: 100 },
                    offset: 0,
                    biome_id: 20,
                },
            ],
        };
        let target = ClimatePoint {
            temperature: 80,
            humidity: 20,
            continentalness: 10,
            erosion: 5,
            depth: 0,
            weirdness: 0,
        };
        assert_eq!(table.find_nearest(target), 20);
    }
}
