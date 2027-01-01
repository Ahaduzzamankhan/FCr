use super::rng::LegacyRandomSource;
use super::v2_noise::{NoiseStackV2, PosFactory, Rng, SimplexNoise};

#[derive(Clone, Copy, Debug)]
pub struct BiomeProps {
    pub hash: u64,
    pub temperature: f32,
    pub modifier: u8,
}

pub struct BiomeNoises {
    temperature: SimplexNoise,
    info: SimplexNoise,
    frozen: Vec<(SimplexNoise, f64, f32)>,
}

impl BiomeNoises {
    pub fn new() -> Self {
        let mut rng = Rng::Legacy(LegacyRandomSource::new(1234));
        let temperature = SimplexNoise::from_rng(&mut rng, true);
        let mut rng = Rng::Legacy(LegacyRandomSource::new(2345));
        let info = SimplexNoise::from_rng(&mut rng, true);
        let mut rng = Rng::Legacy(LegacyRandomSource::new(3456));
        let frozen = vec![
            (SimplexNoise::from_rng(&mut rng, true), 1.0, 0.14285715_f32),
            (SimplexNoise::from_rng(&mut rng, true), 0.5, 0.2857143_f32),
            (SimplexNoise::from_rng(&mut rng, true), 0.25, 0.5714286_f32),
        ];
        Self {
            temperature,
            info,
            frozen,
        }
    }

    fn modify_temperature(&self, modifier: u8, base: f32, x: i32, z: i32) -> f32 {
        if modifier != 1 {
            return base;
        }
        let mut large = 0.0_f32;
        for (noise, freq, amp) in &self.frozen {
            let v = noise.get_2d(x as f64 * 0.05 * freq, z as f64 * 0.05 * freq);
            large += amp * v;
        }
        let ice_patches = ((large as f64) * (7.0_f32 as f64))
            + (self.info.get_2d(x as f64 * 0.2, z as f64 * 0.2) as f64);
        if ice_patches < 0.3 && (self.info.get_2d(x as f64 * 0.09, z as f64 * 0.09) as f64) < 0.8 {
            0.2
        } else {
            base
        }
    }

    pub fn temperature(&self, props: &BiomeProps, x: i32, y: i32, z: i32, sea_level: i32) -> f32 {
        let adjusted = self.modify_temperature(props.modifier, props.temperature, x, z);
        let snow_level = sea_level + 17;
        if y > snow_level {
            let v = self
                .temperature
                .get_2d((x as f32 / 8.0_f32) as f64, (z as f32 / 8.0_f32) as f64)
                * 8.0_f32;
            return adjusted - (v + y as f32 - snow_level as f32) * 0.05_f32 / 40.0_f32;
        }
        adjusted
    }

    pub fn cold_enough_to_snow(
        &self,
        props: &BiomeProps,
        x: i32,
        y: i32,
        z: i32,
        sea_level: i32,
    ) -> bool {
        !(self.temperature(props, x, y, z, sea_level) >= 0.15_f32)
    }

    pub fn should_melt(&self, props: &BiomeProps, x: i32, y: i32, z: i32, sea_level: i32) -> bool {
        self.temperature(props, x, y, z, sea_level) > 0.1_f32
    }
}

#[derive(Clone, Debug)]
pub enum SurfOp {
    Block(u32),
    ReturnNone,
    Jump(usize),
    JumpIfFalse(usize),
    BiomeSet(Vec<u64>),
    Y {
        anchor_y: i32,
        mult: i32,
        add_depth: bool,
    },
    Water {
        offset: i32,
        mult: i32,
        add_depth: bool,
    },
    StoneDepth {
        offset: i32,
        add_surface: bool,
        secondary_range: i32,
        ceiling: bool,
    },
    Hole,
    Steep,
    AbovePrelim,
    Noise {
        stack: u32,
        min: f64,
        max: f64,
        is3d: bool,
    },
    VGrad {
        true_y: i32,
        false_y: i32,
        factory: PosFactory,
    },
    Temperature,
    Not,
    Bandlands,
    OreVein {
        target: usize,
        density: u32,
        richness: u32,
        gap: u32,
        ore: u32,
        raw: u32,
        filler: u32,
        raw_chance: f32,
    },
    LegacyOreVein {
        target: usize,
        toggle: u32,
        ridged: u32,
        gap: u32,
        copper_ore: u32,
        copper_raw: u32,
        copper_filler: u32,
        iron_ore: u32,
        iron_raw: u32,
        iron_filler: u32,
        copper_min_y: i32,
        copper_max_y: i32,
        iron_min_y: i32,
        iron_max_y: i32,
    },
}

