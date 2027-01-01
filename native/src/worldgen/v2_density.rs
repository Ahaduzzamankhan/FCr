use super::density::DensityVolume;
use super::v2_noise::{wrap, NoiseStackV2, PerlinV2, Rng};

thread_local! {
    static BLENDED_SCRATCH: std::cell::RefCell<(Vec<f32>, Vec<f32>, Vec<f32>)> = const {
        std::cell::RefCell::new((Vec::new(), Vec::new(), Vec::new()))
    };
}

#[derive(Clone, Copy, Debug)]
pub struct Node {
    pub op: u8,
    pub a: [f64; 8],
}

pub const OP_CONSTANT: u8 = 0;
pub const OP_GRADIENT: u8 = 1;
pub const OP_UNARY: u8 = 2;
pub const OP_BINARY: u8 = 3;
pub const OP_CLAMP: u8 = 4;
pub const OP_LERP: u8 = 5;
pub const OP_DISTANCE: u8 = 6;
pub const OP_NOISE: u8 = 7;
pub const OP_SHIFT_NOISE: u8 = 8;
pub const OP_RANGE_CHOICE: u8 = 9;
pub const OP_POW: u8 = 10;
pub const OP_ROUND: u8 = 11;
pub const OP_SLICE: u8 = 12;
pub const OP_BLEND_DENSITY: u8 = 13;
pub const OP_END_ISLAND: u8 = 14;
pub const OP_NOISE_TRANSPOSED: u8 = 15;
pub const OP_GRADIENT_FN: u8 = 16;
pub const OP_SPLINE: u8 = 17;
pub const OP_BLENDED_NOISE: u8 = 18;
pub const OP_UPSCALE: u8 = 19;
pub const OP_FIND_TOP_SURFACE: u8 = 20;
pub const OP_DOMAIN_WARP: u8 = 21;
pub const OP_SIMPLE: u8 = 22;
pub const OP_WEIRD_SCALED: u8 = 23;
pub const OP_BEARDIER: u8 = 24;

thread_local! {
    static BEARDIER_GRID: std::cell::RefCell<Option<(Vec<f32>, i32, i32, i32, usize)>> =
        const { std::cell::RefCell::new(None) };
}

pub fn set_beardier_grid(data: Vec<f32>, min_x: i32, min_y: i32, min_z: i32, height: usize) {
    BEARDIER_GRID.with(|cell| {
        *cell.borrow_mut() = Some((data, min_x, min_y, min_z, height));
    });
}

pub fn clear_beardier_grid() {
    BEARDIER_GRID.with(|cell| {
        *cell.borrow_mut() = None;
    });
}

fn beardier_at(x: i32, y: i32, z: i32) -> f32 {
    BEARDIER_GRID.with(|cell| {
        let guard = cell.borrow();
        if let Some((data, min_x, min_y, min_z, height)) = guard.as_ref() {
            let ix = (x - min_x) as usize;
            let iy = (y - min_y) as usize;
            let iz = (z - min_z) as usize;
            if ix < 16 && iz < 16 && iy < *height {
                let idx = iy + (iz + ix * 16) * height;
                if idx < data.len() {
                    return data[idx];
                }
            }
        }
        0.0
    })
}

fn rarity_map(v: f64, kind: u8) -> f64 {
    if kind == 0 {
        if v < -0.5 {
            0.75
        } else if v < 0.0 {
            1.0
        } else if v < 0.5 {
            1.5
        } else {
            2.0
        }
    } else if v < -0.75 {
        0.5
    } else if v < -0.5 {
        0.75
    } else if v < 0.5 {
        1.0
    } else if v < 0.75 {
        2.0
    } else {
        3.0
    }
}

#[derive(Clone, Debug)]
pub enum SplineNode {
    Constant(f32),
    Multipoint {
        coordinate: usize,
        locations: Vec<f32>,
        derivatives: Vec<f32>,
        values: Vec<usize>,
    },
}

#[derive(Clone, Debug, Default)]
pub struct DensityProgramV2 {
    pub noises: Vec<NoiseStackV2>,
    pub nodes: Vec<Node>,
    pub splines: Vec<SplineNode>,
}

#[derive(Clone, Copy)]
struct AxisPlan {
    exact: bool,
    sample_count: usize,
    sample_min_block: i32,
    sample_step: i32,
    min_cell: i32,
}

fn mode_samples(mode: u8) -> (i32, i32, bool) {
    match mode {
        0 => (0, 0, true),
        1 => (0, 1, true),
        2 => (0, 1, true),
        3 => (1, 2, true),
        4 => (1, 2, false),
        _ => (0, 0, true),
    }
}

fn plan_axis(
    mode: u8,
    cell_size: i32,
    min_block: i32,
    size: usize,
    mut step: i32,
) -> Option<AxisPlan> {
    let (before, after, exact) = mode_samples(mode);
    if size == 1 {
        step = cell_size;
    }
    let max_block = min_block + (size as i32 - 1) * step;
    let min_aligned = min_block % cell_size == 0;
    let max_aligned = max_block % cell_size == 0;
    let cell_divides_output = step % cell_size == 0;
    if cell_divides_output && min_aligned && exact {
        return Some(AxisPlan {
            exact: true,
            sample_count: size,
            sample_min_block: min_block,
            sample_step: step,
            min_cell: 0,
        });
    }
    if cell_size % step != 0 {
        return None;
    }
    let min_cell = min_block.div_euclid(cell_size);
    let max_cell = max_block.div_euclid(cell_size);
    let min_sample_cell = min_cell - before;
    let max_sample_cell = max_cell + (after - if exact && max_aligned { 1 } else { 0 }).max(0);
    Some(AxisPlan {
        exact: false,
        sample_count: (max_sample_cell - min_sample_cell + 1) as usize,
        sample_min_block: min_sample_cell * cell_size,
        sample_step: cell_size,
        min_cell,
    })
}

fn ease_in_out_sine(alpha: f32) -> f32 {
    -((std::f32::consts::PI * alpha).cos() - 1.0) / 2.0
}

fn coefficients(mode: u8, alpha: f32) -> ([f32; 4], usize) {
    let a = alpha;
    let a2 = a * a;
    let a3 = a2 * a;
    match mode {
        0 => ([1.0, 0.0, 0.0, 0.0], 0),
        1 => ([1.0 - a, a, 0.0, 0.0], 0),
        2 => {
            let t = ease_in_out_sine(a);
            ([1.0 - t, t, 0.0, 0.0], 0)
        }
        3 => (
            [
                -0.5 * a3 + a2 - 0.5 * a,
                1.5 * a3 - 2.5 * a2 + 1.0,
                -1.5 * a3 + 2.0 * a2 + 0.5 * a,
                0.5 * a3 - 0.5 * a2,
            ],
            1,
        ),
        _ => {
            let o = 1.0 - a;
            (
                [
                    o * o * o / 6.0,
                    (3.0 * a3 - 6.0 * a2 + 4.0) / 6.0,
                    (-3.0 * a3 + 3.0 * a2 + 3.0 * a + 1.0) / 6.0,
                    a3 / 6.0,
                ],
                1,
            )
        }
    }
}

impl DensityProgramV2 {
    pub fn eval_sub(&self, vol: &DensityVolume, root: usize) -> Vec<f32> {
        let mut pool: Vec<Vec<f32>> = Vec::new();
        self.eval_volume(vol, root, &mut pool);
        pool[root].clone()
    }

