use super::density::DensityVolume;
use super::v2_density::{
    decode_noise_layer, DensityProgramV2, Node, SplineNode, OP_BLENDED_NOISE, OP_END_ISLAND,
    OP_FIND_TOP_SURFACE,
};
use super::v2_interval::{DensityBounds, IntervalBounds};
use super::v2_noise::{NoiseStackV2, PosFactory};
use super::v2_surface::{
    clamped_map, decode_surface, mth_map, BiomeNoises, BiomeProps, ColumnNoiseCache, EvalCtx,
    SurfaceEnv, SurfaceProgram, Zone,
};

pub static CSP_GLOBAL: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

pub fn set_csp_global(enabled: bool) {
    CSP_GLOBAL.store(enabled, std::sync::atomic::Ordering::Relaxed);
}

pub const SOLID: u32 = u32::MAX;
pub const AIR: u32 = 0;
pub const WAY_BELOW_MIN_Y: i32 = -2032 << 4;

struct ChunkScratch {
    final_density: Vec<f32>,
    levels: Vec<f32>,
    column_max_ys: Vec<i32>,
    column_blocks: Vec<u32>,
    column_fluid_updates: Vec<bool>,
    column_cache: ColumnNoiseCache,
}

impl ChunkScratch {
    fn new() -> Self {
        Self {
            final_density: Vec::new(),
            levels: Vec::new(),
            column_max_ys: Vec::new(),
            column_blocks: Vec::new(),
            column_fluid_updates: Vec::new(),
            column_cache: ColumnNoiseCache::empty(),
        }
    }
}

thread_local! {
    static CHUNK_SCRATCH: std::cell::RefCell<ChunkScratch> =
        std::cell::RefCell::new(ChunkScratch::new());
}

struct SurfaceCache {
    base_qx: i32,
    base_qz: i32,
    width: i32,
    height: i32,
    values: Vec<i32>,
}

impl SurfaceCache {
    fn empty() -> Self {
        Self {
            base_qx: 0,
            base_qz: 0,
            width: 0,
            height: 0,
            values: Vec::new(),
        }
    }

    fn new(min_block_x: i32, min_block_z: i32, max_block_x: i32, max_block_z: i32) -> Self {
        let base_qx = ((min_block_x - 128) >> 2) << 2;
        let base_qz = ((min_block_z - 128) >> 2) << 2;
        let max_qx = ((max_block_x + 128) >> 2) << 2;
        let max_qz = ((max_block_z + 128) >> 2) << 2;
        let width = ((max_qx - base_qx) >> 2) + 1;
        let height = ((max_qz - base_qz) >> 2) + 1;
        Self {
            base_qx,
            base_qz,
            width,
            height,
            values: vec![i32::MIN; (width * height) as usize],
        }
    }

    fn get(&self, qx: i32, qz: i32) -> Option<i32> {
        let ix = (qx - self.base_qx) >> 2;
        let iz = (qz - self.base_qz) >> 2;
        if ix < 0 || iz < 0 || ix >= self.width || iz >= self.height {
            return None;
        }
        let v = self.values[(iz * self.width + ix) as usize];
        if v == i32::MIN {
            None
        } else {
            Some(v)
        }
    }

