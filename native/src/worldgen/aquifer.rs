use super::rng::{RandomSource, XoroshiroPositionalRandomFactory};

pub const CELL_AIR: u32 = 0;
pub const CELL_SOLID: u32 = u32::MAX;

const X_RANGE: i32 = 10;
const Y_RANGE: i32 = 9;
const Z_RANGE: i32 = 10;
const SAMPLE_OFFSET_X: i32 = -5;
const SAMPLE_OFFSET_Y: i32 = 1;
const SAMPLE_OFFSET_Z: i32 = -5;
const Y_SPACING: i32 = 12;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct FluidStatus {
    pub fluid_level: i32,
    pub fluid_state_id: u32,
}

impl FluidStatus {
    #[inline]
    pub fn at(self, block_y: i32) -> u32 {
        if block_y < self.fluid_level {
            self.fluid_state_id
        } else {
            CELL_AIR
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct AquiferConfig {
    pub sea_level: i32,
    pub lava_level: i32,
    pub water_state_id: u32,
    pub lava_state_id: u32,
    pub fluids_enabled: bool,
}

impl AquiferConfig {
    #[inline]
    pub fn global_fluid(&self, block_y: i32) -> FluidStatus {
        if !self.fluids_enabled {
            return FluidStatus {
                fluid_level: i32::MIN,
                fluid_state_id: CELL_AIR,
            };
        }
        if block_y < self.lava_level.min(self.sea_level) {
            FluidStatus {
                fluid_level: self.lava_level,
                fluid_state_id: self.lava_state_id,
            }
        } else {
            FluidStatus {
                fluid_level: self.sea_level,
                fluid_state_id: self.water_state_id,
            }
        }
    }

    #[inline]
    pub fn compute_substance_disabled(&self, block_y: i32, density: f32) -> u32 {
        if density > 0.0 {
            CELL_SOLID
        } else {
            self.global_fluid(block_y).at(block_y)
        }
    }
}

#[inline]
fn grid_x(block_coord: i32) -> i32 {
    block_coord >> 4
}

#[inline]
fn from_grid_x(grid_coord: i32, block_offset: i32) -> i32 {
    (grid_coord << 4) + block_offset
}

#[inline]
fn grid_y(block_coord: i32) -> i32 {
    block_coord.div_euclid(Y_SPACING)
}

#[inline]
fn from_grid_y(grid_coord: i32, block_offset: i32) -> i32 {
    grid_coord * Y_SPACING + block_offset
}

#[inline]
fn grid_z(block_coord: i32) -> i32 {
    block_coord >> 4
}

#[inline]
fn from_grid_z(grid_coord: i32, block_offset: i32) -> i32 {
    (grid_coord << 4) + block_offset
}

#[inline]
fn similarity(distance_sqr_1: i32, distance_sqr_2: i32) -> f64 {
    1.0 - (distance_sqr_2 - distance_sqr_1) as f64 / 25.0
}

#[inline]
fn flowing_update_similarity() -> f64 {
    similarity(100, 144)
}

pub struct NoiseBasedAquifer {
    config: AquiferConfig,
    positional_rng: XoroshiroPositionalRandomFactory,
    min_grid_x: i32,
    min_grid_y: i32,
    min_grid_z: i32,
    grid_size_x: usize,
    grid_size_z: usize,
    skip_sampling_above_y: i32,
    location_cache: Vec<[i32; 3]>,
    location_valid: Vec<bool>,
    status_cache: Vec<Option<FluidStatus>>,
    pub should_schedule_fluid_update: bool,
}

impl NoiseBasedAquifer {
    pub fn new(
        config: AquiferConfig,
        positional_rng: XoroshiroPositionalRandomFactory,
        min_block_x: i32,
        min_block_y: i32,
        min_block_z: i32,
        max_block_x: i32,
        max_block_y: i32,
        max_block_z: i32,
        max_adjusted_surface_level: i32,
    ) -> Self {
        let min_grid_x = grid_x(min_block_x + SAMPLE_OFFSET_X);
        let max_grid_x = grid_x(max_block_x + SAMPLE_OFFSET_X) + 1;
        let grid_size_x = (max_grid_x - min_grid_x + 1).max(1) as usize;

        let min_grid_y = grid_y(min_block_y + SAMPLE_OFFSET_Y) - 1;
        let max_grid_y = grid_y(max_block_y + SAMPLE_OFFSET_Y) + 1;
        let grid_size_y = (max_grid_y - min_grid_y + 1).max(1) as usize;

        let min_grid_z = grid_z(min_block_z + SAMPLE_OFFSET_Z);
        let max_grid_z = grid_z(max_block_z + SAMPLE_OFFSET_Z) + 1;
        let grid_size_z = (max_grid_z - min_grid_z + 1).max(1) as usize;

        let total = grid_size_x * grid_size_y * grid_size_z;
        let skip_grid_y = grid_y(max_adjusted_surface_level + 12) + 1;
        let skip_sampling_above_y = from_grid_y(skip_grid_y, 11) - 1;

        Self {
            config,
            positional_rng,
            min_grid_x,
            min_grid_y,
            min_grid_z,
            grid_size_x,
            grid_size_z,
            skip_sampling_above_y,
            location_cache: vec![[0, 0, 0]; total],
            location_valid: vec![false; total],
            status_cache: vec![None; total],
            should_schedule_fluid_update: false,
        }
    }

    #[inline]
    fn grid_index(&self, gx: i32, gy: i32, gz: i32) -> usize {
        let x = (gx - self.min_grid_x) as usize;
        let y = (gy - self.min_grid_y) as usize;
        let z = (gz - self.min_grid_z) as usize;
        (y * self.grid_size_z + z) * self.grid_size_x + x
    }

    fn get_or_compute_status<S>(
        &mut self,
        index: usize,
        block_x: i32,
        block_y: i32,
        block_z: i32,
        sample_noise: &mut S,
    ) -> FluidStatus
    where
        S: FnMut(i32, i32, i32) -> (f64, f64, f64, f64),
    {
        if let Some(existing) = self.status_cache[index] {
            return existing;
        }
        let global = self.config.global_fluid(block_y);
        let status = if !self.config.fluids_enabled {
            global
        } else {
            let (_barrier, floodedness, spread, lava) = sample_noise(block_x, block_y, block_z);
            if floodedness > 0.5 && block_y < self.config.sea_level - 12 {
                let offset = (spread * 16.0).floor() as i32;
                let level = (block_y + offset).min(self.config.sea_level);
                let fluid_state_id = if block_y < self.config.lava_level + 24 && lava > 0.85 {
                    self.config.lava_state_id
                } else {
                    self.config.water_state_id
                };
                FluidStatus {
                    fluid_level: level,
                    fluid_state_id,
                }
            } else {
                global
            }
        };
        self.status_cache[index] = Some(status);
        status
    }

    fn calculate_pressure<B>(
        &self,
        block_x: i32,
        block_y: i32,
        block_z: i32,
        cached_barrier: &mut Option<f64>,
        s1: FluidStatus,
        s2: FluidStatus,
        sample_barrier: &mut B,
    ) -> f64
    where
        B: FnMut(i32, i32, i32) -> f64,
    {
        let t1 = s1.at(block_y);
        let t2 = s2.at(block_y);
        if (t1 == self.config.lava_state_id && t2 == self.config.water_state_id)
            || (t1 == self.config.water_state_id && t2 == self.config.lava_state_id)
        {
            return 2.0;
        }
        let diff = (s1.fluid_level - s2.fluid_level).abs();
        if diff == 0 {
            return 0.0;
        }
        let avg_y = 0.5 * (s1.fluid_level + s2.fluid_level) as f64;
        let above = block_y as f64 + 0.5 - avg_y;
        let base = diff as f64 / 2.0;
        let dist = base - above.abs();
        let gradient = if above > 0.0 {
            if dist > 0.0 {
                dist / 1.5
            } else {
                dist / 2.5
            }
        } else {
            let center = 3.0 + dist;
            if center > 0.0 {
                center / 3.0
            } else {
                center / 10.0
            }
        };
        let noise_val = if !(-2.0..=2.0).contains(&gradient) {
            0.0
        } else if let Some(v) = *cached_barrier {
            v
        } else {
            let v = sample_barrier(block_x, block_y, block_z);
            *cached_barrier = Some(v);
            v
        };
        2.0 * (noise_val + gradient)
    }

    pub fn compute_substance<S, B>(
        &mut self,
        block_x: i32,
        block_y: i32,
        block_z: i32,
        density: f64,
        sample_noise: &mut S,
        sample_barrier: &mut B,
    ) -> u32
    where
        S: FnMut(i32, i32, i32) -> (f64, f64, f64, f64),
        B: FnMut(i32, i32, i32) -> f64,
    {
        if density > 0.0 {
            self.should_schedule_fluid_update = false;
            return CELL_SOLID;
        }
        let global = self.config.global_fluid(block_y);
        if block_y > self.skip_sampling_above_y {
            self.should_schedule_fluid_update = false;
            return global.at(block_y);
        }
        if global.at(block_y) == self.config.lava_state_id && self.config.fluids_enabled {
            self.should_schedule_fluid_update = false;
            return self.config.lava_state_id;
        }

        let x_anchor = grid_x(block_x + SAMPLE_OFFSET_X);
        let y_anchor = grid_y(block_y + SAMPLE_OFFSET_Y);
        let z_anchor = grid_z(block_z + SAMPLE_OFFSET_Z);

        let mut d1 = i32::MAX;
        let mut d2 = i32::MAX;
        let mut d3 = i32::MAX;
        let mut d4 = i32::MAX;
        let mut i1 = 0usize;
        let mut i2 = 0usize;
        let mut i3 = 0usize;
        let mut i4 = 0usize;

        for x1 in 0..=1 {
            for y1 in -1..=1 {
                for z1 in 0..=1 {
                    let sgx = x_anchor + x1;
                    let sgy = y_anchor + y1;
                    let sgz = z_anchor + z1;
                    let idx = self.grid_index(sgx, sgy, sgz);
                    let loc = if self.location_valid[idx] {
                        self.location_cache[idx]
                    } else {
                        let mut rng = self.positional_rng.at(sgx, sgy, sgz);
                        let p = [
                            from_grid_x(sgx, rng.next_i32_bounded(X_RANGE)),
                            from_grid_y(sgy, rng.next_i32_bounded(Y_RANGE)),
                            from_grid_z(sgz, rng.next_i32_bounded(Z_RANGE)),
                        ];
                        self.location_cache[idx] = p;
                        self.location_valid[idx] = true;
                        p
                    };
                    let dx = loc[0] - block_x;
                    let dy = loc[1] - block_y;
                    let dz = loc[2] - block_z;
                    let dist = dx * dx + dy * dy + dz * dz;
                    if d1 >= dist {
                        i4 = i3;
                        i3 = i2;
                        i2 = i1;
                        i1 = idx;
                        d4 = d3;
                        d3 = d2;
                        d2 = d1;
                        d1 = dist;
                    } else if d2 >= dist {
                        i4 = i3;
                        i3 = i2;
                        i2 = idx;
                        d4 = d3;
                        d3 = d2;
                        d2 = dist;
                    } else if d3 >= dist {
                        i4 = i3;
                        i3 = idx;
                        d4 = d3;
                        d3 = dist;
                    } else if d4 >= dist {
                        i4 = idx;
                        d4 = dist;
                    }
                }
            }
        }

        let s1 = self.get_or_compute_status(i1, block_x, block_y, block_z, sample_noise);
        let sim12 = similarity(d1, d2);
        let fluid_state = s1.at(block_y);
        let actual = if self.config.fluids_enabled {
            fluid_state
        } else {
            CELL_AIR
        };
        let flow_sim = flowing_update_similarity();

        if sim12 <= 0.0 {
            self.should_schedule_fluid_update = if sim12 >= flow_sim {
                let s2 = self.get_or_compute_status(i2, block_x, block_y, block_z, sample_noise);
                s1 != s2
            } else {
                false
            };
            return actual;
        }
        if fluid_state == self.config.water_state_id
            && self.config.global_fluid(block_y - 1).at(block_y - 1) == self.config.lava_state_id
        {
            self.should_schedule_fluid_update = true;
            return actual;
        }

        let mut cached_barrier = None;
        let s2 = self.get_or_compute_status(i2, block_x, block_y, block_z, sample_noise);
        let b12 = sim12
            * self.calculate_pressure(
                block_x,
                block_y,
                block_z,
                &mut cached_barrier,
                s1,
                s2,
                sample_barrier,
            );
        if density + b12 > 0.0 {
            self.should_schedule_fluid_update = false;
            return CELL_SOLID;
        }

        let s3 = self.get_or_compute_status(i3, block_x, block_y, block_z, sample_noise);
        let sim13 = similarity(d1, d3);
        if sim13 > 0.0 {
            let b13 = sim12
                * sim13
                * self.calculate_pressure(
                    block_x,
                    block_y,
                    block_z,
                    &mut cached_barrier,
                    s1,
                    s3,
                    sample_barrier,
                );
            if density + b13 > 0.0 {
                self.should_schedule_fluid_update = false;
                return CELL_SOLID;
            }
        }

        let sim23 = similarity(d2, d3);
        if sim23 > 0.0 {
            let b23 = sim12
                * sim23
                * self.calculate_pressure(
                    block_x,
                    block_y,
                    block_z,
                    &mut cached_barrier,
                    s2,
                    s3,
                    sample_barrier,
                );
            if density + b23 > 0.0 {
                self.should_schedule_fluid_update = false;
                return CELL_SOLID;
            }
        }

        let may_flow_12 = s1 != s2;
        let may_flow_23 = sim23 >= flow_sim && s2 != s3;
        let may_flow_13 = sim13 >= flow_sim && s1 != s3;
        self.should_schedule_fluid_update = if may_flow_12 || may_flow_23 || may_flow_13 {
            true
        } else if sim13 >= flow_sim && similarity(d1, d4) >= flow_sim {
            let s4 = self.get_or_compute_status(i4, block_x, block_y, block_z, sample_noise);
            s1 != s4
        } else {
            false
        };
        actual
    }
}

#[derive(Clone, Debug)]
pub struct ColumnBuffer {
    pub min_block_y: i32,
    pub blocks: Vec<u32>,
    pub fluid_updates: Vec<u64>,
    pub top_index_y: i32,
    pub surface_gradient_x: i32,
    pub surface_gradient_z: i32,
}

impl ColumnBuffer {
    pub fn new(min_block_y: i32, height: usize) -> Self {
        Self {
            min_block_y,
            blocks: vec![CELL_AIR; height],
            fluid_updates: vec![0u64; (height + 63) / 64],
            top_index_y: -1,
            surface_gradient_x: 0,
            surface_gradient_z: 0,
        }
    }

    #[inline]
    pub fn clear(&mut self) {
        self.blocks.fill(CELL_AIR);
        self.fluid_updates.fill(0);
        self.top_index_y = -1;
        self.surface_gradient_x = 0;
        self.surface_gradient_z = 0;
    }

    #[inline]
    pub fn set_fluid_update(&mut self, index_y: usize) {
        self.fluid_updates[index_y >> 6] |= 1u64 << (index_y & 63);
    }

    #[inline]
    pub fn has_fluid_update(&self, index_y: usize) -> bool {
        (self.fluid_updates[index_y >> 6] & (1u64 << (index_y & 63))) != 0
    }

    pub fn build_single_pass<F>(&mut self, densities: &[f32], mut substance_fn: F)
    where
        F: FnMut(i32, f32) -> (u32, bool),
    {
        self.clear();
        let height = densities.len().min(self.blocks.len());
        let mut top = -1i32;
        for iy in 0..height {
            let block_y = self.min_block_y + iy as i32;
            let (cell, schedule_fluid) = substance_fn(block_y, densities[iy]);
            if cell != CELL_AIR {
                self.blocks[iy] = cell;
                top = iy as i32;
                if cell != CELL_SOLID && schedule_fluid {
                    self.set_fluid_update(iy);
                }
            }
        }
        self.top_index_y = top;
    }

    pub fn ceiling_below_index(&self, index_y: usize) -> i32 {
        for probe in (0..index_y).rev() {
            if self.blocks[probe] != CELL_SOLID {
                return (probe + 1) as i32;
            }
        }
        i32::MIN / 2
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn single_pass_column_tracks_solid_fluid_and_top() {
        let cfg = AquiferConfig {
            sea_level: 63,
            lava_level: -54,
            water_state_id: 42,
            lava_state_id: 99,
            fluids_enabled: true,
        };
        let densities = [1.0, 1.0, -0.5, -0.5, -0.5];
        let mut col = ColumnBuffer::new(60, 5);
        col.build_single_pass(&densities, |y, d| {
            let s = cfg.compute_substance_disabled(y, d);
            (s, s == 42)
        });
        assert_eq!(col.blocks[0], CELL_SOLID);
        assert_eq!(col.blocks[1], CELL_SOLID);
        assert_eq!(col.blocks[2], 42);
        assert_eq!(col.blocks[3], CELL_AIR);
        assert_eq!(col.top_index_y, 2);
        assert!(col.has_fluid_update(2));
        assert!(!col.has_fluid_update(3));
    }

    #[test]
    fn noise_based_aquifer_returns_solid_and_skips_above_surface() {
        let cfg = AquiferConfig {
            sea_level: 63,
            lava_level: -54,
            water_state_id: 42,
            lava_state_id: 99,
            fluids_enabled: true,
        };
        let rng = XoroshiroPositionalRandomFactory::new(12345, 67890);
        let mut aq = NoiseBasedAquifer::new(cfg, rng, 0, -64, 0, 15, 319, 15, 64);
        let solid = aq.compute_substance(
            4,
            20,
            4,
            0.5,
            &mut |_, _, _| (0.0, 0.0, 0.0, 0.0),
            &mut |_, _, _| 0.0,
        );
        assert_eq!(solid, CELL_SOLID);
        let sky = aq.compute_substance(
            4,
            200,
            4,
            -1.0,
            &mut |_, _, _| (0.0, 0.0, 0.0, 0.0),
            &mut |_, _, _| 0.0,
        );
        assert_eq!(sky, CELL_AIR);
        assert!(!aq.should_schedule_fluid_update);
    }
}