    pub fn blended_value(&self, node: &Node, x: f64, y: f64, z: f64) -> f32 {
        let min_s = node.a[0] as usize;
        let max_s = node.a[1] as usize;
        let main_s = node.a[2] as usize;
        let xz = node.a[3];
        let y_mul = node.a[4];
        let xz_main = node.a[5];
        let y_main = node.a[6];
        let smear_y = node.a[7];
        let x_mul = x * xz;
        let y_mul_c = y * y_mul;
        let z_mul = z * xz;
        let x_div = x * xz_main;
        let y_div = y * y_main;
        let z_div = z * xz_main;
        let y_off_main = if y_mul != 0.0 {
            smear_y * (y_main / y_mul)
        } else {
            0.0
        };
        let main_sum =
            self.noises[main_s].blended_octave_sum(x_div, y_div, z_div, y_off_main, y_div, 8);
        let choice = (main_sum / 10.0 + 1.0) / 2.0;
        let min_sum = if choice >= 1.0 {
            0.0
        } else {
            self.noises[min_s].blended_octave_sum(x_mul, y_mul_c, z_mul, smear_y, y_mul_c, 16)
        };
        let max_sum = if choice <= 0.0 {
            0.0
        } else {
            self.noises[max_s].blended_octave_sum(x_mul, y_mul_c, z_mul, smear_y, y_mul_c, 16)
        };
        let lo = min_sum / 512.0;
        let hi = max_sum / 512.0;
        let v = if choice < 0.0 {
            lo
        } else if choice > 1.0 {
            hi
        } else {
            lo + choice * (hi - lo)
        };
        (v / 128.0) as f32
    }

    fn needed_nodes_from(&self, roots: &[usize]) -> Vec<bool> {
        let mut needed = vec![false; self.nodes.len()];
        let mut stack: Vec<usize> = roots.to_vec();
        let mut spline_stack: Vec<usize> = Vec::new();
        while let Some(i) = stack.pop() {
            if i >= self.nodes.len() || needed[i] {
                continue;
            }
            needed[i] = true;
            let node = self.nodes[i];
            let push = |idx: usize, stack: &mut Vec<usize>| {
                if idx < self.nodes.len() {
                    stack.push(idx);
                }
            };
            match node.op {
                OP_UNARY => push(node.a[1] as usize, &mut stack),
                OP_BINARY => {
                    push(node.a[1] as usize, &mut stack);
                    push(node.a[2] as usize, &mut stack);
                }
                OP_CLAMP => push(node.a[0] as usize, &mut stack),
                OP_LERP => {
                    push(node.a[0] as usize, &mut stack);
                    push(node.a[1] as usize, &mut stack);
                    push(node.a[2] as usize, &mut stack);
                }
                OP_POW => {
                    push(node.a[0] as usize, &mut stack);
                    let exp_node = node.a[2] as i64;
                    if exp_node >= 0 {
                        push(exp_node as usize, &mut stack);
                    }
                }
                OP_ROUND => {
                    push(node.a[1] as usize, &mut stack);
                    push(node.a[2] as usize, &mut stack);
                }
                OP_SLICE => push(node.a[2] as usize, &mut stack),
                OP_BLEND_DENSITY => {
                    push(node.a[0] as usize, &mut stack);
                    push(node.a[1] as usize, &mut stack);
                }
                OP_SHIFT_NOISE => {
                    push(node.a[1] as usize, &mut stack);
                    push(node.a[2] as usize, &mut stack);
                    push(node.a[3] as usize, &mut stack);
                }
                OP_RANGE_CHOICE => {
                    push(node.a[0] as usize, &mut stack);
                    push(node.a[3] as usize, &mut stack);
                    push(node.a[4] as usize, &mut stack);
                }
                OP_UPSCALE => push(node.a[0] as usize, &mut stack),
                OP_FIND_TOP_SURFACE => {
                    push(node.a[0] as usize, &mut stack);
                    push(node.a[1] as usize, &mut stack);
                }
                OP_DOMAIN_WARP => {
                    push(node.a[0] as usize, &mut stack);
                    push(node.a[1] as usize, &mut stack);
                    push(node.a[2] as usize, &mut stack);
                    push(node.a[3] as usize, &mut stack);
                }
                OP_WEIRD_SCALED => push(node.a[0] as usize, &mut stack),
                OP_SPLINE => spline_stack.push(node.a[0] as usize),
                _ => {}
            }
            while let Some(sp) = spline_stack.pop() {
                if sp >= self.splines.len() {
                    continue;
                }
                if let SplineNode::Multipoint {
                    coordinate, values, ..
                } = &self.splines[sp]
                {
                    stack.push(*coordinate);
                    for &child in values {
                        spline_stack.push(child);
                    }
                }
            }
        }
        needed
    }

    pub fn eval_volume(&self, vol: &DensityVolume, root: usize, pool: &mut Vec<Vec<f32>>) {
        self.eval_volume_masked(vol, root, pool, None, None);
    }

    pub fn eval_volume_roots(
        &self,
        vol: &DensityVolume,
        roots: &[usize],
        pool: &mut Vec<Vec<f32>>,
    ) {
        let needed = self.needed_nodes_from(roots);
        let root = roots.first().copied().unwrap_or(0);
        self.eval_volume_needed(vol, root, pool, None, None, &needed);
    }

    pub fn eval_volume_masked(
        &self,
        vol: &DensityVolume,
        root: usize,
        pool: &mut Vec<Vec<f32>>,
        skip_mask: Option<&[bool]>,
        override_values: Option<&[f32]>,
    ) {
        let needed = self.needed_nodes_from(&[root]);
        self.eval_volume_needed(vol, root, pool, skip_mask, override_values, &needed);
    }