    fn set(&mut self, qx: i32, qz: i32, value: i32) {
        let ix = (qx - self.base_qx) >> 2;
        let iz = (qz - self.base_qz) >> 2;
        if ix < 0 || iz < 0 || ix >= self.width || iz >= self.height {
            return;
        }
        self.values[(iz * self.width + ix) as usize] = value;
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct PaletteFlags {
    pub is_fluid: bool,
    pub is_uncarvable: bool,
    pub is_dirt: bool,
}

#[derive(Clone, Copy, Debug)]
pub struct AquiferRoots {
    pub barrier: usize,
    pub floodedness: usize,
    pub spread: usize,
    pub lava: usize,
    pub exclusion: usize,
    pub surface_level: usize,
}

#[derive(Clone, Copy, Debug)]
pub struct Carry {
    pub min_y: i32,
    pub height: i32,
    pub flags: u8,
    pub sea_level: i32,
    pub lava_level: i32,
    pub water_id: u32,
    pub lava_id: u32,
    pub final_root: usize,
    pub prelim_root: usize,
    pub chunk_surface_root: usize,
    pub aquifer: Option<AquiferRoots>,
    pub aquifer_factory: PosFactory,
    pub surface_noise: usize,
    pub surface_secondary: usize,
    pub clay_offset: usize,
    pub ext_stacks: [usize; 6],
    pub surface_factory: PosFactory,
    pub ore_factory: PosFactory,
    pub eroded_hash: u64,
    pub frozen_hash: u64,
    pub deep_frozen_hash: u64,
    pub packed_ice: u32,
    pub snow_block: u32,
    pub default_id: u32,
}

pub struct PlanV2 {
    pub carry: Carry,
    pub clay_bands: Vec<u32>,
    pub palette: Vec<PaletteFlags>,
    pub program: DensityProgramV2,
    pub surface: SurfaceProgram,
}

fn read_factory(r: &mut super::v2_surface::Reader) -> Result<PosFactory, String> {
    let kind = r.u8()?;
    let lo = r.u64()?;
    let hi = r.u64()?;
    Ok(if kind == 1 {
        PosFactory::Legacy { seed: lo }
    } else {
        PosFactory::Xoro { lo, hi }
    })
}

pub fn decode_plan(bytes: &[u8]) -> Result<PlanV2, String> {
    let mut r = super::v2_surface::Reader::new(bytes);
    let magic = r.bytes(4)?;
    if magic != b"FCV2" {
        return Err("bad plan magic".to_string());
    }
    let version = r.u32()?;
    if version != 1 {
        return Err(format!("unsupported plan version {}", version));
    }
    let flags = r.u8()?;
    let sea_level = r.i32()?;
    let lava_level = r.i32()?;
    let min_y = r.i32()?;
    let height = r.i32()?;
    let water_id = r.u32()?;
    let lava_id = r.u32()?;
    let final_root = r.u32()? as usize;
    let prelim_root = r.u32()? as usize;
    let chunk_surface_root = r.u32()? as usize;
    let has_aquifer = r.u8()?;
    let aquifer = if has_aquifer != 0 {
        Some(AquiferRoots {
            barrier: r.u32()? as usize,
            floodedness: r.u32()? as usize,
            spread: r.u32()? as usize,
            lava: r.u32()? as usize,
            exclusion: r.u32()? as usize,
            surface_level: r.u32()? as usize,
        })
    } else {
        None
    };
    let aquifer_factory = read_factory(&mut r)?;
    let surface_noise = r.u32()? as usize;
    let surface_secondary = r.u32()? as usize;
    let clay_offset = r.u32()? as usize;
    let mut ext_stacks = [0usize; 6];
    for s in ext_stacks.iter_mut() {
        *s = r.u32()? as usize;
    }
    let surface_factory = read_factory(&mut r)?;
    let ore_factory = read_factory(&mut r)?;
    let mut clay_bands = Vec::with_capacity(192);
    for _ in 0..192 {
        clay_bands.push(r.u32()?);
    }
    let eroded_hash = r.u64()?;
    let frozen_hash = r.u64()?;
    let deep_frozen_hash = r.u64()?;
    let packed_ice = r.u32()?;
    let snow_block = r.u32()?;
    let default_id = r.u32()?;
    let palette_len = r.u32()? as usize;
    let mut palette = Vec::with_capacity(palette_len);
    for _ in 0..palette_len {
        let f = r.u8()?;
        palette.push(PaletteFlags {
            is_fluid: f & 1 != 0,
            is_uncarvable: f & 2 != 0,
            is_dirt: f & 4 != 0,
        });
    }
    let stack_count = r.u32()? as usize;
    let mut noises = Vec::with_capacity(stack_count);
    for _ in 0..stack_count {
        let layer_count = r.u32()? as usize;
        let mut layers = Vec::with_capacity(layer_count);
        for _ in 0..layer_count {
            let kind = r.u8()?;
            let freq = r.f64()?;
            let amp = r.f32()?;
            let offset_scale = r.f64()?;
            let has_fudge = r.u8()? != 0;
            let fudge = if has_fudge { Some(r.f64()?) } else { None };
            let (lo, hi, raw_perms, raw_offsets) = if kind == 2 {
                let b = r.bytes(256)?;
                let mut perms = [0u8; 256];
                perms.copy_from_slice(b);
                let offsets = [r.f64()?, r.f64()?, r.f64()?];
                (0u64, 0u64, Some(perms), Some(offsets))
            } else {
                (r.u64()?, r.u64()?, None, None)
            };
            let layer = decode_noise_layer(
                kind,
                freq,
                amp,
                offset_scale,
                fudge,
                lo,
                hi,
                raw_perms,
                raw_offsets,
            )
            .ok_or_else(|| "bad noise layer".to_string())?;
            layers.push(layer);
        }
        noises.push(NoiseStackV2 { layers });
    }
    let node_count = r.u32()? as usize;
    let mut nodes = Vec::with_capacity(node_count);
    for _ in 0..node_count {
        let op = r.u8()?;
        let mut a = [0.0_f64; 8];
        for v in a.iter_mut() {
            *v = r.f64()?;
        }
        nodes.push(Node { op, a });
    }
    {
        let mut blended_stacks: Vec<bool> = vec![false; noises.len()];
        for n in &nodes {
            if n.op == OP_BLENDED_NOISE {
                for k in 0..3 {
                    let idx = n.a[k] as usize;
                    if idx < blended_stacks.len() {
                        blended_stacks[idx] = true;
                    }
                }
            }
        }
        for (idx, stack) in noises.iter_mut().enumerate() {
            if !blended_stacks[idx] {
                stack.prune_insignificant();
            }
        }
    }
    let spline_count = r.u32()? as usize;
    let mut splines = Vec::with_capacity(spline_count);
    for _ in 0..spline_count {
        let kind = r.u8()?;
        if kind == 0 {
            splines.push(SplineNode::Constant(r.f32()?));
        } else {
            let coordinate = r.u32()? as usize;
            let n = r.u32()? as usize;
            let mut locations = Vec::with_capacity(n);
            for _ in 0..n {
                locations.push(r.f32()?);
            }
            let mut derivatives = Vec::with_capacity(n);
            for _ in 0..n {
                derivatives.push(r.f32()?);
            }
            let mut values = Vec::with_capacity(n);
            for _ in 0..n {
                values.push(r.u32()? as usize);
            }
            splines.push(SplineNode::Multipoint {
                coordinate,
                locations,
                derivatives,
                values,
            });
        }
    }
    let surface = decode_surface(r.rest())?;
    let program = DensityProgramV2 {
        noises,
        nodes,
        splines,
    };
    if height <= 0 || height % 16 != 0 {
        return Err("bad height".to_string());
    }
    let carry = Carry {
        min_y,
        height,
        flags,
        sea_level,
        lava_level,
        water_id,
        lava_id,
        final_root,
        prelim_root,
        chunk_surface_root,
        aquifer,
        aquifer_factory,
        surface_noise,
        surface_secondary,
        clay_offset,
        ext_stacks,
        surface_factory,
        ore_factory,
        eroded_hash,
        frozen_hash,
        deep_frozen_hash,
        packed_ice,
        snow_block,
        default_id,
    };
    Ok(PlanV2 {
        carry,
        clay_bands,
        palette,
        program,
        surface,
    })
}

#[derive(Clone, Copy, Debug)]
struct FluidStatus {
    fluid_level: i32,
    fluid_type: u32,
}

impl FluidStatus {
    fn at(&self, y: i32) -> u32 {
        if y < self.fluid_level {
            self.fluid_type
        } else {
            AIR
        }
    }
}

struct AquiferV2<'a> {
    program: &'a DensityProgramV2,
    roots: AquiferRoots,
    min_grid_x: i32,
    min_grid_y: i32,
    min_grid_z: i32,
    grid_size_x: i32,
    grid_size_z: i32,
    locations: Vec<Option<[i32; 3]>>,
    statuses: Vec<Option<FluidStatus>>,
    surface_cache: SurfaceCache,
    skip_above_y: i32,
    factory: PosFactory,
    sea_level: i32,
    lava_level: i32,
    water_id: u32,
    lava_id: u32,
    fluids_enabled: bool,
    should_schedule: bool,
    last_anchor: (i32, i32, i32),
    last_cells: [(usize, [i32; 3]); 12],
}

const SURFACE_SAMPLING_OFFSETS: [(i32, i32); 13] = [
    (0, 0),
    (-2, -1),
    (-1, -1),
    (0, -1),
    (1, -1),
    (-3, 0),
    (-2, 0),
    (-1, 0),
    (1, 0),
    (-2, 1),
    (-1, 1),
    (0, 1),
    (1, 1),
];

const FLOWING_UPDATE_SIMILARITY: f64 = -0.76;

impl<'a> AquiferV2<'a> {
    #[allow(clippy::too_many_arguments)]
    fn new(
        program: &'a DensityProgramV2,
        roots: AquiferRoots,
        factory: PosFactory,
        min_block_x: i32,
        min_block_y: i32,
        min_block_z: i32,
        max_block_x: i32,
        max_block_y: i32,
        max_block_z: i32,
        sea_level: i32,
        lava_level: i32,
        water_id: u32,
        lava_id: u32,
        fluids_enabled: bool,
        surface_seed: Option<(SurfaceCache, i32)>,
    ) -> Self {
        let min_grid_x = (min_block_x - 5) >> 4;
        let max_grid_x = ((max_block_x - 5) >> 4) + 1;
        let grid_size_x = max_grid_x - min_grid_x + 1;
        let min_grid_y = (min_block_y + 1).div_euclid(12) - 1;
        let max_grid_y = ((max_block_y + 1).div_euclid(12)) + 1;
        let grid_size_y = max_grid_y - min_grid_y + 1;
        let min_grid_z = (min_block_z - 5) >> 4;
        let max_grid_z = ((max_block_z - 5) >> 4) + 1;
        let grid_size_z = max_grid_z - min_grid_z + 1;
        let total = (grid_size_x * grid_size_y * grid_size_z) as usize;
        let mut aq = Self {
            program,
            roots,
            min_grid_x,
            min_grid_y,
            min_grid_z,
            grid_size_x,
            grid_size_z,
            locations: vec![None; total],
            statuses: vec![None; total],
            surface_cache: SurfaceCache::empty(),
            skip_above_y: i32::MIN,
            factory,
            sea_level,
            lava_level,
            water_id,
            lava_id,
            fluids_enabled,
            should_schedule: false,
            last_anchor: (i32::MIN, i32::MIN, i32::MIN),
            last_cells: [(0, [0, 0, 0]); 12],
        };
        let max_surface = if let Some((cache, seeded_max)) = surface_seed {
            aq.surface_cache = cache;
            seeded_max + 32
        } else {
            aq.surface_cache =
                SurfaceCache::new(min_block_x, min_block_z, max_block_x, max_block_z);
            aq.max_surface_level(
                (min_grid_x << 4) + 0,
                (min_grid_z << 4) + 0,
                (max_grid_x << 4) + 9,
                (max_grid_z << 4) + 9,
            )
        };
        let max_adjusted = max_surface + 8;
        let skip_grid_y = (max_adjusted + 12).div_euclid(12) + 1;
        aq.skip_above_y = skip_grid_y * 12 + 11 - 1;
        aq
    }

    fn global_fluid_at(&self, _x: i32, y: i32, _z: i32) -> FluidStatus {
        if !self.fluids_enabled {
            return FluidStatus {
                fluid_level: i32::MIN,
                fluid_type: AIR,
            };
        }
        if y < (-54).min(self.sea_level) {
            FluidStatus {
                fluid_level: self.lava_level,
                fluid_type: self.lava_id,
            }
        } else {
            FluidStatus {
                fluid_level: self.sea_level,
                fluid_type: self.water_id,
            }
        }
    }