#[derive(Clone, Debug, Default)]
pub struct SurfaceProgram {
    pub ops: Vec<SurfOp>,
}

pub struct Zone {
    pub block_x: i32,
    pub block_z: i32,
    pub surface_depth: i32,
    pub surface_secondary: f64,
    pub min_surface_level: i32,
    pub gradient_x: i32,
    pub gradient_z: i32,
}

pub struct EvalCtx {
    pub zone: Zone,
    pub ix: usize,
    pub iy: usize,
    pub iz: usize,
    pub block_y: i32,
    pub stone_depth_above: i32,
    pub stone_depth_below: i32,
    pub water_height: i32,
    pub biome: BiomeProps,
    pub sea_level: i32,
}

pub struct SurfaceEnv<'a> {
    pub stacks: &'a [NoiseStackV2],
    pub clay_offset_stack: usize,
    pub clay_bands: &'a [u32],
    pub volume_height: usize,
    pub ore_buffers: &'a [Vec<f32>],
    pub ore_factory: PosFactory,
    pub biome_noises: &'a BiomeNoises,
}

pub struct ColumnNoiseCache {
    noise2d: Vec<Option<f64>>,
    clay_offset: Option<i32>,
    biome_hash: u64,
    biome_marks: Vec<u8>,
    block_x: i32,
    block_z: i32,
}

impl ColumnNoiseCache {
    pub fn empty() -> Self {
        Self {
            noise2d: Vec::new(),
            clay_offset: None,
            biome_hash: u64::MAX,
            biome_marks: Vec::new(),
            block_x: 0,
            block_z: 0,
        }
    }

    pub fn reset(&mut self, stack_count: usize, op_count: usize, block_x: i32, block_z: i32) {
        self.noise2d.clear();
        self.noise2d.resize(stack_count, None);
        self.clay_offset = None;
        self.biome_hash = u64::MAX;
        self.biome_marks.clear();
        self.biome_marks.resize(op_count, 0);
        self.block_x = block_x;
        self.block_z = block_z;
    }

    #[inline]
    fn biome_in(&mut self, op: usize, hash: u64, set: &[u64]) -> bool {
        if self.biome_hash != hash {
            self.biome_hash = hash;
            for m in self.biome_marks.iter_mut() {
                *m = 0;
            }
        }
        match self.biome_marks.get(op).copied().unwrap_or(0) {
            1 => false,
            2 => true,
            _ => {
                let ok = set.binary_search(&hash).is_ok();
                if let Some(m) = self.biome_marks.get_mut(op) {
                    *m = if ok { 2 } else { 1 };
                }
                ok
            }
        }
    }

    fn noise2d(&mut self, env: &SurfaceEnv, stack: usize) -> f64 {
        if let Some(v) = self.noise2d[stack] {
            return v;
        }
        let v = env.stacks[stack].get(self.block_x as f64, 0.0, self.block_z as f64) as f64;
        self.noise2d[stack] = Some(v);
        v
    }

    fn clay_offset(&mut self, env: &SurfaceEnv) -> i32 {
        if let Some(v) = self.clay_offset {
            return v;
        }
        let n =
            env.stacks[env.clay_offset_stack].get(self.block_x as f64, 0.0, self.block_z as f64);
        let v = (n * 4.0_f32 + 0.5_f32).floor() as i32;
        self.clay_offset = Some(v);
        v
    }
}

struct CondStack {
    bits: u64,
    len: u32,
}

impl CondStack {
    #[inline]
    fn new() -> Self {
        Self { bits: 0, len: 0 }
    }

    #[inline]
    fn push(&mut self, value: bool) {
        if self.len < 64 {
            let mask = 1u64 << self.len;
            if value {
                self.bits |= mask;
            } else {
                self.bits &= !mask;
            }
            self.len += 1;
        }
    }

    #[inline]
    fn pop(&mut self) -> bool {
        if self.len == 0 {
            return false;
        }
        self.len -= 1;
        (self.bits >> self.len) & 1 != 0
    }
}