    fn eval_volume_needed(
        &self,
        vol: &DensityVolume,
        root: usize,
        pool: &mut Vec<Vec<f32>>,
        skip_mask: Option<&[bool]>,
        override_values: Option<&[f32]>,
        needed: &[bool],
    ) {
        let len = vol.size();
        while pool.len() < self.nodes.len() {
            pool.push(Vec::new());
        }
        for i in 0..self.nodes.len() {
            if !needed.get(i).copied().unwrap_or(false) {
                continue;
            }
            if pool[i].len() != len {
                pool[i].clear();
                pool[i].resize(len, 0.0);
            } else if skip_mask.is_some() {
                pool[i].fill(0.0);
            }
            let node = self.nodes[i];
            match node.op {
                OP_CONSTANT => {
                    pool[i].fill(node.a[0] as f32);
                }
                OP_GRADIENT_FN => {
                    let axis = node.a[0] as u8;
                    let tiling = node.a[1] as u8;
                    let from = node.a[2] as i32;
                    let to = node.a[3] as i32;
                    let from_v = node.a[4] as f32;
                    let to_v = node.a[5] as f32;
                    let span = to - from;
                    let factor = (to_v - from_v) / span as f32;
                    let mut idx = 0usize;
                    for ix in 0..vol.size_x {
                        let cx = vol.block_x(ix);
                        for iz in 0..vol.size_z {
                            let cz = vol.block_z(iz);
                            for iy in 0..vol.size_y {
                                let coord = match axis {
                                    0 => cx,
                                    1 => vol.block_y(iy),
                                    _ => cz,
                                };
                                let val = match tiling {
                                    0 => {
                                        let clamped = coord.clamp(from.min(to), from.max(to));
                                        from_v + (clamped - from) as f32 * factor
                                    }
                                    1 => {
                                        let rel = coord - from;
                                        from_v + rel.rem_euclid(span) as f32 * factor
                                    }
                                    _ => {
                                        let rel = coord - from;
                                        let tile = rel.div_euclid(span);
                                        let local = rel - tile * span;
                                        if tile & 1 == 0 {
                                            from_v + local as f32 * factor
                                        } else {
                                            from_v + (span - local) as f32 * factor
                                        }
                                    }
                                };
                                pool[i][idx] = val;
                                idx += 1;
                            }
                        }
                    }
                }
                OP_UNARY => {
                    let op = node.a[0] as u8;
                    let src = node.a[1] as usize;
                    for idx in 0..len {
                        let x = pool[src][idx];
                        let v = match op {
                            0 => x.abs(),
                            1 => x * x,
                            2 => x * x * x,
                            3 => {
                                if x > 0.0 {
                                    x
                                } else {
                                    x * 0.5
                                }
                            }
                            4 => {
                                if x > 0.0 {
                                    x
                                } else {
                                    x * 0.25
                                }
                            }
                            5 => {
                                let c = x.clamp(-1.0, 1.0);
                                c / 2.0 - (c * c * c) / 24.0
                            }
                            6 => 1.0 / x,
                            7 => (x as f64).sqrt() as f32,
                            8 => -x,
                            9 => (x as f64).ln() as f32,
                            _ => {
                                if x.is_nan() {
                                    f32::NAN
                                } else if x == 0.0 {
                                    x
                                } else if x > 0.0 {
                                    1.0
                                } else {
                                    -1.0
                                }
                            }
                        };
                        pool[i][idx] = v;
                    }
                }
                OP_BINARY => {
                    let op = node.a[0] as u8;
                    let l = node.a[1] as usize;
                    let r = node.a[2] as usize;
                    for idx in 0..len {
                        let x = pool[l][idx];
                        let y = pool[r][idx];
                        let v = match op {
                            0 => x + y,
                            1 => x * y,
                            2 => {
                                if x.is_nan() || y.is_nan() {
                                    f32::NAN
                                } else if x < y {
                                    x
                                } else {
                                    y
                                }
                            }
                            3 => {
                                if x.is_nan() || y.is_nan() {
                                    f32::NAN
                                } else if x > y {
                                    x
                                } else {
                                    y
                                }
                            }
                            4 => x - y,
                            _ => x / y,
                        };
                        pool[i][idx] = v;
                    }
                }
                OP_CLAMP => {
                    let src = node.a[0] as usize;
                    let min = node.a[1] as f32;
                    let max = node.a[2] as f32;
                    for idx in 0..len {
                        pool[i][idx] = pool[src][idx].clamp(min, max);
                    }
                }
                OP_LERP => {
                    let alpha = node.a[0] as usize;
                    let av = node.a[1] as usize;
                    let bv = node.a[2] as usize;
                    for idx in 0..len {
                        let a = pool[alpha][idx];
                        let va = pool[av][idx];
                        let vb = pool[bv][idx];
                        pool[i][idx] = if a == 0.0 {
                            va
                        } else if a == 1.0 {
                            vb
                        } else {
                            va + a * (vb - va)
                        };
                    }
                }
                OP_DISTANCE => {
                    let px = node.a[0] as f32;
                    let py = node.a[1] as f32;
                    let pz = node.a[2] as f32;
                    let metric = node.a[3] as u8;
                    for idx in 0..len {
                        let (ix, iy, iz) = unindex(vol, idx);
                        let dx = px - vol.block_x(ix) as f32;
                        let dy = py - vol.block_y(iy) as f32;
                        let dz = pz - vol.block_z(iz) as f32;
                        let v = match metric {
                            0 => ((dx * dx + dy * dy + dz * dz) as f64).sqrt() as f32,
                            1 => dx * dx + dy * dy + dz * dz,
                            2 => dx.abs() + dy.abs() + dz.abs(),
                            _ => dx.abs().max(dy.abs()).max(dz.abs()),
                        };
                        pool[i][idx] = v;
                    }
                }
                OP_NOISE => {
                    let stack = node.a[0] as usize;
                    let xz = node.a[1];
                    let y = node.a[2];
                    let amp = node.a[3] as f32;
                    self.noises[stack].add_to_volume_masked(
                        &mut pool[i],
                        vol.size_x,
                        vol.size_y,
                        vol.size_z,
                        vol.min_block_x,
                        vol.min_block_y,
                        vol.min_block_z,
                        vol.step_x,
                        vol.step_y,
                        vol.step_z,
                        xz,
                        y,
                        amp,
                        skip_mask,
                    );
                }
                OP_NOISE_TRANSPOSED => {
                    let stack = node.a[0] as usize;
                    let xz = node.a[1];
                    let amp = node.a[2] as f32;
                    let noise = &self.noises[stack];
                    let mut idx = 0usize;
                    for ix in 0..vol.size_x {
                        let bx = vol.block_x(ix) as f64;
                        for iz in 0..vol.size_z {
                            let bz = vol.block_z(iz) as f64;
                            let base = idx;
                            let value = if skip_mask.is_none() {
                                noise.get(bz * xz, bx * xz, 0.0) * amp
                            } else {
                                let column_has_work = (0..vol.size_y).any(|iy| {
                                    !skip_mask.is_some_and(|mask| {
                                        mask.get(base + iy).copied().unwrap_or(false)
                                    })
                                });
                                if column_has_work {
                                    noise.get(bz * xz, bx * xz, 0.0) * amp
                                } else {
                                    0.0
                                }
                            };
                            if skip_mask.is_none() {
                                let end = idx + vol.size_y;
                                pool[i][idx..end].fill(value);
                                idx = end;
                            } else {
                                for _ in 0..vol.size_y {
                                    if !skip_mask
                                        .is_some_and(|mask| mask.get(idx).copied().unwrap_or(false))
                                    {
                                        pool[i][idx] = value;
                                    }
                                    idx += 1;
                                }
                            }
                        }
                    }
                }
                OP_SHIFT_NOISE => {
                    let stack = node.a[0] as usize;
                    let sx = node.a[1] as usize;
                    let sy = node.a[2] as usize;
                    let sz = node.a[3] as usize;
                    let xz = node.a[4];
                    let y = node.a[5];
                    let amp = node.a[6] as f32;
                    let noise = &self.noises[stack];
                    let mut idx = 0usize;
                    for ix in 0..vol.size_x {
                        let bx = vol.block_x(ix) as f64;
                        for iz in 0..vol.size_z {
                            let bz = vol.block_z(iz) as f64;
                            for iy in 0..vol.size_y {
                                if !skip_mask
                                    .is_some_and(|mask| mask.get(idx).copied().unwrap_or(false))
                                {
                                    let by = vol.block_y(iy) as f64;
                                    let nx = bx * xz + pool[sx][idx] as f64;
                                    let ny = by * y + pool[sy][idx] as f64;
                                    let nz = bz * xz + pool[sz][idx] as f64;
                                    pool[i][idx] = noise.get(nx, ny, nz) * amp;
                                }
                                idx += 1;
                            }
                        }
                    }
                }
                OP_RANGE_CHOICE => {
                    let input = node.a[0] as usize;
                    let min = node.a[1] as f32;
                    let max = node.a[2] as f32;
                    let in_r = node.a[3] as usize;
                    let out_r = node.a[4] as usize;
                    for idx in 0..len {
                        let v = pool[input][idx];
                        pool[i][idx] = if v >= min && v < max {
                            pool[in_r][idx]
                        } else {
                            pool[out_r][idx]
                        };
                    }
                }
                OP_POW => {
                    let base = node.a[0] as usize;
                    let exp_node = node.a[2] as i64;
                    for idx in 0..len {
                        let exp = if exp_node >= 0 {
                            pool[exp_node as usize][idx] as f64
                        } else {
                            node.a[1] as f32 as f64
                        };
                        pool[i][idx] = (pool[base][idx] as f64).powf(exp) as f32;
                    }
                }
                OP_ROUND => {
                    let mode = node.a[0] as u8;
                    let input = node.a[1] as usize;
                    let multiple = node.a[2] as usize;
                    for idx in 0..len {
                        let x = pool[input][idx];
                        let m = pool[multiple][idx];
                        if m == 0.0 {
                            pool[i][idx] = x;
                            continue;
                        }
                        let q = x / m;
                        let r = match mode {
                            0 => q.floor(),
                            1 => (q + 0.5).floor(),
                            2 => q.ceil(),
                            _ => {
                                if q > 0.0 {
                                    q.floor()
                                } else {
                                    q.ceil()
                                }
                            }
                        };
                        pool[i][idx] = r * m;
                    }
                }
                OP_SLICE => {
                    let axis = node.a[0] as u8;
                    let coord = node.a[1] as i32;
                    let input = node.a[2] as usize;
                    match axis {
                        1 => {
                            let sub = DensityVolume::with_step(
                                vol.size_x,
                                1,
                                vol.size_z,
                                vol.min_block_x,
                                coord,
                                vol.min_block_z,
                                vol.step_x,
                                vol.step_y,
                                vol.step_z,
                            );
                            let vals = self.eval_sub(&sub, input);
                            for ix in 0..vol.size_x {
                                for iz in 0..vol.size_z {
                                    let v = vals[ix * vol.size_z + iz];
                                    for iy in 0..vol.size_y {
                                        pool[i][vol.index_unchecked(ix, iy, iz)] = v;
                                    }
                                }
                            }
                        }
                        0 | 2 => {
                            let (sx, sz) = if axis == 0 {
                                (1, vol.size_z)
                            } else {
                                (vol.size_x, 1)
                            };
                            let sub = DensityVolume::with_step(
                                sx,
                                vol.size_y,
                                sz,
                                if axis == 0 { coord } else { vol.min_block_x },
                                vol.min_block_y,
                                if axis == 2 { coord } else { vol.min_block_z },
                                vol.step_x,
                                vol.step_y,
                                vol.step_z,
                            );
                            let vals = self.eval_sub(&sub, input);
                            for ix in 0..vol.size_x {
                                for iz in 0..vol.size_z {
                                    let (six, siz) = if axis == 0 { (0, iz) } else { (ix, 0) };
                                    for iy in 0..vol.size_y {
                                        let s = six + (siz + 0) * sx;
                                        let _ = s;
                                        let si = iy + (siz + six * sz) * vol.size_y;
                                        pool[i][vol.index_unchecked(ix, iy, iz)] = vals[si];
                                    }
                                }
                            }
                        }
                        _ => {}
                    }
                }
                OP_BLEND_DENSITY => {
                    let input = node.a[0] as usize;
                    let alpha = node.a[1] as usize;
                    for idx in 0..len {
                        let d = pool[input][idx];
                        let a = pool[alpha][idx].clamp(0.0, 1.0);
                        pool[i][idx] = if d < 0.0 {
                            d * (1.0 - a)
                        } else {
                            d + a * (1.0 - d)
                        };
                    }
                }
                OP_END_ISLAND => {
                    let seed = node.a[0].to_bits() as i64;
                    let simplex = end_island_simplex(seed);
                    for ix in 0..vol.size_x {
                        let bx = vol.block_x(ix);
                        for iz in 0..vol.size_z {
                            let bz = vol.block_z(iz);
                            let v = end_island_value(&simplex, bx, bz);
                            for iy in 0..vol.size_y {
                                let idx = vol.index_unchecked(ix, iy, iz);
                                if !skip_mask
                                    .is_some_and(|mask| mask.get(idx).copied().unwrap_or(false))
                                {
                                    pool[i][idx] = v;
                                }
                            }
                        }
                    }
                }
                OP_SPLINE => {
                    let root_sp = node.a[0] as usize;
                    for idx in 0..len {
                        pool[i][idx] = self.eval_spline(root_sp, idx, pool);
                    }
                }
                OP_BLENDED_NOISE => {
                    let min_s = node.a[0] as usize;
                    let max_s = node.a[1] as usize;
                    let main_s = node.a[2] as usize;
                    let xz = node.a[3];
                    let y_mul = node.a[4];
                    let xz_main = node.a[5];
                    let y_main = node.a[6];
                    let smear_y = node.a[7];
                    let y_off_main = if y_mul != 0.0 {
                        smear_y * (y_main / y_mul)
                    } else {
                        0.0
                    };
                    BLENDED_SCRATCH.with(|cell| {
                        let mut scratch = cell.borrow_mut();
                        let (bmain, bmin, bmax) = &mut *scratch;
                        if bmain.len() != len {
                            bmain.resize(len, 0.0);
                            bmin.resize(len, 0.0);
                            bmax.resize(len, 0.0);
                        } else {
                            bmain.fill(0.0);
                            bmin.fill(0.0);
                            bmax.fill(0.0);
                        }
                    self.noises[main_s].blended_octave_sum_volume(
                        bmain.as_mut_slice(),
                        vol.size_x,
                        vol.size_y,
                        vol.size_z,
                        vol.min_block_x,
                        vol.min_block_y,
                        vol.min_block_z,
                        vol.step_x,
                        vol.step_y,
                        vol.step_z,
                        xz_main,
                        y_main,
                        y_off_main,
                        y_main,
                        8,
                        skip_mask,
                    );
                    self.noises[min_s].blended_octave_sum_volume(
                        bmin.as_mut_slice(),
                        vol.size_x,
                        vol.size_y,
                        vol.size_z,
                        vol.min_block_x,
                        vol.min_block_y,
                        vol.min_block_z,
                        vol.step_x,
                        vol.step_y,
                        vol.step_z,
                        xz,
                        y_mul,
                        smear_y,
                        y_mul,
                        16,
                        skip_mask,
                    );
                    self.noises[max_s].blended_octave_sum_volume(
                        bmax.as_mut_slice(),
                        vol.size_x,
                        vol.size_y,
                        vol.size_z,
                        vol.min_block_x,
                        vol.min_block_y,
                        vol.min_block_z,
                        vol.step_x,
                        vol.step_y,
                        vol.step_z,
                        xz,
                        y_mul,
                        smear_y,
                        y_mul,
                        16,
                        skip_mask,
                    );
                    for idx in 0..len {
                        if skip_mask.is_some_and(|mask| mask.get(idx).copied().unwrap_or(false)) {
                            continue;
                        }
                        let choice = (bmain[idx] as f64 / 10.0 + 1.0) / 2.0;
                        let lo = bmin[idx] as f64 / 512.0;
                        let hi = bmax[idx] as f64 / 512.0;
                        let v = if choice < 0.0 {
                            lo
                        } else if choice > 1.0 {
                            hi
                        } else {
                            lo + choice * (hi - lo)
                        };
                        pool[i][idx] = (v / 128.0) as f32;
                    }
                    });
                }
                OP_UPSCALE => {
                    let input = node.a[0] as usize;
                    let mx = node.a[1] as u8;
                    let cx = node.a[2] as i32;
                    let my = node.a[3] as u8;
                    let cy = node.a[4] as i32;
                    let mz = node.a[5] as u8;
                    let cz = node.a[6] as i32;
                    let px = plan_axis(mx, cx, vol.min_block_x, vol.size_x, vol.step_x);
                    let py = plan_axis(my, cy, vol.min_block_y, vol.size_y, vol.step_y);
                    let pz = plan_axis(mz, cz, vol.min_block_z, vol.size_z, vol.step_z);
                    match (px, py, pz) {
                        (Some(ax), Some(ay), Some(az)) => {
                            if ax.exact && ay.exact && az.exact {
                                let vals = self.eval_sub(vol, input);
                                pool[i].copy_from_slice(&vals);
                            } else {
                                let cell_vol = DensityVolume::with_step(
                                    ax.sample_count,
                                    ay.sample_count,
                                    az.sample_count,
                                    ax.sample_min_block,
                                    ay.sample_min_block,
                                    az.sample_min_block,
                                    ax.sample_step,
                                    ay.sample_step,
                                    az.sample_step,
                                );
                                let cells = self.eval_sub(&cell_vol, input);
                                let mut cxs: Vec<([f32; 4], i32)> = Vec::with_capacity(vol.size_x);
                                let mut cys: Vec<([f32; 4], i32)> = Vec::with_capacity(vol.size_y);
                                let mut czs: Vec<([f32; 4], i32)> = Vec::with_capacity(vol.size_z);
                                for ix in 0..vol.size_x {
                                    if ax.exact {
                                        cxs.push(([1.0, 0.0, 0.0, 0.0], ix as i32));
                                    } else {
                                        let bx = vol.block_x(ix);
                                        let cell = bx.div_euclid(cx);
                                        let local = bx.rem_euclid(cx);
                                        let alpha = local as f32 / cx as f32;
                                        let (c, _) = coefficients(mx, alpha);
                                        let start = cell - cell_offset(mx);
                                        cxs.push((c, start - ax.min_cell));
                                    }
                                }
                                for iy in 0..vol.size_y {
                                    if ay.exact {
                                        cys.push(([1.0, 0.0, 0.0, 0.0], iy as i32));
                                    } else {
                                        let by = vol.block_y(iy);
                                        let cell = by.div_euclid(cy);
                                        let local = by.rem_euclid(cy);
                                        let alpha = local as f32 / cy as f32;
                                        let (c, _) = coefficients(my, alpha);
                                        cys.push((c, cell - cell_offset(my) - ay.min_cell));
                                    }
                                }
                                for iz in 0..vol.size_z {
                                    if az.exact {
                                        czs.push(([1.0, 0.0, 0.0, 0.0], iz as i32));
                                    } else {
                                        let bz = vol.block_z(iz);
                                        let cell = bz.div_euclid(cz);
                                        let local = bz.rem_euclid(cz);
                                        let alpha = local as f32 / cz as f32;
                                        let (c, _) = coefficients(mz, alpha);
                                        czs.push((c, cell - cell_offset(mz) - az.min_cell));
                                    }
                                }
                                let sx = ax.sample_count;
                                let sy = ay.sample_count;
                                let sz = az.sample_count;
                                for ix in 0..vol.size_x {
                                    let (cxv, x0) = cxs[ix];
                                    for iz in 0..vol.size_z {
                                        let (czv, z0) = czs[iz];
                                        for iy in 0..vol.size_y {
                                            let (cyv, y0) = cys[iy];
                                            let mut total = 0.0_f32;
                                            for kz in 0..sample_len(mz) {
                                                let zi = z0 + kz as i32;
                                                if zi < 0 || zi >= sz as i32 || czv[kz] == 0.0 {
                                                    continue;
                                                }
                                                for kx in 0..sample_len(mx) {
                                                    let xi = x0 + kx as i32;
                                                    if xi < 0 || xi >= sx as i32 || cxv[kx] == 0.0 {
                                                        continue;
                                                    }
                                                    let mut ysum = 0.0_f32;
                                                    for ky in 0..sample_len(my) {
                                                        let yi = y0 + ky as i32;
                                                        if yi < 0
                                                            || yi >= sy as i32
                                                            || cyv[ky] == 0.0
                                                        {
                                                            continue;
                                                        }
                                                        let idx = yi as usize
                                                            + (zi as usize + xi as usize * sz) * sy;
                                                        ysum += cyv[ky] * cells[idx];
                                                    }
                                                    total += cxv[kx] * czv[kz] * ysum;
                                                }
                                            }
                                            pool[i][vol.index_unchecked(ix, iy, iz)] = total;
                                        }
                                    }
                                }
                            }
                        }
                        _ => {
                            let bx = DensityVolume::with_step(
                                (vol.size_x - 1) * vol.step_x as usize + 1,
                                (vol.size_y - 1) * vol.step_y as usize + 1,
                                (vol.size_z - 1) * vol.step_z as usize + 1,
                                vol.min_block_x,
                                vol.min_block_y,
                                vol.min_block_z,
                                1,
                                1,
                                1,
                            );
                            let mut subpool: Vec<Vec<f32>> = Vec::new();
                            self.eval_volume(&bx, i, &mut subpool);
                            for ix in 0..vol.size_x {
                                for iz in 0..vol.size_z {
                                    for iy in 0..vol.size_y {
                                        let src = bx.index_unchecked(
                                            ix * vol.step_x as usize,
                                            iy * vol.step_y as usize,
                                            iz * vol.step_z as usize,
                                        );
                                        pool[i][vol.index_unchecked(ix, iy, iz)] = subpool[i][src];
                                    }
                                }
                            }
                        }
                    }
                }
                OP_FIND_TOP_SURFACE => {
                    let density = node.a[0] as usize;
                    let upper_bound = node.a[1] as usize;
                    let lower_bound = node.a[2] as i32;
                    let cell_height = node.a[3] as i32;
                    let ub_vol = DensityVolume::with_step(
                        vol.size_x,
                        1,
                        vol.size_z,
                        vol.min_block_x,
                        0,
                        vol.min_block_z,
                        vol.step_x,
                        vol.step_y,
                        vol.step_z,
                    );
                    let ub = self.eval_sub(&ub_vol, upper_bound);
                    let cols = vol.size_x * vol.size_z;
                    let mut tops = vec![0i32; cols];
                    let mut max_top = i32::MIN;
                    for ix in 0..vol.size_x {
                        for iz in 0..vol.size_z {
                            let u = ub[ix * vol.size_z + iz];
                            let top_y = (u / cell_height as f32).floor() as i32 * cell_height;
                            let mut t = top_y;
                            if t <= lower_bound {
                                t = lower_bound;
                            } else {
                                if t > max_top {
                                    max_top = t;
                                }
                            }
                            tops[ix * vol.size_z + iz] = t;
                        }
                    }
                    let min_probe = {
                        let d = lower_bound.div_euclid(cell_height) * cell_height;
                        if d < lower_bound {
                            d + cell_height
                        } else {
                            d
                        }
                    };
                    let probe_vals: Vec<f32> = if max_top >= min_probe {
                        let count_y = ((max_top - min_probe) / cell_height + 1) as usize;
                        let pv = DensityVolume::with_step(
                            vol.size_x,
                            count_y,
                            vol.size_z,
                            vol.min_block_x,
                            min_probe,
                            vol.min_block_z,
                            vol.step_x,
                            cell_height,
                            vol.step_z,
                        );
                        self.eval_sub(&pv, density)
                    } else {
                        Vec::new()
                    };
                    let count_y = if max_top >= min_probe {
                        ((max_top - min_probe) / cell_height + 1) as usize
                    } else {
                        0
                    };
                    for ix in 0..vol.size_x {
                        for iz in 0..vol.size_z {
                            let mut result = lower_bound as f32;
                            let t = tops[ix * vol.size_z + iz];
                            if t > lower_bound {
                                let start = ((t - min_probe) / cell_height) as usize;
                                if count_y > 0 {
                                    for k in (0..=start.min(count_y - 1)).rev() {
                                        let idx = k + (iz + ix * vol.size_z) * count_y;
                                        if probe_vals[idx] > 0.0 {
                                            result = (min_probe + k as i32 * cell_height) as f32;
                                            break;
                                        }
                                    }
                                }
                            }
                            for iy in 0..vol.size_y {
                                pool[i][vol.index_unchecked(ix, iy, iz)] = result;
                            }
                        }
                    }
                }
                OP_SIMPLE => {
                    let kind = node.a[0] as u8;
                    let v = match kind {
                        0 => 1.0_f32,
                        1 | 2 => 0.0_f32,
                        _ => 0.0_f32,
                    };
                    pool[i].fill(v);
                }
                OP_WEIRD_SCALED => {
                    let input = node.a[0] as usize;
                    let stack = node.a[1] as usize;
                    let kind = node.a[2] as u8;
                    let noise = &self.noises[stack];
                    let mut idx = 0usize;
                    for ix in 0..vol.size_x {
                        let bx = vol.block_x(ix) as f64;
                        for iz in 0..vol.size_z {
                            let bz = vol.block_z(iz) as f64;
                            for iy in 0..vol.size_y {
                                if !skip_mask
                                    .is_some_and(|mask| mask.get(idx).copied().unwrap_or(false))
                                {
                                    let mapped = rarity_map(pool[input][idx] as f64, kind);
                                    let by = vol.block_y(iy) as f64;
                                    pool[i][idx] = (mapped
                                        * noise.get(bx / mapped, by / mapped, bz / mapped).abs()
                                            as f64)
                                        as f32;
                                }
                                idx += 1;
                            }
                        }
                    }
                }
                OP_DOMAIN_WARP => {
                    let input = node.a[0] as usize;
                    let warp_x = node.a[1] as usize;
                    let warp_y = node.a[2] as usize;
                    let warp_z = node.a[3] as usize;
                    let mut coords: Vec<(i32, i32, i32)> = Vec::with_capacity(len);
                    let mut min_x = i32::MAX;
                    let mut min_y = i32::MAX;
                    let mut min_z = i32::MAX;
                    let mut max_x = i32::MIN;
                    let mut max_y = i32::MIN;
                    let mut max_z = i32::MIN;
                    let mut idx = 0usize;
                    for ix in 0..vol.size_x {
                        let bx = vol.block_x(ix);
                        for iz in 0..vol.size_z {
                            let bz = vol.block_z(iz);
                            for iy in 0..vol.size_y {
                                let by = vol.block_y(iy);
                                let tx = bx.wrapping_add(pool[warp_x][idx] as i32);
                                let ty = by.wrapping_add(pool[warp_y][idx] as i32);
                                let tz = bz.wrapping_add(pool[warp_z][idx] as i32);
                                coords.push((tx, ty, tz));
                                min_x = min_x.min(tx);
                                min_y = min_y.min(ty);
                                min_z = min_z.min(tz);
                                max_x = max_x.max(tx);
                                max_y = max_y.max(ty);
                                max_z = max_z.max(tz);
                                idx += 1;
                            }
                        }
                    }
                    let sx = max_x as i64 - min_x as i64 + 1;
                    let sy = max_y as i64 - min_y as i64 + 1;
                    let sz = max_z as i64 - min_z as i64 + 1;
                    let total = sx.checked_mul(sy).and_then(|v| v.checked_mul(sz));
                    let naive = match total {
                        Some(v) => v > i32::MAX as i64 || v > (len as i64) * 16,
                        None => false,
                    };
                    if naive || total.map_or(true, |v| v <= 0 || v > 64_000_000) {
                        idx = 0;
                        for (tx, ty, tz) in &coords {
                            if !skip_mask
                                .is_some_and(|mask| mask.get(idx).copied().unwrap_or(false))
                            {
                                pool[i][idx] = self.eval_point(input, *tx, *ty, *tz);
                            }
                            idx += 1;
                        }
                    } else {
                        let bbox = DensityVolume::with_step(
                            sx as usize,
                            sy as usize,
                            sz as usize,
                            min_x,
                            min_y,
                            min_z,
                            1,
                            1,
                            1,
                        );
                        let vals = self.eval_sub(&bbox, input);
                        for (idx, (tx, ty, tz)) in coords.iter().enumerate() {
                            if !skip_mask
                                .is_some_and(|mask| mask.get(idx).copied().unwrap_or(false))
                            {
                                let bi = bbox.index_unchecked(
                                    (*tx - min_x) as usize,
                                    (*ty - min_y) as usize,
                                    (*tz - min_z) as usize,
                                );
                                pool[i][idx] = vals[bi];
                            }
                        }
                    }
                }
                OP_BEARDIER => {
                    BEARDIER_GRID.with(|cell| {
                        let guard = cell.borrow();
                        if let Some((data, grid_min_x, grid_min_y, grid_min_z, grid_height)) =
                            guard.as_ref()
                        {
                            let mut idx = 0usize;
                            for ix in 0..vol.size_x {
                                let gx = vol.block_x(ix) - *grid_min_x;
                                for iz in 0..vol.size_z {
                                    let gz = vol.block_z(iz) - *grid_min_z;
                                    let in_xz = gx >= 0 && gx < 16 && gz >= 0 && gz < 16;
                                    for iy in 0..vol.size_y {
                                        if !skip_mask.is_some_and(|mask| {
                                            mask.get(idx).copied().unwrap_or(false)
                                        }) {
                                            let gy = vol.block_y(iy) - *grid_min_y;
                                            if in_xz && gy >= 0 && (gy as usize) < *grid_height {
                                                let src = gy as usize
                                                    + (gz as usize + (gx as usize) * 16)
                                                        * *grid_height;
                                                pool[i][idx] =
                                                    if src < data.len() { data[src] } else { 0.0 };
                                            } else {
                                                pool[i][idx] = 0.0;
                                            }
                                        }
                                        idx += 1;
                                    }
                                }
                            }
                        } else {
                            pool[i].fill(0.0);
                        }
                    });
                }
                _ => {}
            }
        }
        if let (Some(mask), Some(values)) = (skip_mask, override_values) {
            if mask.len() == len && values.len() == len {
                for idx in 0..len {
                    if mask[idx] {
                        pool[root][idx] = values[idx];
                    }
                }
            }
        }
    }