    fn surface_level(&mut self, block_x: i32, block_z: i32) -> i32 {
        let qx = (block_x >> 2) << 2;
        let qz = (block_z >> 2) << 2;
        if let Some(v) = self.surface_cache.get(qx, qz) {
            return v;
        }
        let val = self.program.eval_point(self.roots.surface_level, qx, 0, qz);
        let v = val.floor() as i32;
        self.surface_cache.set(qx, qz, v);
        v
    }

    fn max_surface_level(
        &mut self,
        min_block_x: i32,
        min_block_z: i32,
        max_block_x: i32,
        max_block_z: i32,
    ) -> i32 {
        let min_qx = min_block_x >> 2;
        let max_qx = max_block_x >> 2;
        let min_qz = min_block_z >> 2;
        let max_qz = max_block_z >> 2;
        let vol = DensityVolume::with_step(
            (max_qx - min_qx + 1) as usize,
            1,
            (max_qz - min_qz + 1) as usize,
            min_qx * 4,
            0,
            min_qz * 4,
            4,
            1,
            4,
        );
        let vals = self.program.eval_sub(&vol, self.roots.surface_level);
        let mut max_y = i32::MIN;
        let mut idx = 0usize;
        for x in 0..vol.size_x {
            for z in 0..vol.size_z {
                let level = vals[idx].floor() as i32;
                idx += 1;
                let qx = vol.block_x(x);
                let qz = vol.block_z(z);
                self.surface_cache.set(qx, qz, level);
                if level > max_y {
                    max_y = level;
                }
            }
        }
        max_y
    }

    fn get_index(&self, gx: i32, gy: i32, gz: i32) -> usize {
        let x = gx - self.min_grid_x;
        let y = gy - self.min_grid_y;
        let z = gz - self.min_grid_z;
        ((y * self.grid_size_z + z) * self.grid_size_x + x) as usize
    }

    fn get_status(&mut self, index: usize) -> FluidStatus {
        if let Some(s) = self.statuses[index] {
            return s;
        }
        let loc = self.locations[index].unwrap_or([0, 0, 0]);
        let s = self.compute_fluid(loc[0], loc[1], loc[2]);
        self.statuses[index] = Some(s);
        s
    }

    fn compute_fluid(&mut self, x: i32, y: i32, z: i32) -> FluidStatus {
        let global_fluid = self.global_fluid_at(x, y, z);
        let mut lowest = i32::MAX;
        let top = y + 12;
        let bottom = y - 12;
        let mut center_under = false;
        for (ox, oz) in SURFACE_SAMPLING_OFFSETS {
            let sample_x = x + (ox << 4);
            let sample_z = z + (oz << 4);
            let surface = self.surface_level(sample_x, sample_z);
            let adjusted = surface + 8;
            let start = ox == 0 && oz == 0;
            if start && bottom > adjusted {
                return global_fluid;
            }
            let pokes = top > adjusted;
            if pokes || start {
                let gfs = self.global_fluid_at(sample_x, adjusted, sample_z);
                if gfs.at(adjusted) != AIR {
                    if start {
                        center_under = true;
                    }
                    if pokes {
                        return gfs;
                    }
                }
            }
            if surface < lowest {
                lowest = surface;
            }
        }
        let fluid_surface = self.compute_surface_level(x, y, z, global_fluid, lowest, center_under);
        let fluid_type = self.compute_fluid_type(x, y, z, global_fluid, fluid_surface);
        FluidStatus {
            fluid_level: fluid_surface,
            fluid_type,
        }
    }

    fn compute_surface_level(
        &self,
        x: i32,
        y: i32,
        z: i32,
        global_fluid: FluidStatus,
        lowest: i32,
        center_under: bool,
    ) -> i32 {
        let (partially, fully);
        if self.program.eval_point(self.roots.exclusion, x, y, z) as f64 > 0.0 {
            partially = -1.0;
            fully = -1.0;
        } else {
            let distance = (lowest + 8) - y;
            let factor = if center_under {
                clamped_map(distance as f64, 0.0, 64.0, 1.0, 0.0)
            } else {
                0.0
            };
            let flooded =
                (self.program.eval_point(self.roots.floodedness, x, y, z) as f64).clamp(-1.0, 1.0);
            let fully_th = mth_map(factor, 1.0, 0.0, -0.3, 0.8);
            let partially_th = mth_map(factor, 1.0, 0.0, -0.8, 0.4);
            partially = flooded - partially_th;
            fully = flooded - fully_th;
        }
        if fully > 0.0 {
            global_fluid.fluid_level
        } else if partially > 0.0 {
            self.compute_randomized_surface_level(x, y, z, lowest)
        } else {
            WAY_BELOW_MIN_Y
        }
    }

    fn compute_randomized_surface_level(&self, x: i32, y: i32, z: i32, lowest: i32) -> i32 {
        let cx = x.div_euclid(16);
        let cy = y.div_euclid(40);
        let cz = z.div_euclid(16);
        let middle = cy * 40 + 20;
        let spread =
            (self.program.eval_point(self.roots.spread, cx, cy, cz) as f64) * 10.0_f32 as f64;
        let quantized = ((spread / 3.0).floor() as i32) * 3;
        let target = middle + quantized;
        lowest.min(target)
    }

    fn compute_fluid_type(
        &self,
        x: i32,
        y: i32,
        z: i32,
        global_fluid: FluidStatus,
        fluid_surface: i32,
    ) -> u32 {
        let mut fluid_type = global_fluid.fluid_type;
        if fluid_surface <= -10
            && fluid_surface != WAY_BELOW_MIN_Y
            && global_fluid.fluid_type != self.lava_id
        {
            let cx = x.div_euclid(64);
            let cy = y.div_euclid(40);
            let cz = z.div_euclid(64);
            let lava_noise = self.program.eval_point(self.roots.lava, cx, cy, cz) as f64;
            if lava_noise.abs() > 0.3 {
                fluid_type = self.lava_id;
            }
        }
        fluid_type
    }

    fn similar(d1: i32, d2: i32) -> f64 {
        1.0 - (d2 - d1) as f64 / 25.0
    }