impl SurfaceProgram {
    pub fn evaluate(
        &self,
        ec: &mut EvalCtx,
        env: &SurfaceEnv,
        cache: &mut ColumnNoiseCache,
    ) -> Option<u32> {
        let mut stack = CondStack::new();
        let mut pc = 0usize;
        while pc < self.ops.len() {
            match &self.ops[pc] {
                SurfOp::Block(id) => return Some(*id),
                SurfOp::ReturnNone => return None,
                SurfOp::Jump(t) => {
                    pc = *t;
                }
                SurfOp::JumpIfFalse(t) => {
                    let v = stack.pop();
                    if v {
                        pc += 1;
                    } else {
                        pc = *t;
                    }
                }
                SurfOp::BiomeSet(set) => {
                    let ok = cache.biome_in(pc, ec.biome.hash, set);
                    stack.push(ok);
                }
                SurfOp::Y {
                    anchor_y,
                    mult,
                    add_depth,
                } => {
                    let extra = if *add_depth { ec.stone_depth_above } else { 0 };
                    stack.push(ec.block_y + extra >= anchor_y + ec.zone.surface_depth * mult);
                }
                SurfOp::Water {
                    offset,
                    mult,
                    add_depth,
                } => {
                    let v = ec.water_height == i32::MIN
                        || ec.block_y + if *add_depth { ec.stone_depth_above } else { 0 }
                            >= ec.water_height + offset + ec.zone.surface_depth * mult;
                    stack.push(v);
                }
                SurfOp::StoneDepth {
                    offset,
                    add_surface,
                    secondary_range,
                    ceiling,
                } => {
                    let depth = if *ceiling {
                        ec.stone_depth_below
                    } else {
                        ec.stone_depth_above
                    };
                    let surf = if *add_surface {
                        ec.zone.surface_depth
                    } else {
                        0
                    };
                    let secondary = if *secondary_range == 0 {
                        0
                    } else {
                        let s = ec.zone.surface_secondary;
                        (((s - -1.0) / 2.0) * (*secondary_range) as f64) as i32
                    };
                    stack.push(depth <= 1 + offset + surf + secondary);
                }
                SurfOp::Hole => stack.push(ec.zone.surface_depth <= 0),
                SurfOp::Steep => stack.push(ec.zone.gradient_x <= -4 || ec.zone.gradient_z >= 4),
                SurfOp::AbovePrelim => stack.push(ec.block_y >= ec.zone.min_surface_level),
                SurfOp::Noise {
                    stack: s,
                    min,
                    max,
                    is3d,
                } => {
                    let v = if *is3d {
                        env.stacks[*s as usize].get(
                            ec.zone.block_x as f64,
                            ec.block_y as f64,
                            ec.zone.block_z as f64,
                        ) as f64
                    } else {
                        cache.noise2d(env, *s as usize)
                    };
                    stack.push(v >= *min && v <= *max);
                }
                SurfOp::VGrad {
                    true_y,
                    false_y,
                    factory,
                } => {
                    let v = if ec.block_y <= *true_y {
                        true
                    } else if ec.block_y >= *false_y {
                        false
                    } else {
                        let prob =
                            mth_map(ec.block_y as f64, *true_y as f64, *false_y as f64, 1.0, 0.0);
                        let mut rng = factory.at(ec.zone.block_x, ec.block_y, ec.zone.block_z);
                        (rng.next_f32() as f64) < prob
                    };
                    stack.push(v);
                }
                SurfOp::Temperature => {
                    let v = env.biome_noises.cold_enough_to_snow(
                        &ec.biome,
                        ec.zone.block_x,
                        ec.block_y,
                        ec.zone.block_z,
                        ec.sea_level,
                    );
                    stack.push(v);
                }
                SurfOp::Not => {
                    let v = stack.pop();
                    stack.push(!v);
                }
                SurfOp::Bandlands => {
                    let offset = cache.clay_offset(env);
                    let len = env.clay_bands.len() as i32;
                    let idx = (ec.block_y + offset + len).rem_euclid(len) as usize;
                    return Some(env.clay_bands[idx]);
                }
                SurfOp::OreVein {
                    target,
                    density,
                    richness,
                    gap,
                    ore,
                    raw,
                    filler,
                    raw_chance,
                } => {
                    let idx = ec.iy + (ec.iz + ec.ix * 16) * env.volume_height;
                    let density_val = env
                        .ore_buffers
                        .get(*density as usize)
                        .and_then(|b| b.get(idx))
                        .copied()
                        .unwrap_or(0.0);
                    if density_val <= 0.0 {
                        pc = *target;
                        continue;
                    }
                    let rich_val = env
                        .ore_buffers
                        .get(*richness as usize)
                        .and_then(|b| b.get(idx))
                        .copied()
                        .unwrap_or(0.0);
                    let gap_val = env
                        .ore_buffers
                        .get(*gap as usize)
                        .and_then(|b| b.get(idx))
                        .copied()
                        .unwrap_or(0.0);
                    let mut rng = env
                        .ore_factory
                        .at(ec.zone.block_x, ec.block_y, ec.zone.block_z);
                    if rng.next_f32() > density_val {
                        pc = *target;
                        continue;
                    }
                    let first = rng.next_f32();
                    if first < rich_val && gap_val < 0.0 {
                        let second = rng.next_f32();
                        return Some(if second < *raw_chance { *raw } else { *ore });
                    }
                    return Some(*filler);
                }
                SurfOp::LegacyOreVein {
                    target,
                    toggle,
                    ridged,
                    gap,
                    copper_ore,
                    copper_raw,
                    copper_filler,
                    iron_ore,
                    iron_raw,
                    iron_filler,
                    copper_min_y,
                    copper_max_y,
                    iron_min_y,
                    iron_max_y,
                } => {
                    let idx = ec.iy + (ec.iz + ec.ix * 16) * env.volume_height;
                    let toggle_val = env
                        .ore_buffers
                        .get(*toggle as usize)
                        .and_then(|b| b.get(idx))
                        .copied()
                        .unwrap_or(0.0);
                    let (ore, raw, filler, min_y, max_y) = if toggle_val > 0.0 {
                        (
                            *copper_ore,
                            *copper_raw,
                            *copper_filler,
                            *copper_min_y,
                            *copper_max_y,
                        )
                    } else {
                        (*iron_ore, *iron_raw, *iron_filler, *iron_min_y, *iron_max_y)
                    };
                    let y = ec.block_y;
                    if y < min_y || y > max_y {
                        pc = *target;
                        continue;
                    }
                    let edge = (max_y - y).min(y - min_y);
                    let edge_factor = clamped_map(edge as f64, 0.0, 20.0, -0.2, 0.0);
                    let abs_toggle = toggle_val.abs() as f64;
                    if abs_toggle + edge_factor < 0.4000000059604645 {
                        pc = *target;
                        continue;
                    }
                    let mut rng = env
                        .ore_factory
                        .at(ec.zone.block_x, ec.block_y, ec.zone.block_z);
                    if rng.next_f32() > 0.7 {
                        pc = *target;
                        continue;
                    }
                    let ridged_val = env
                        .ore_buffers
                        .get(*ridged as usize)
                        .and_then(|b| b.get(idx))
                        .copied()
                        .unwrap_or(0.0);
                    if ridged_val >= 0.0 {
                        pc = *target;
                        continue;
                    }
                    let richness = clamped_map(abs_toggle, 0.4, 0.6, 0.1, 0.3);
                    let gap_val = env
                        .ore_buffers
                        .get(*gap as usize)
                        .and_then(|b| b.get(idx))
                        .copied()
                        .unwrap_or(0.0);
                    if (rng.next_f32() as f64) < richness && gap_val > -0.30000001192092896 {
                        return Some(if rng.next_f32() < 0.02 { raw } else { ore });
                    }
                    return Some(filler);
                }
            }
            pc += 1;
        }
        None
    }
}