    pub fn eval_point(&self, node_idx: usize, x: i32, y: i32, z: i32) -> f32 {
        let node = self.nodes[node_idx];
        match node.op {
            OP_CONSTANT => node.a[0] as f32,
            OP_GRADIENT_FN => {
                let axis = node.a[0] as u8;
                let tiling = node.a[1] as u8;
                let from = node.a[2] as i32;
                let to = node.a[3] as i32;
                let from_v = node.a[4] as f32;
                let to_v = node.a[5] as f32;
                let coord = match axis {
                    0 => x,
                    1 => y,
                    _ => z,
                };
                let span = to - from;
                let factor = (to_v - from_v) / span as f32;
                match tiling {
                    0 => {
                        let clamped = coord.clamp(from.min(to), from.max(to));
                        from_v + (clamped - from) as f32 * factor
                    }
                    1 => from_v + (coord - from).rem_euclid(span) as f32 * factor,
                    _ => {
                        let rel = coord - from;
                        let tile = rel.div_euclid(span);
                        let local = rel - tile * span;
                        if tile & 1 == 0 {
                            from_v + local as f32 * factor
                        } else {
                            from_v + (span - local) as f32 * factor
                        }
                    }
                }
            }
            OP_UNARY => {
                let op = node.a[0] as u8;
                let x = self.eval_point(node.a[1] as usize, x, y, z);
                match op {
                    0 => x.abs(),
                    1 => x * x,
                    2 => x * x * x,
                    3 => {
                        if x > 0.0 {
                            x
                        } else {
                            x * 0.5
                        }
                    }
                    4 => {
                        if x > 0.0 {
                            x
                        } else {
                            x * 0.25
                        }
                    }
                    5 => {
                        let c = x.clamp(-1.0, 1.0);
                        c / 2.0 - (c * c * c) / 24.0
                    }
                    6 => 1.0 / x,
                    7 => (x as f64).sqrt() as f32,
                    8 => -x,
                    9 => (x as f64).ln() as f32,
                    _ => {
                        if x.is_nan() {
                            f32::NAN
                        } else if x == 0.0 {
                            x
                        } else if x > 0.0 {
                            1.0
                        } else {
                            -1.0
                        }
                    }
                }
            }
            OP_BINARY => {
                let op = node.a[0] as u8;
                let l = self.eval_point(node.a[1] as usize, x, y, z);
                let r = self.eval_point(node.a[2] as usize, x, y, z);
                match op {
                    0 => l + r,
                    1 => l * r,
                    2 => {
                        if l.is_nan() || r.is_nan() {
                            f32::NAN
                        } else if l < r {
                            l
                        } else {
                            r
                        }
                    }
                    3 => {
                        if l.is_nan() || r.is_nan() {
                            f32::NAN
                        } else if l > r {
                            l
                        } else {
                            r
                        }
                    }
                    4 => l - r,
                    _ => l / r,
                }
            }
            OP_CLAMP => {
                let v = self.eval_point(node.a[0] as usize, x, y, z);
                v.clamp(node.a[1] as f32, node.a[2] as f32)
            }
            OP_LERP => {
                let a = self.eval_point(node.a[0] as usize, x, y, z);
                let va = self.eval_point(node.a[1] as usize, x, y, z);
                let vb = self.eval_point(node.a[2] as usize, x, y, z);
                if a == 0.0 {
                    va
                } else if a == 1.0 {
                    vb
                } else {
                    va + a * (vb - va)
                }
            }
            OP_DISTANCE => {
                let dx = node.a[0] as f32 - x as f32;
                let dy = node.a[1] as f32 - y as f32;
                let dz = node.a[2] as f32 - z as f32;
                match node.a[3] as u8 {
                    0 => ((dx * dx + dy * dy + dz * dz) as f64).sqrt() as f32,
                    1 => dx * dx + dy * dy + dz * dz,
                    2 => dx.abs() + dy.abs() + dz.abs(),
                    _ => dx.abs().max(dy.abs()).max(dz.abs()),
                }
            }
            OP_NOISE => {
                let stack = node.a[0] as usize;
                let xz = node.a[1];
                let ys = node.a[2];
                self.noises[stack].get(x as f64 * xz, y as f64 * ys, z as f64 * xz)
                    * node.a[3] as f32
            }
            OP_NOISE_TRANSPOSED => {
                let stack = node.a[0] as usize;
                let xz = node.a[1];
                let amp = node.a[2] as f32;
                self.noises[stack].get(z as f64 * xz, x as f64 * xz, 0.0) * amp
            }
            OP_SHIFT_NOISE => {
                let stack = node.a[0] as usize;
                let sx = self.eval_point(node.a[1] as usize, x, y, z) as f64;
                let sy = self.eval_point(node.a[2] as usize, x, y, z) as f64;
                let sz = self.eval_point(node.a[3] as usize, x, y, z) as f64;
                let xz = node.a[4];
                let ys = node.a[5];
                let amp = node.a[6] as f32;
                self.noises[stack].get(x as f64 * xz + sx, y as f64 * ys + sy, z as f64 * xz + sz)
                    * amp
            }
            OP_RANGE_CHOICE => {
                let v = self.eval_point(node.a[0] as usize, x, y, z) as f64;
                if v >= node.a[1] && v < node.a[2] {
                    self.eval_point(node.a[3] as usize, x, y, z)
                } else {
                    self.eval_point(node.a[4] as usize, x, y, z)
                }
            }
            OP_POW => {
                let base = self.eval_point(node.a[0] as usize, x, y, z) as f64;
                let exp_node = node.a[2] as i64;
                let exp = if exp_node >= 0 {
                    self.eval_point(exp_node as usize, x, y, z) as f64
                } else {
                    node.a[1] as f32 as f64
                };
                (base.powf(exp)) as f32
            }
            OP_ROUND => {
                let mode = node.a[0] as u8;
                let xv = self.eval_point(node.a[1] as usize, x, y, z);
                let m = self.eval_point(node.a[2] as usize, x, y, z);
                if m == 0.0 {
                    xv
                } else {
                    let q = xv / m;
                    let r = match mode {
                        0 => q.floor(),
                        1 => (q + 0.5).floor(),
                        2 => q.ceil(),
                        _ => {
                            if q > 0.0 {
                                q.floor()
                            } else {
                                q.ceil()
                            }
                        }
                    };
                    r * m
                }
            }
            OP_SLICE => {
                let axis = node.a[0] as u8;
                let coord = node.a[1] as i32;
                let input = node.a[2] as usize;
                match axis {
                    0 => self.eval_point(input, coord, y, z),
                    1 => self.eval_point(input, x, coord, z),
                    _ => self.eval_point(input, x, y, coord),
                }
            }
            OP_BLEND_DENSITY => {
                let d = self.eval_point(node.a[0] as usize, x, y, z);
                let a = self.eval_point(node.a[1] as usize, x, y, z).clamp(0.0, 1.0);
                if d < 0.0 {
                    d * (1.0 - a)
                } else {
                    d + a * (1.0 - d)
                }
            }
            OP_END_ISLAND => {
                let seed = node.a[0].to_bits() as i64;
                let simplex = end_island_simplex(seed);
                end_island_value(&simplex, x, z)
            }
            OP_SPLINE => {
                let sp = node.a[0] as usize;
                self.sample_spline_point(sp, x, y, z)
            }
            OP_BLENDED_NOISE => self.blended_value(&node, x as f64, y as f64, z as f64),
            OP_UPSCALE => {
                let input = node.a[0] as usize;
                let mx = node.a[1] as u8;
                let cx = node.a[2] as i32;
                let my = node.a[3] as u8;
                let cy = node.a[4] as i32;
                let mz = node.a[5] as u8;
                let cz = node.a[6] as i32;
                let x_in = x.rem_euclid(cx);
                let y_in = y.rem_euclid(cy);
                let z_in = z.rem_euclid(cz);
                let exact_x = mode_samples(mx).2;
                let exact_y = mode_samples(my).2;
                let exact_z = mode_samples(mz).2;
                if x_in == 0 && exact_x && y_in == 0 && exact_y && z_in == 0 && exact_z {
                    return self.eval_point(input, x, y, z);
                }
                let sbx = mode_samples(mx).0;
                let sby = mode_samples(my).0;
                let sbz = mode_samples(mz).0;
                let sx = sample_len(mx);
                let sy = sample_len(my);
                let sz = sample_len(mz);
                let vol = DensityVolume::with_step(
                    sx,
                    sy,
                    sz,
                    x - x_in - sbx * cx,
                    y - y_in - sby * cy,
                    z - z_in - sbz * cz,
                    cx,
                    cy,
                    cz,
                );
                let cells = self.eval_sub(&vol, input);
                let (cxv, _) = coefficients(mx, x_in as f32 / cx as f32);
                let (cyv, _) = coefficients(my, y_in as f32 / cy as f32);
                let (czv, _) = coefficients(mz, z_in as f32 / cz as f32);
                let mut total = 0.0_f32;
                for ky in 0..sy {
                    if cyv[ky] == 0.0 {
                        continue;
                    }
                    let mut zsum = 0.0_f32;
                    for kz in 0..sz {
                        if czv[kz] == 0.0 {
                            continue;
                        }
                        let mut xsum = 0.0_f32;
                        for kx in 0..sx {
                            if cxv[kx] == 0.0 {
                                continue;
                            }
                            let idx = ky + (kz + kx * sz) * sy;
                            xsum += cxv[kx] * cells[idx];
                        }
                        zsum += czv[kz] * xsum;
                    }
                    total += cyv[ky] * zsum;
                }
                total
            }
            OP_FIND_TOP_SURFACE => {
                let density = node.a[0] as usize;
                let upper_bound = node.a[1] as usize;
                let lower_bound = node.a[2] as i32;
                let cell_height = node.a[3] as i32;
                let ub = self.eval_point(upper_bound, x, y, z);
                let top_y = (ub / cell_height as f32).floor() as i32 * cell_height;
                if top_y <= lower_bound {
                    return lower_bound as f32;
                }
                let mut probe = top_y;
                while probe >= lower_bound {
                    if self.eval_point(density, x, probe, z) > 0.0 {
                        return probe as f32;
                    }
                    probe -= cell_height;
                }
                lower_bound as f32
            }
            OP_SIMPLE => match node.a[0] as u8 {
                0 => 1.0,
                _ => 0.0,
            },
            OP_WEIRD_SCALED => {
                let input = self.eval_point(node.a[0] as usize, x, y, z) as f64;
                let mapped = rarity_map(input, node.a[2] as u8);
                (mapped
                    * self.noises[node.a[1] as usize]
                        .get(x as f64 / mapped, y as f64 / mapped, z as f64 / mapped)
                        .abs() as f64) as f32
            }
            OP_DOMAIN_WARP => {
                let input = node.a[0] as usize;
                let ox = self.eval_point(node.a[1] as usize, x, y, z) as i32;
                let oy = self.eval_point(node.a[2] as usize, x, y, z) as i32;
                let oz = self.eval_point(node.a[3] as usize, x, y, z) as i32;
                self.eval_point(
                    input,
                    x.wrapping_add(ox),
                    y.wrapping_add(oy),
                    z.wrapping_add(oz),
                )
            }
            OP_BEARDIER => beardier_at(x, y, z),
            _ => f32::NAN,
        }
    }