    fn compute_substance(&mut self, x: i32, y: i32, z: i32, density: f64) -> u32 {
        if density > 0.0 {
            self.should_schedule = false;
            return SOLID;
        }
        let global = self.global_fluid_at(x, y, z);
        if y > self.skip_above_y {
            self.should_schedule = false;
            return global.at(y);
        }
        if global.at(y) == self.lava_id && self.lava_id != 0 && global.fluid_type == self.lava_id {
            self.should_schedule = false;
            return if self.fluids_enabled {
                self.lava_id
            } else {
                AIR
            };
        }
        let x_anchor = (x - 5) >> 4;
        let y_anchor = (y + 1).div_euclid(12);
        let z_anchor = (z - 5) >> 4;
        if self.last_anchor != (x_anchor, y_anchor, z_anchor) {
            let mut k = 0usize;
            for x1 in 0..=1 {
                for y1 in -1..=1 {
                    for z1 in 0..=1 {
                        let sgx = x_anchor + x1;
                        let sgy = y_anchor + y1;
                        let sgz = z_anchor + z1;
                        let index = self.get_index(sgx, sgy, sgz);
                        let loc = if let Some(l) = self.locations[index] {
                            l
                        } else {
                            let mut rng = self.factory.at(sgx, sgy, sgz);
                            let lx = rng.next_i32_bounded(10);
                            let ly = rng.next_i32_bounded(9);
                            let lz = rng.next_i32_bounded(10);
                            let l = [(sgx << 4) + lx, sgy * 12 + ly, (sgz << 4) + lz];
                            self.locations[index] = Some(l);
                            l
                        };
                        self.last_cells[k] = (index, loc);
                        k += 1;
                    }
                }
            }
            self.last_anchor = (x_anchor, y_anchor, z_anchor);
        }
        let mut d1 = i32::MAX;
        let mut d2 = i32::MAX;
        let mut d3 = i32::MAX;
        let mut d4 = i32::MAX;
        let mut c1 = 0usize;
        let mut c2 = 0usize;
        let mut c3 = 0usize;
        let mut c4 = 0usize;
        for &(index, loc) in &self.last_cells {
            let dx = loc[0] - x;
            let dy = loc[1] - y;
            let dz = loc[2] - z;
            let nd = dx * dx + dy * dy + dz * dz;
            if d1 >= nd {
                c4 = c3;
                c3 = c2;
                c2 = c1;
                c1 = index;
                d4 = d3;
                d3 = d2;
                d2 = d1;
                d1 = nd;
            } else if d2 >= nd {
                c4 = c3;
                c3 = c2;
                c2 = index;
                d4 = d3;
                d3 = d2;
                d2 = nd;
            } else if d3 >= nd {
                c4 = c3;
                c3 = index;
                d4 = d3;
                d3 = nd;
            } else if d4 >= nd {
                c4 = index;
                d4 = nd;
            }
        }
        let status1 = self.get_status(c1);
        let sim12 = Self::similar(d1, d2);
        let fluid_state = status1.at(y);
        let actual = if self.fluids_enabled {
            fluid_state
        } else {
            AIR
        };
        if sim12 <= 0.0 {
            let status2 = self.get_status(c2);
            self.should_schedule =
                sim12 >= FLOWING_UPDATE_SIMILARITY && !status_equal(&status1, &status2);
            return actual;
        }
        if fluid_state == self.water_id
            && self.water_id != 0
            && self.global_fluid_at(x, y - 1, z).at(y - 1) == self.lava_id
            && self.lava_id != 0
            && self.global_fluid_at(x, y - 1, z).fluid_type == self.lava_id
        {
            self.should_schedule = true;
            return actual;
        }
        let mut barrier_cached: Option<f64> = None;
        let status2 = self.get_status(c2);
        let barrier12 =
            sim12 * self.calculate_pressure(x, y, z, &mut barrier_cached, status1, status2);
        if density + barrier12 > 0.0 {
            self.should_schedule = false;
            return SOLID;
        }
        let status3 = self.get_status(c3);
        let sim13 = Self::similar(d1, d3);
        if sim13 > 0.0 {
            let barrier13 = sim12
                * sim13
                * self.calculate_pressure(x, y, z, &mut barrier_cached, status1, status3);
            if density + barrier13 > 0.0 {
                self.should_schedule = false;
                return SOLID;
            }
        }
        let sim23 = Self::similar(d2, d3);
        if sim23 > 0.0 {
            let barrier23 = sim12
                * sim23
                * self.calculate_pressure(x, y, z, &mut barrier_cached, status2, status3);
            if density + barrier23 > 0.0 {
                self.should_schedule = false;
                return SOLID;
            }
        }
        let may12 = !status_equal(&status1, &status2);
        let may23 = sim23 >= FLOWING_UPDATE_SIMILARITY && !status_equal(&status2, &status3);
        let may13 = sim13 >= FLOWING_UPDATE_SIMILARITY && !status_equal(&status1, &status3);
        if may12 || may23 || may13 {
            self.should_schedule = true;
        } else if sim13 >= FLOWING_UPDATE_SIMILARITY
            && Self::similar(d1, d4) >= FLOWING_UPDATE_SIMILARITY
        {
            let status4 = self.get_status(c4);
            self.should_schedule = !status_equal(&status1, &status4);
        } else {
            self.should_schedule = false;
        }
        actual
    }