#[inline]
pub fn mth_map(value: f64, from_min: f64, from_max: f64, to_min: f64, to_max: f64) -> f64 {
    let t = (value - from_min) / (from_max - from_min);
    to_min + t * (to_max - to_min)
}

#[inline]
pub fn clamped_map(value: f64, from_min: f64, from_max: f64, to_min: f64, to_max: f64) -> f64 {
    let t = ((value - from_min) / (from_max - from_min)).clamp(0.0, 1.0);
    to_min + t * (to_max - to_min)
}

pub fn decode_surface(bytes: &[u8]) -> Result<SurfaceProgram, String> {
    let mut r = Reader::new(bytes);
    let count = r.u32()? as usize;
    let mut ops = Vec::with_capacity(count);
    for _ in 0..count {
        let op = r.u8()?;
        let ins = match op {
            0 => SurfOp::Block(r.u32()?),
            1 => SurfOp::ReturnNone,
            2 => SurfOp::Jump(r.u32()? as usize),
            3 => SurfOp::JumpIfFalse(r.u32()? as usize),
            4 => {
                let n = r.u32()? as usize;
                let mut set = Vec::with_capacity(n);
                for _ in 0..n {
                    set.push(r.u64()?);
                }
                set.sort_unstable();
                SurfOp::BiomeSet(set)
            }
            5 => SurfOp::Y {
                anchor_y: r.i32()?,
                mult: r.i32()?,
                add_depth: r.u8()? != 0,
            },
            6 => SurfOp::Water {
                offset: r.i32()?,
                mult: r.i32()?,
                add_depth: r.u8()? != 0,
            },
            7 => SurfOp::StoneDepth {
                offset: r.i32()?,
                add_surface: r.u8()? != 0,
                secondary_range: r.i32()?,
                ceiling: r.u8()? != 0,
            },
            8 => SurfOp::Hole,
            9 => SurfOp::Steep,
            10 => SurfOp::AbovePrelim,
            11 => SurfOp::Noise {
                stack: r.u32()?,
                min: r.f64()?,
                max: r.f64()?,
                is3d: r.u8()? != 0,
            },
            12 => {
                let true_y = r.i32()?;
                let false_y = r.i32()?;
                let kind = r.u8()?;
                let lo = r.u64()?;
                let hi = r.u64()?;
                let factory = if kind == 1 {
                    PosFactory::Legacy { seed: lo }
                } else {
                    PosFactory::Xoro { lo, hi }
                };
                SurfOp::VGrad {
                    true_y,
                    false_y,
                    factory,
                }
            }
            13 => SurfOp::Temperature,
            14 => SurfOp::Not,
            15 => SurfOp::Bandlands,
            16 => SurfOp::OreVein {
                target: r.u32()? as usize,
                density: r.u32()?,
                richness: r.u32()?,
                gap: r.u32()?,
                ore: r.u32()?,
                raw: r.u32()?,
                filler: r.u32()?,
                raw_chance: r.f32()?,
            },
            17 => SurfOp::LegacyOreVein {
                target: r.u32()? as usize,
                toggle: r.u32()?,
                ridged: r.u32()?,
                gap: r.u32()?,
                copper_ore: r.u32()?,
                copper_raw: r.u32()?,
                copper_filler: r.u32()?,
                iron_ore: r.u32()?,
                iron_raw: r.u32()?,
                iron_filler: r.u32()?,
                copper_min_y: r.i32()?,
                copper_max_y: r.i32()?,
                iron_min_y: r.i32()?,
                iron_max_y: r.i32()?,
            },
            _ => return Err(format!("bad surface op {}", op)),
        };
        ops.push(ins);
    }
    Ok(SurfaceProgram { ops })
}