    fn sample_spline_point(&self, idx: usize, x: i32, y: i32, z: i32) -> f32 {
        match &self.splines[idx] {
            SplineNode::Constant(v) => *v,
            SplineNode::Multipoint {
                coordinate,
                locations,
                derivatives,
                values,
            } => {
                let input = self.eval_point(*coordinate, x, y, z);
                if input.is_nan() {
                    return f32::NAN;
                }
                let last = locations.len() - 1;
                if input <= locations[0] {
                    let v = self.sample_spline_point(values[0], x, y, z);
                    let d = derivatives[0];
                    return if d == 0.0 {
                        v
                    } else {
                        v + d * (input - locations[0])
                    };
                }
                if input >= locations[last] {
                    let v = self.sample_spline_point(values[last], x, y, z);
                    let d = derivatives[last];
                    return if d == 0.0 {
                        v
                    } else {
                        v + d * (input - locations[last])
                    };
                }
                let mut i2 = 1usize;
                while i2 < locations.len() - 1 && !(input < locations[i2]) {
                    i2 += 1;
                }
                let i1 = i2 - 1;
                let x1 = locations[i1];
                let x2 = locations[i2];
                let y1 = self.sample_spline_point(values[i1], x, y, z);
                let y2 = self.sample_spline_point(values[i2], x, y, z);
                let dx = x2 - x1;
                let dy = y2 - y1;
                let t = (input - x1) / dx;
                let a = derivatives[i1] * dx - dy;
                let b = -derivatives[i2] * dx + dy;
                let lerp_t = |t: f32, p0: f32, p1: f32| p0 + t * (p1 - p0);
                lerp_t(t, y1, y2) + t * (1.0 - t) * lerp_t(t, a, b)
            }
        }
    }