    fn calculate_pressure(
        &self,
        x: i32,
        y: i32,
        z: i32,
        barrier_cached: &mut Option<f64>,
        s1: FluidStatus,
        s2: FluidStatus,
    ) -> f64 {
        let t1 = s1.at(y);
        let t2 = s2.at(y);
        if (t1 == self.lava_id && t2 == self.water_id)
            || (t1 == self.water_id && t2 == self.lava_id)
        {
            return 2.0;
        }
        let diff = (s1.fluid_level - s2.fluid_level).abs();
        if diff == 0 {
            return 0.0;
        }
        let avg = 0.5 * (s1.fluid_level + s2.fluid_level) as f64;
        let above = y as f64 + 0.5 - avg;
        let base = diff as f64 / 2.0;
        let dist = base - above.abs();
        let gradient = if above > 0.0 {
            let c = dist;
            if c > 0.0 {
                c / 1.5
            } else {
                c / 2.5
            }
        } else {
            let c = 3.0 + dist;
            if c > 0.0 {
                c / 3.0
            } else {
                c / 10.0
            }
        };
        let noise = if gradient < -2.0 || gradient > 2.0 {
            0.0
        } else if let Some(v) = *barrier_cached {
            v
        } else {
            let v = self.program.eval_point(self.roots.barrier, x, y, z) as f64;
            *barrier_cached = Some(v);
            v
        };
        2.0 * (noise + gradient)
    }
}

fn status_equal(a: &FluidStatus, b: &FluidStatus) -> bool {
    a.fluid_level == b.fluid_level && a.fluid_type == b.fluid_type
}

fn write_block(out: &mut [u32], _post: &mut [u64], ix: usize, iy: usize, iz: usize, id: u32) {
    let idx = (iy >> 4) * 4096 + ((iy & 15) << 8) + (iz << 4) + ix;
    out[idx] = id;
}

fn mark_post(post: &mut [u64], ix: usize, iy: usize, iz: usize) {
    let idx = (iy >> 4) * 4096 + ((iy & 15) << 8) + (iz << 4) + ix;
    post[idx >> 6] |= 1u64 << (idx & 63);
}

static CELL_SIZE_MODE: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(4);

pub fn set_cell_size(value: usize) {
    let snapped = [1usize, 2, 4, 8, 16]
        .into_iter()
        .filter(|d| *d <= value.max(1))
        .last()
        .unwrap_or(4);
    let mode = if snapped >= 8 { 8 } else { snapped };
    CELL_SIZE_MODE.store(mode, std::sync::atomic::Ordering::Relaxed);
}

pub fn cell_size() -> usize {
    CELL_SIZE_MODE.load(std::sync::atomic::Ordering::Relaxed).clamp(1, 8)
}

fn interpolate_cells(
    cells: &[f32],
    corners_y: usize,
    height: usize,
    out: &mut [f32],
    cell_xz: usize,
    cell_y: usize,
) {
    let corners_xz = 16 / cell_xz + 1;
    let stride_x = corners_xz * corners_y;
    let y_cells = corners_y.saturating_sub(1);
    let inv_xz = 1.0_f32 / cell_xz as f32;
    let inv_y = 1.0_f32 / cell_y as f32;
    for ix in 0..16usize {
        let gx = (ix / cell_xz).min(corners_xz - 2);
        let fx = (ix % cell_xz) as f32 * inv_xz;
        for iz in 0..16usize {
            let gz = (iz / cell_xz).min(corners_xz - 2);
            let fz = (iz % cell_xz) as f32 * inv_xz;
            let base = gz + gx * corners_xz;
            let out_base = (iz + ix * 16) * height;
            for gy in 0..y_cells {
                let band_start = gy * cell_y;
                if band_start >= height {
                    break;
                }
                let i0 = gy + base * corners_y;
                let i1 = i0 + corners_y;
                let c000 = cells[i0];
                let c100 = cells[i0 + stride_x];
                let c010 = cells[i1];
                let c110 = cells[i1 + stride_x];
                let c001 = cells[i0 + 1];
                let c101 = cells[i0 + 1 + stride_x];
                let c011 = cells[i1 + 1];
                let c111 = cells[i1 + 1 + stride_x];
                let x00 = c000 + fx * (c100 - c000);
                let x10 = c010 + fx * (c110 - c010);
                let x01 = c001 + fx * (c101 - c001);
                let x11 = c011 + fx * (c111 - c011);
                let y0 = x00 + fz * (x10 - x00);
                let y1 = x01 + fz * (x11 - x01);
                let band_end = (band_start + cell_y).min(height);
                for iy in band_start..band_end {
                    let fy = (iy - band_start) as f32 * inv_y;
                    out[iy + out_base] = y0 + fy * (y1 - y0);
                }
            }
        }
    }
}

fn chunk_index(ix: usize, iy: usize, iz: usize) -> usize {
    (iy >> 4) * 4096 + ((iy & 15) << 8) + (iz << 4) + ix
}

fn carve_is_carved(
    carve: Option<&[u64]>,
    words_per_col: usize,
    ix: usize,
    iy: usize,
    iz: usize,
) -> bool {
    match carve {
        None => false,
        Some(words) => {
            let col = ix + iz * 16;
            let w = col * words_per_col + (iy >> 6);
            (words[w] >> (iy & 63)) & 1 != 0
        }
    }
}

impl PlanV2 {
    pub fn build_chunk(
        &self,
        min_x: i32,
        min_z: i32,
        carve: Option<&[u64]>,
        carve_words_per_col: usize,
        biome_ids: &[u16],
        biome_props: &[BiomeProps],
        out_blocks: &mut [u32],
        out_post: &mut [u64],
    ) -> Result<(), String> {
        let carry = self.carry;
        let height = carry.height as usize;
        let min_y = carry.min_y;
        let sections = height / 16;
        let total = sections * 4096;
        if out_blocks.len() != total || biome_ids.len() != total {
            return Err("bad output length".to_string());
        }
        if out_post.len() * 64 < total {
            return Err("bad post length".to_string());
        }
        out_blocks.fill(AIR);
        out_post.fill(0);
        let timing = std::env::var_os("FCR_TIMING").is_some();
        let t_start = std::time::Instant::now();
        let mut t_density: u128 = 0;
        let _t_surflevel = 0u128;
        let mut t_ore: u128 = 0;
        let mut t_scan: u128 = 0;

        let _vol = DensityVolume::with_step(16, height, 16, min_x, min_y, min_z, 1, 1, 1);
        let cell_mode = cell_size();
        let anisotropic = cell_mode >= 8;
        let end_like = anisotropic && self.program.nodes.iter().any(|n| n.op == OP_END_ISLAND);
        let (cell_xz, cell_y) = if !anisotropic {
            (cell_mode, cell_mode)
        } else if end_like {
            (8, 4)
        } else {
            (4, 8)
        };
        let cells_y = height / cell_y;
        let vol_cell = DensityVolume::with_step(
            16 / cell_xz + 1,
            cells_y + 1,
            16 / cell_xz + 1,
            min_x,
            min_y,
            min_z,
            cell_xz as i32,
            cell_y as i32,
            cell_xz as i32,
        );
        let cell_len = vol_cell.size();
        thread_local! {
            static PRUNE_SCRATCH: std::cell::RefCell<(
                Vec<bool>,
                Vec<bool>,
                Vec<bool>,
                Vec<f32>,
                Vec<Option<DensityBounds>>,
                Vec<Option<DensityBounds>>,
            )> = const {
                std::cell::RefCell::new((
                    Vec::new(),
                    Vec::new(),
                    Vec::new(),
                    Vec::new(),
                    Vec::new(),
                    Vec::new(),
                ))
            };
            static EVAL_POOL: std::cell::RefCell<Vec<Vec<f32>>> =
                const { std::cell::RefCell::new(Vec::new()) };
        }
        CHUNK_SCRATCH.with(|cell| -> Result<(), String> {
        let mut scratch = cell.borrow_mut();
        let ChunkScratch {
            final_density,
            levels,
            column_max_ys,
            column_blocks,
            column_fluid_updates,
            column_cache,
        } = &mut *scratch;
        final_density.clear();
        final_density.resize(16 * height * 16, 0.0);
        PRUNE_SCRATCH.with(|ps| {
            let (prune_mask, raw_solid, raw_air, prune_values, node_cache, spline_cache) =
                &mut *ps.borrow_mut();
            let mut any_pruned = false;
            static CSP_ENABLED: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
            let csp_enabled = CSP_GLOBAL.load(std::sync::atomic::Ordering::Relaxed)
                || *CSP_ENABLED.get_or_init(|| std::env::var_os("FCR_CSP").is_some());
            if csp_enabled && self.program.is_pointwise(carry.final_root) {
                prune_mask.clear();
                prune_mask.resize(cell_len, false);
                raw_solid.clear();
                raw_solid.resize(cell_len, false);
                raw_air.clear();
                raw_air.resize(cell_len, false);
                prune_values.clear();
                prune_values.resize(cell_len, 0.0);
                let mut any_raw = false;
                for ix in 0..vol_cell.size_x {
                    let x = vol_cell.block_x(ix);
                    for iz in 0..vol_cell.size_z {
                        let z = vol_cell.block_z(iz);
                        for iy in 0..vol_cell.size_y {
                            let y = vol_cell.block_y(iy);
                            let lo_y = y;
                            let hi_y = y;
                            let bounds = self.program.bounds_y_cached(
                                carry.final_root,
                                x,
                                lo_y,
                                hi_y,
                                z,
                                node_cache,
                                spline_cache,
                            );
                            let idx = vol_cell.index_unchecked(ix, iy, iz);
                            if bounds.min > 0.001 {
                                raw_solid[idx] = true;
                                prune_values[idx] = bounds.min.min(1.0e6) as f32;
                                any_raw = true;
                            } else if bounds.max < -0.001 {
                                raw_air[idx] = true;
                                prune_values[idx] = bounds.max.max(-1.0e6) as f32;
                                any_raw = true;
                            }
                        }
                    }
                }
                if any_raw {
                    for ix in 0..vol_cell.size_x {
                        let x0 = ix.saturating_sub(1);
                        let x1 = (ix + 1).min(vol_cell.size_x - 1);
                        for iz in 0..vol_cell.size_z {
                            let z0 = iz.saturating_sub(1);
                            let z1 = (iz + 1).min(vol_cell.size_z - 1);
                            for iy in 0..vol_cell.size_y {
                                let idx = vol_cell.index_unchecked(ix, iy, iz);
                                let solid = raw_solid[idx];
                                let air = raw_air[idx];
                                if !solid && !air {
                                    continue;
                                }
                                let y0 = iy.saturating_sub(1);
                                let y1 = (iy + 1).min(vol_cell.size_y - 1);
                                let mut all_match = true;
                                'nbr: for nx in x0..=x1 {
                                    for nz in z0..=z1 {
                                        for ny in y0..=y1 {
                                            let nidx = vol_cell.index_unchecked(nx, ny, nz);
                                            if solid && !raw_solid[nidx] {
                                                all_match = false;
                                                break 'nbr;
                                            }
                                            if air && !raw_air[nidx] {
                                                all_match = false;
                                                break 'nbr;
                                            }
                                        }
                                    }
                                }
                                if all_match {
                                    prune_mask[idx] = true;
                                    any_pruned = true;
                                }
                            }
                        }
                    }
                }
            }
            EVAL_POOL.with(|cell| {
                let mut pool = cell.borrow_mut();
                while pool.len() < self.program.nodes.len() {
                    pool.push(Vec::new());
                }
                for p in pool.iter_mut() {
                    p.clear();
                    p.resize(cell_len, 0.0);
                }
                if any_pruned {
                    self.program.eval_volume_masked(
                        &vol_cell,
                        carry.final_root,
                        &mut pool,
                        Some(prune_mask),
                        Some(prune_values),
                    );
                } else {
                    self.program.eval_volume_masked(
                        &vol_cell,
                        carry.final_root,
                        &mut pool,
                        None,
                        None,
                    );
                }
                interpolate_cells(
                    &pool[carry.final_root],
                    cells_y + 1,
                    height,
                    final_density,
                    cell_xz,
                    cell_y,
                );
            });
        });
        let final_density = &final_density[..];
        t_density = t_start.elapsed().as_micros();
        let surface_level_root = carry.chunk_surface_root;
        let prelim_node = self.program.nodes[surface_level_root];
        levels.clear();
        levels.resize(256, 0.0);
        if prelim_node.op == OP_FIND_TOP_SURFACE
            && prelim_node.a[0] as usize == carry.final_root
        {
            let upper = prelim_node.a[1] as usize;
            let lower = prelim_node.a[2] as i32;
            let cell_h = prelim_node.a[3] as i32;
            let ub_vol = DensityVolume::with_step(16, 1, 16, min_x, 0, min_z, 1, 1, 1);
            let ub_vals = self.program.eval_sub(&ub_vol, upper);
            for ix in 0..16usize {
                for iz in 0..16usize {
                    let ub = ub_vals[ix * 16 + iz];
                    let top_y = (ub / cell_h as f32).floor() as i32 * cell_h;
                    let mut level = lower as f32;
                    if top_y > lower {
                        let mut y = top_y;
                        while y >= lower {
                            let iy = y - min_y;
                            if iy >= 0 && (iy as usize) < height
                                && final_density[iy as usize + (iz + ix * 16) * height] > 0.0
                            {
                                level = y as f32;
                                break;
                            }
                            y -= cell_h;
                        }
                    }
                    levels[ix * 16 + iz] = level;
                }
            }
        } else {
            let coarse = self.program.eval_sub(
                &DensityVolume::with_step(5, 1, 5, min_x, 0, min_z, 4, 1, 4),
                surface_level_root,
            );
            for ix in 0..16usize {
                let gx = ((ix + 2) / 4).min(4);
                for iz in 0..16usize {
                    let gz = ((iz + 2) / 4).min(4);
                    levels[ix * 16 + iz] = coarse[gz + gx * 5];
                }
            }
        }
        let surface_level_volume = &levels[..];
        let t_surflevel = t_start.elapsed().as_micros();
        let mut ore_buffers: Vec<Vec<f32>> = Vec::new();
        let mut ore_roots: Vec<usize> = Vec::new();
        for op in &self.surface.ops {
            let nodes: Vec<usize> = match op {
                super::v2_surface::SurfOp::OreVein {
                    density,
                    richness,
                    gap,
                    ..
                } => vec![*density as usize, *richness as usize, *gap as usize],
                super::v2_surface::SurfOp::LegacyOreVein {
                    toggle,
                    ridged,
                    gap,
                    ..
                } => vec![*toggle as usize, *ridged as usize, *gap as usize],
                _ => Vec::new(),
            };
            for n in nodes {
                if !ore_roots.contains(&n) {
                    ore_roots.push(n);
                }
            }
        }
        if !ore_roots.is_empty() {
            let max_root = *ore_roots.iter().max().unwrap();
            ore_buffers = vec![Vec::new(); max_root + 1];
            EVAL_POOL.with(|cell| {
                let mut pool = cell.borrow_mut();
                self.program.eval_volume_roots(&vol_cell, &ore_roots, &mut pool);
                for &n in &ore_roots {
                    let expanded = &mut ore_buffers[n as usize];
                    expanded.clear();
                    expanded.resize(16 * height * 16, 0.0);
                    interpolate_cells(
                        &pool[n as usize],
                        cells_y + 1,
                        height,
                        expanded,
                        cell_xz,
                        cell_y,
                    );
                }
            });
        }
        t_ore = t_start.elapsed().as_micros();
        static BIOME_NOISES: std::sync::OnceLock<BiomeNoises> = std::sync::OnceLock::new();
        let biome_noises = BIOME_NOISES.get_or_init(BiomeNoises::new);
        let surface_seed = {
            let mut cache = SurfaceCache::new(min_x, min_z, min_x + 15, min_z + 15);
            let mut max_level = i32::MIN;
            for ix in 0..16usize {
                for iz in 0..16usize {
                    let level = surface_level_volume[ix * 16 + iz].floor() as i32;
                    if level > max_level {
                        max_level = level;
                    }
                    if ix % 4 == 0 && iz % 4 == 0 {
                        cache.set(min_x + ix as i32, min_z + iz as i32, level);
                    }
                }
            }
            (cache, max_level)
        };
        let mut aquifer = carry.aquifer.map(|roots| {
            AquiferV2::new(
                &self.program,
                roots,
                carry.aquifer_factory,
                min_x,
                min_y,
                min_z,
                min_x + 15,
                min_y + carry.height - 1,
                min_z + 15,
                carry.sea_level,
                carry.lava_level,
                carry.water_id,
                carry.lava_id,
                carry.flags & 1 != 0,
                Some(surface_seed),
            )
        });

        let density_at = |ix: usize, iy: usize, iz: usize| -> f64 {
            final_density[iy + (iz + ix * 16) * height] as f64
        };
        column_max_ys.clear();
        column_max_ys.resize(256, -1);
        for z in 0..16usize {
            for x in 0..16usize {
                let mut max_y = -1i32;
                for iy in (0..height).rev() {
                    if density_at(x, iy, z) > 0.0 {
                        max_y = iy as i32;
                        break;
                    }
                }
                column_max_ys[x + z * 16] = max_y;
            }
        }

        t_scan = t_start.elapsed().as_micros();
        column_blocks.clear();
        column_blocks.resize(height, AIR);
        column_fluid_updates.clear();
        column_fluid_updates.resize(height, false);
        let stack_count = self.program.noises.len();
        let carve_disabled = carve.is_none();
        let env = SurfaceEnv {
            stacks: &self.program.noises,
            clay_offset_stack: carry.clay_offset,
            clay_bands: &self.clay_bands,
            volume_height: height,
            ore_buffers: &ore_buffers,
            ore_factory: carry.ore_factory,
            biome_noises,
        };

        let mut t_col_scan = 0u128;
        let surface_op_count = self.surface.ops.len();
        for z in 0..16usize {
            for x in 0..16usize {
                let bx = min_x + x as i32;
                let bz = min_z + z as i32;
                let _max_y = column_max_ys[x + z * 16];
                column_blocks.fill(AIR);
                column_fluid_updates.fill(false);
                let gx_right = column_max_ys[(x + 1).min(15) + z * 16];
                let gx_left = column_max_ys[x.saturating_sub(1) + z * 16];
                let gz_right = column_max_ys[x + (z + 1).min(15) * 16];
                let gz_left = column_max_ys[x + z.saturating_sub(1) * 16];
                let surface_gradient_x = gx_right - gx_left;
                let surface_gradient_z = gz_right - gz_left;
                let mut top_index_y = -1i32;
                let col_scan_start = std::time::Instant::now();
                {
                    for iy in 0..height {
                        let by = min_y + iy as i32;
                        let block = match aquifer.as_mut() {
                            Some(aq) => aq.compute_substance(bx, by, bz, density_at(x, iy, z)),
                            None => {
                                if density_at(x, iy, z) > 0.0 {
                                    SOLID
                                } else if carry.flags & 1 != 0 {
                                    if by < (-54).min(carry.sea_level) {
                                        if by < carry.lava_level {
                                            carry.lava_id
                                        } else {
                                            AIR
                                        }
                                    } else if by < carry.sea_level {
                                        carry.water_id
                                    } else {
                                        AIR
                                    }
                                } else {
                                    AIR
                                }
                            }
                        };
                        if block == AIR {
                            continue;
                        }
                        if iy as i32 > top_index_y {
                            top_index_y = iy as i32;
                        }
                        column_blocks[iy] = block;
                        if block != SOLID {
                            let schedule =
                                aquifer.as_ref().map(|a| a.should_schedule).unwrap_or(false);
                            if schedule {
                                column_fluid_updates[iy] = true;
                            }
                        }
                    }
                }
                t_col_scan += col_scan_start.elapsed().as_micros();
                let initial_height = if top_index_y >= 0 {
                    min_y + top_index_y + 1
                } else {
                    min_y
                };
                let biome_y = initial_height.clamp(min_y, min_y + carry.height - 1);
                let initial_biome_id =
                    biome_ids[chunk_index(x, (biome_y - min_y) as usize, z)] as usize;
                let initial_biome =
                    biome_props
                        .get(initial_biome_id)
                        .copied()
                        .unwrap_or(BiomeProps {
                            hash: 0,
                            temperature: 0.8,
                            modifier: 0,
                        });
                if initial_biome.hash == carry.eroded_hash && top_index_y >= 0 {
                    extend_eroded_badlands(
                        column_blocks.as_mut_slice(),
                        &mut top_index_y,
                        min_y,
                        height,
                        &self.program.noises,
                        carry.ext_stacks,
                        bx,
                        bz,
                        carry.water_id,
                    );
                }

                let mut rng_surface = carry.surface_factory.at(bx, 0, bz);
                let surf_noise_val =
                    self.program.noises[carry.surface_noise].get(bx as f64, 0.0, bz as f64) as f64;
                let surface_depth =
                    (surf_noise_val * 2.75 + 3.0 + rng_surface.next_f64() * 0.25) as i32;
                let surface_secondary = self.program.noises[carry.surface_secondary]
                    .get(bx as f64, 0.0, bz as f64) as f64;
                let prelim_level = surface_level_volume[x * 16 + z];
                let min_surface_level = prelim_level.floor() as i32 + surface_depth - 8;
                let zone = Zone {
                    block_x: bx,
                    block_z: bz,
                    surface_depth,
                    surface_secondary,
                    min_surface_level,
                    gradient_x: surface_gradient_x,
                    gradient_z: surface_gradient_z,
                };
                column_cache.reset(stack_count, surface_op_count, bx, bz);
                let mut solid_above = 0i32;
                let mut fluid_height = i32::MIN;
                let mut next_ceiling_y = i32::MAX;
                let mut carved_top_block = false;
                for iy in (0..=top_index_y.max(-1)).rev() {
                    if iy < 0 || iy as usize >= height {
                        continue;
                    }
                    let iyu = iy as usize;
                    let by = min_y + iy;
                    let carved = !carve_disabled
                        && carve_is_carved(carve, carve_words_per_col, x, iyu, z);
                    let noise_block = column_blocks[iyu];
                    if noise_block == AIR {
                        solid_above = 0;
                        fluid_height = i32::MIN;
                        carved_top_block &= carved;
                        continue;
                    }
                    if noise_block != SOLID {
                        if fluid_height == i32::MIN {
                            fluid_height = by + 1;
                        }
                        write_block(out_blocks, out_post, x, iyu, z, noise_block);
                        if column_fluid_updates[iyu] {
                            mark_post(out_post, x, iyu, z);
                        }
                        carved_top_block &= carved;
                        continue;
                    }
                    if iy <= next_ceiling_y {
                        next_ceiling_y = ceiling_below_index(column_blocks.as_slice(), iy);
                    }
                    solid_above += 1;
                    let solid_below = iy - next_ceiling_y + 1;
                    let biome_id = biome_ids[chunk_index(x, iyu, z)] as usize;
                    let biome = biome_props[biome_id];
                    let mut ec = EvalCtx {
                        zone: Zone {
                            block_x: zone.block_x,
                            block_z: zone.block_z,
                            surface_depth: zone.surface_depth,
                            surface_secondary: zone.surface_secondary,
                            min_surface_level: zone.min_surface_level,
                            gradient_x: zone.gradient_x,
                            gradient_z: zone.gradient_z,
                        },
                        ix: x,
                        iy: iyu,
                        iz: z,
                        block_y: by,
                        stone_depth_above: solid_above,
                        stone_depth_below: solid_below,
                        water_height: fluid_height,
                        biome,
                        sea_level: carry.sea_level,
                    };
                    let mut block = self
                        .surface
                        .evaluate(&mut ec, &env, column_cache)
                        .or(Some(carry.default_id));
                    if carved
                        && (block.is_none()
                            || !self
                                .palette
                                .get(block.unwrap() as usize)
                                .map(|f| f.is_uncarvable)
                                .unwrap_or(false))
                    {
                        let aq_block = match aquifer.as_mut() {
                            Some(aq) => aq.compute_substance(bx, by, bz, 0.0),
                            None => AIR,
                        };
                        if aq_block == AIR {
                            carved_top_block |= solid_above == 1;
                            continue;
                        }
                        if aq_block != SOLID {
                            carved_top_block |= solid_above == 1;
                            write_block(out_blocks, out_post, x, iyu, z, aq_block);
                            let schedule =
                                aquifer.as_ref().map(|a| a.should_schedule).unwrap_or(false);
                            if schedule {
                                mark_post(out_post, x, iyu, z);
                            }
                            continue;
                        }
                    }
                    if carved_top_block {
                        if let Some(id) = block {
                            let is_dirt = self
                                .palette
                                .get(id as usize)
                                .map(|f| f.is_dirt)
                                .unwrap_or(false);
                            if is_dirt {
                                ec.stone_depth_above = 1;
                                ec.stone_depth_below = solid_below;
                                ec.water_height = fluid_height;
                                block = self
                                    .surface
                                    .evaluate(&mut ec, &env, column_cache)
                                    .or(Some(carry.default_id));
                            }
                        }
                        carved_top_block = false;
                    }
                    if let Some(id) = block {
                        write_block(out_blocks, out_post, x, iyu, z, id);
                        let is_fluid = self
                            .palette
                            .get(id as usize)
                            .map(|f| f.is_fluid)
                            .unwrap_or(false);
                        if is_fluid {
                            mark_post(out_post, x, iyu, z);
                        }
                    }
                }
                if initial_biome.hash == carry.frozen_hash
                    || initial_biome.hash == carry.deep_frozen_hash
                {
                    extend_frozen_ocean(
                        out_blocks,
                        out_post,
                        carve,
                        carve_words_per_col,
                        min_surface_level,
                        initial_biome,
                        bx,
                        bz,
                        initial_height,
                        &self.program.noises,
                        &carry,
                        biome_noises,
                        x,
                        z,
                    );
                }
            }
        }
        if timing {
            let total = t_start.elapsed().as_micros();
            eprintln!(
                "[FCR-TIME] chunk {} {} density={}us surflevel={}us ore={}us scan={}us surface={}us colscan={}us total={}us",
                min_x,
                min_z,
                t_density,
                t_surflevel.saturating_sub(t_density),
                t_ore.saturating_sub(t_surflevel),
                t_scan.saturating_sub(t_ore),
                total.saturating_sub(t_scan),
                t_col_scan,
                total
            );
        }
        Ok(())
        })
    }
}