pub struct Reader<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    pub fn new(data: &'a [u8]) -> Self {
        Self { data, pos: 0 }
    }

    pub fn remaining(&self) -> usize {
        self.data.len().saturating_sub(self.pos)
    }

    pub fn rest(&self) -> &'a [u8] {
        &self.data[self.pos..]
    }

    fn take(&mut self, n: usize) -> Result<&'a [u8], String> {
        if self.pos + n > self.data.len() {
            return Err("plan truncated".to_string());
        }
        let s = &self.data[self.pos..self.pos + n];
        self.pos += n;
        Ok(s)
    }

    pub fn u8(&mut self) -> Result<u8, String> {
        Ok(self.take(1)?[0])
    }

    pub fn u16(&mut self) -> Result<u16, String> {
        let b = self.take(2)?;
        Ok(u16::from_le_bytes([b[0], b[1]]))
    }

    pub fn u32(&mut self) -> Result<u32, String> {
        let b = self.take(4)?;
        Ok(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    pub fn i32(&mut self) -> Result<i32, String> {
        Ok(self.u32()? as i32)
    }

    pub fn u64(&mut self) -> Result<u64, String> {
        let b = self.take(8)?;
        let mut a = [0u8; 8];
        a.copy_from_slice(b);
        Ok(u64::from_le_bytes(a))
    }

    pub fn i64(&mut self) -> Result<i64, String> {
        Ok(self.u64()? as i64)
    }

    pub fn f32(&mut self) -> Result<f32, String> {
        Ok(f32::from_bits(self.u32()?))
    }

    pub fn f64(&mut self) -> Result<f64, String> {
        Ok(f64::from_bits(self.u64()?))
    }

    pub fn bytes(&mut self, n: usize) -> Result<&'a [u8], String> {
        self.take(n)
    }
}