    fn eval_spline(&self, idx: usize, cell: usize, pool: &[Vec<f32>]) -> f32 {
        match &self.splines[idx] {
            SplineNode::Constant(v) => *v,
            SplineNode::Multipoint {
                coordinate,
                locations,
                derivatives,
                values,
            } => {
                let input = pool[*coordinate][cell];
                if input.is_nan() {
                    return f32::NAN;
                }
                let last = locations.len() - 1;
                if input <= locations[0] {
                    let v = self.eval_spline(values[0], cell, pool);
                    let d = derivatives[0];
                    return if d == 0.0 {
                        v
                    } else {
                        v + d * (input - locations[0])
                    };
                }
                if input >= locations[last] {
                    let v = self.eval_spline(values[last], cell, pool);
                    let d = derivatives[last];
                    return if d == 0.0 {
                        v
                    } else {
                        v + d * (input - locations[last])
                    };
                }
                let mut i2 = 1usize;
                while i2 < locations.len() - 1 && !(input < locations[i2]) {
                    i2 += 1;
                }
                let i1 = i2 - 1;
                let x1 = locations[i1];
                let x2 = locations[i2];
                let y1 = self.eval_spline(values[i1], cell, pool);
                let y2 = self.eval_spline(values[i2], cell, pool);
                let dx = x2 - x1;
                let dy = y2 - y1;
                let t = (input - x1) / dx;
                let a = derivatives[i1] * dx - dy;
                let b = -derivatives[i2] * dx + dy;
                let lerp_t = |t: f32, p0: f32, p1: f32| p0 + t * (p1 - p0);
                lerp_t(t, y1, y2) + t * (1.0 - t) * lerp_t(t, a, b)
            }
        }
    }
}