fn ceiling_below_index(blocks: &[u32], iy: i32) -> i32 {
    let mut probe = iy - 1;
    while probe >= 0 {
        if blocks[probe as usize] != SOLID {
            return probe + 1;
        }
        probe -= 1;
    }
    WAY_BELOW_MIN_Y
}

#[allow(clippy::too_many_arguments)]
fn extend_eroded_badlands(
    blocks: &mut [u32],
    top_index_y: &mut i32,
    min_y: i32,
    height: usize,
    noises: &[NoiseStackV2],
    ext: [usize; 6],
    bx: i32,
    bz: i32,
    water_id: u32,
) {
    let bx = bx as f64;
    let bz = bz as f64;
    let pillar_surface = (noises[ext[2]].get(bx, 0.0, bz) as f64 * 8.25).abs();
    let pillar_noise = noises[ext[0]].get(bx * 0.2, 0.0, bz * 0.2);
    let pillar_buffer = pillar_surface.min((pillar_noise * 15.0_f32) as f64);
    if pillar_buffer <= 0.0 {
        return;
    }
    let roof = noises[ext[1]].get(bx * 0.75, 0.0, bz * 0.75);
    let pillar_floor = (roof as f64 * 1.5).abs();
    let extension_top =
        64.0 + (pillar_buffer * pillar_buffer * 2.5).min((pillar_floor * 50.0).ceil() + 24.0);
    let max_block_y = min_y + height as i32 - 1;
    let start_block_y = (extension_top.floor() as i32).min(max_block_y);
    let top_block_y = min_y + *top_index_y;
    if top_block_y + 1 > start_block_y {
        return;
    }
    let mut y = start_block_y;
    while y >= min_y {
        let idx = (y - min_y) as usize;
        let block = blocks[idx];
        if block == SOLID {
            break;
        }
        if block != AIR && block == water_id && water_id != 0 {
            return;
        }
        y -= 1;
    }
    let mut y = start_block_y;
    while y >= min_y {
        let idx = (y - min_y) as usize;
        if blocks[idx] != AIR {
            break;
        }
        blocks[idx] = SOLID;
        if y - min_y > *top_index_y {
            *top_index_y = y - min_y;
        }
        y -= 1;
    }
}