fn sample_len(mode: u8) -> usize {
    match mode {
        0 => 1,
        1 | 2 => 2,
        _ => 4,
    }
}

fn cell_offset(mode: u8) -> i32 {
    match mode {
        3 | 4 => 1,
        _ => 0,
    }
}

#[inline]
fn unindex(vol: &DensityVolume, idx: usize) -> (usize, usize, usize) {
    let iy = idx % vol.size_y;
    let rest = idx / vol.size_y;
    let iz = rest % vol.size_z;
    let ix = rest / vol.size_z;
    (ix, iy, iz)
}

pub fn end_island_simplex(seed: i64) -> super::v2_noise::SimplexNoise {
    let mut rng = Rng::Legacy(super::rng::LegacyRandomSource::new(seed));
    rng.consume_count(17292);
    super::v2_noise::SimplexNoise::from_rng(&mut rng, true)
}

pub fn end_island_value(
    simplex: &super::v2_noise::SimplexNoise,
    block_x: i32,
    block_z: i32,
) -> f32 {
    let section_x = block_x / 8;
    let section_z = block_z / 8;
    let chunk_x = section_x / 2;
    let chunk_z = section_z / 2;
    let sub_x = section_x % 2;
    let sub_z = section_z % 2;
    let mut doffs = -100.0_f32;
    for xo in -12..=12i32 {
        for zo in -12..=12i32 {
            let total_x = (chunk_x + xo) as i64;
            let total_z = (chunk_z + zo) as i64;
            if total_x * total_x + total_z * total_z <= 4096 {
                continue;
            }
            let noise = simplex.get_2d(total_x as f64, total_z as f64);
            if noise >= -0.9_f32 {
                continue;
            }
            let size =
                (((total_x.abs() as f32) * 3439.0 + (total_z.abs() as f32) * 147.0) % 13.0) + 9.0;
            let xd = (sub_x - xo * 2) as f32;
            let zd = (sub_z - zo * 2) as f32;
            let new_doffs = (100.0 - (xd * xd + zd * zd).sqrt() * size).clamp(-100.0, 80.0);
            if new_doffs > doffs {
                doffs = new_doffs;
            }
        }
    }
    (doffs - 8.0) / 128.0
}

pub fn decode_noise_layer(
    kind: u8,
    freq: f64,
    amp: f32,
    offset_scale: f64,
    fudge: Option<f64>,
    lo: u64,
    hi: u64,
    raw_perms: Option<[u8; 256]>,
    raw_offsets: Option<[f64; 3]>,
) -> Option<super::v2_noise::NoiseLayerV2> {
    let noise = match kind {
        0 | 1 => {
            let mut rng = Rng::from_parts(kind, lo, hi);
            PerlinV2::from_rng(&mut rng, offset_scale, fudge)
        }
        2 => {
            let p = raw_perms?;
            let o = raw_offsets?;
            PerlinV2::raw(p, o[0], o[1], o[2], fudge)
        }
        _ => return None,
    };
    Some(super::v2_noise::NoiseLayerV2 { noise, freq, amp })
}

pub fn blend_stacks(stacks: Vec<NoiseStackV2>) -> Vec<NoiseStackV2> {
    stacks
}

pub fn wrap_public(x: f64) -> f64 {
    wrap(x)
}

pub fn perlin_public_get(p: &PerlinV2, x: f64, y: f64, z: f64) -> f32 {
    p.get(x, y, z)
}

pub fn rng_next_f64(r: &mut Rng) -> f64 {
    r.next_f64()
}

pub fn rng_next_f32(r: &mut Rng) -> f32 {
    r.next_f32()
}

pub fn rng_next_i32_bounded(r: &mut Rng, b: i32) -> i32 {
    r.next_i32_bounded(b)
}

pub fn rng_new(kind: u8, lo: u64, hi: u64) -> Rng {
    Rng::from_parts(kind, lo, hi)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn gradient_node() -> Node {
        Node {
            op: OP_GRADIENT_FN,
            a: [0.0, 0.0, 0.0, 10.0, 0.0, 10.0, 0.0, 0.0],
        }
    }

    fn constant_node(value: f64) -> Node {
        Node {
            op: OP_CONSTANT,
            a: [value, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0],
        }
    }

    #[test]
    fn domain_warp_shifts_input_coordinates() {
        let program = DensityProgramV2 {
            noises: Vec::new(),
            nodes: vec![
                gradient_node(),
                constant_node(3.0),
                constant_node(0.0),
                constant_node(0.0),
                Node {
                    op: OP_DOMAIN_WARP,
                    a: [0.0, 1.0, 2.0, 3.0, 0.0, 0.0, 0.0, 0.0],
                },
            ],
            splines: Vec::new(),
        };
        let vol = DensityVolume::new(4, 1, 2, 0, 0, 0);
        let values = program.eval_sub(&vol, 4);
        for ix in 0..4 {
            let expected = (ix as i32 + 3) as f32;
            for iz in 0..2 {
                assert_eq!(expected, values[vol.index_unchecked(ix, 0, iz)]);
                assert_eq!(expected, program.eval_point(4, ix as i32, 0, iz as i32));
            }
        }
    }

    #[test]
    fn eval_volume_roots_evaluates_disjoint_roots() {
        let program = DensityProgramV2 {
            noises: Vec::new(),
            nodes: vec![constant_node(5.0), constant_node(9.0)],
            splines: Vec::new(),
        };
        let vol = DensityVolume::new(2, 1, 2, 0, 0, 0);
        let mut pool: Vec<Vec<f32>> = Vec::new();
        program.eval_volume_roots(&vol, &[0, 1], &mut pool);
        assert!(pool[0].iter().all(|v| *v == 5.0));
        assert!(pool[1].iter().all(|v| *v == 9.0));
    }

    #[test]
    fn domain_warp_large_offsets_use_scalar_sampling() {
        let program = DensityProgramV2 {
            noises: Vec::new(),
            nodes: vec![
                gradient_node(),
                constant_node(40.0),
                constant_node(0.0),
                constant_node(0.0),
                Node {
                    op: OP_DOMAIN_WARP,
                    a: [0.0, 1.0, 2.0, 3.0, 0.0, 0.0, 0.0, 0.0],
                },
            ],
            splines: Vec::new(),
        };
        let vol = DensityVolume::new(2, 1, 2, 0, 0, 0);
        let values = program.eval_sub(&vol, 4);
        for ix in 0..2 {
            for iz in 0..2 {
                assert_eq!(10.0_f32, values[vol.index_unchecked(ix, 0, iz)]);
            }
        }
    }
}