#[allow(clippy::too_many_arguments)]
fn extend_frozen_ocean(
    out_blocks: &mut [u32],
    out_post: &mut [u64],
    carve: Option<&[u64]>,
    carve_words_per_col: usize,
    min_surface_level: i32,
    biome: BiomeProps,
    bx: i32,
    bz: i32,
    initial_height: i32,
    noises: &[NoiseStackV2],
    carry: &Carry,
    biome_noises: &BiomeNoises,
    x: usize,
    z: usize,
) {
    let min_y = carry.min_y;
    let height = carry.height;
    let sea_level = carry.sea_level;
    let bxf = bx as f64;
    let bzf = bz as f64;
    let iceberg_surface = (noises[carry.ext_stacks[5]].get(bxf, 0.0, bzf) as f64 * 8.25).abs();
    let iceberg_pillar = noises[carry.ext_stacks[3]].get(bxf * 1.28, 0.0, bzf * 1.28);
    let iceberg = iceberg_surface.min((iceberg_pillar * 15.0_f32) as f64);
    if iceberg <= 1.8 {
        return;
    }
    let roof_sample = noises[carry.ext_stacks[4]].get(bxf * 1.17, 0.0, bzf * 1.17);
    let roof = (roof_sample as f64 * 1.5).abs();
    let mut top = (iceberg * iceberg * 1.2).min((roof * 40.0).ceil() + 14.0);
    if biome_noises.should_melt(&biome, bx, sea_level, bz, sea_level) {
        top -= 2.0;
    }
    if top <= 2.0 {
        return;
    }
    let extension_bottom = sea_level as f64 - top - 7.0;
    top += sea_level as f64;
    let extension_top = top;
    let mut rng = carry.surface_factory.at(bx, 0, bz);
    let max_snow_depth = 2 + rng.next_i32_bounded(4);
    let min_snow_height = sea_level + 18 + rng.next_i32_bounded(10);
    let mut snow_depth = 0;
    let start_y = initial_height.max(extension_top as i32 + 1);
    for y in (min_surface_level..=start_y).rev() {
        let iy = y - min_y;
        let block = if iy >= 0 && iy < height {
            out_blocks[chunk_index(x, iy as usize, z)]
        } else {
            AIR
        };
        let a = block == AIR && y < extension_top as i32 && rng.next_f64() > 0.01;
        let proceed = if a {
            true
        } else if block == carry.water_id && carry.water_id != 0 {
            y <= extension_bottom as i32 || y >= sea_level || !(rng.next_f64() > 0.15)
        } else {
            false
        };
        if !proceed {
            continue;
        }
        if iy < 0 || iy >= height {
            continue;
        }
        let id = if snow_depth <= max_snow_depth && y > min_snow_height {
            snow_depth += 1;
            carry.snow_block
        } else {
            carry.packed_ice
        };
        if !carve_is_carved(carve, carve_words_per_col, x, iy as usize, z) {
            write_block(out_blocks, out_post, x, iy as usize, z, id);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::super::v2_density::{DensityProgramV2, Node, OP_BINARY, OP_GRADIENT_FN, OP_NOISE};
    use super::super::v2_noise::{NoiseLayerV2, NoiseStackV2, PerlinV2};
    use super::super::v2_surface::SurfOp;
    use super::*;

    fn synthetic_plan() -> PlanV2 {
        let mut perms = [0u8; 256];
        for (i, p) in perms.iter_mut().enumerate() {
            *p = ((i * 37 + 11) % 256) as u8;
        }
        let noises = vec![NoiseStackV2 {
            layers: vec![NoiseLayerV2 {
                noise: PerlinV2::raw(perms, 0.5, 1.5, 2.5, None),
                freq: 1.0,
                amp: 1.0,
            }],
        }];
        let nodes = vec![
            Node {
                op: OP_NOISE,
                a: [0.0, 0.01, 0.01, 0.4, 0.0, 0.0, 0.0, 0.0],
            },
            Node {
                op: OP_GRADIENT_FN,
                a: [1.0, 0.0, -64.0, 320.0, 1.0, -1.0, 0.0, 0.0],
            },
            Node {
                op: OP_BINARY,
                a: [0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0],
            },
        ];
        let flags = |is_fluid| PaletteFlags {
            is_fluid,
            is_uncarvable: false,
            is_dirt: false,
        };
        PlanV2 {
            carry: Carry {
                min_y: -64,
                height: 384,
                flags: 1,
                sea_level: 63,
                lava_level: -54,
                water_id: 2,
                lava_id: 3,
                final_root: 2,
                prelim_root: 1,
                chunk_surface_root: 1,
                aquifer: None,
                aquifer_factory: PosFactory::Xoro { lo: 1, hi: 2 },
                surface_noise: 0,
                surface_secondary: 0,
                clay_offset: 0,
                ext_stacks: [0; 6],
                surface_factory: PosFactory::Xoro { lo: 3, hi: 4 },
                ore_factory: PosFactory::Xoro { lo: 5, hi: 6 },
                eroded_hash: 0,
                frozen_hash: 0,
                deep_frozen_hash: 0,
                packed_ice: 1,
                snow_block: 1,
                default_id: 1,
            },
            clay_bands: vec![1; 192],
            palette: vec![flags(false), flags(false), flags(true), flags(true)],
            program: DensityProgramV2 {
                noises,
                nodes,
                splines: Vec::new(),
            },
            surface: SurfaceProgram {
                ops: vec![SurfOp::Block(1), SurfOp::ReturnNone],
            },
        }
    }

    #[test]
    fn chunk_generation_speed_and_terrain_without_minecraft() {
        let plan = synthetic_plan();
        let sections = 24usize;
        let total = sections * 4096;
        let biome_ids = vec![0u16; total];
        let biome_props = vec![BiomeProps {
            hash: 0,
            temperature: 0.8,
            modifier: 0,
        }];
        let mut out = vec![0u32; total];
        let mut post = vec![0u64; total.div_ceil(64)];
        let chunk_count = 10;
        let mut tops: Vec<i32> = Vec::new();
        let start = std::time::Instant::now();
        for c in 0..chunk_count {
            plan.build_chunk(
                c as i32 * 16,
                0,
                None,
                0,
                &biome_ids,
                &biome_props,
                &mut out,
                &mut post,
            )
            .expect("synthetic chunk build");
            let solids = out.iter().filter(|b| **b == 1).count();
            assert!(
                solids > 1000 && solids < total,
                "chunk {c}: unexpected solid count {solids}"
            );
            let mut top = -1i32;
            for iy in 0..384 {
                for iz in 0..16 {
                    for ix in 0..16 {
                        let idx = (iy >> 4) * 4096 + ((iy & 15) << 8) + (iz << 4) + ix;
                        if out[idx] != 0 {
                            top = iy as i32;
                        }
                    }
                }
            }
            tops.push(top);
        }
        let elapsed = start.elapsed();
        let per_chunk_ms = elapsed.as_secs_f64() * 1000.0 / chunk_count as f64;
        eprintln!(
            "synthetic chunk generation: {chunk_count} chunks in {elapsed:?} ({per_chunk_ms:.2} ms/chunk), surface tops {tops:?}"
        );
        let spread = tops.iter().max().unwrap() - tops.iter().min().unwrap();
        assert!(spread >= 4, "terrain should vary between chunks, tops={tops:?}");
    }
}
