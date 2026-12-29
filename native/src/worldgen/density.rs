use super::noise::NoiseStack;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DensityVolume {
    pub size_x: usize,
    pub size_y: usize,
    pub size_z: usize,
    pub min_block_x: i32,
    pub min_block_y: i32,
    pub min_block_z: i32,
    pub step_x: i32,
    pub step_y: i32,
    pub step_z: i32,
}

impl DensityVolume {
    pub fn new(
        size_x: usize,
        size_y: usize,
        size_z: usize,
        min_block_x: i32,
        min_block_y: i32,
        min_block_z: i32,
    ) -> Self {
        Self::with_step(
            size_x,
            size_y,
            size_z,
            min_block_x,
            min_block_y,
            min_block_z,
            1,
            1,
            1,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub fn with_step(
        size_x: usize,
        size_y: usize,
        size_z: usize,
        min_block_x: i32,
        min_block_y: i32,
        min_block_z: i32,
        step_x: i32,
        step_y: i32,
        step_z: i32,
    ) -> Self {
        assert!(size_x > 0 && size_y > 0 && size_z > 0);
        assert!(step_x > 0 && step_y > 0 && step_z > 0);
        Self {
            size_x,
            size_y,
            size_z,
            min_block_x,
            min_block_y,
            min_block_z,
            step_x,
            step_y,
            step_z,
        }
    }

    #[inline]
    pub fn index_unchecked(&self, ix: usize, iy: usize, iz: usize) -> usize {
        iy + (iz + ix * self.size_z) * self.size_y
    }

    #[inline]
    pub fn block_x(&self, ix: usize) -> i32 {
        self.min_block_x + ix as i32 * self.step_x
    }

    #[inline]
    pub fn block_y(&self, iy: usize) -> i32 {
        self.min_block_y + iy as i32 * self.step_y
    }

    #[inline]
    pub fn block_z(&self, iz: usize) -> i32 {
        self.min_block_z + iz as i32 * self.step_z
    }

    #[inline]
    pub fn size(&self) -> usize {
        self.size_x * self.size_y * self.size_z
    }
}

#[derive(Clone, Debug)]
pub struct DensityBuffer {
    pub data: Vec<f32>,
}

impl DensityBuffer {
    pub fn zeroed(len: usize) -> Self {
        Self {
            data: vec![0.0; len],
        }
    }

    #[inline]
    pub fn reset_zero(&mut self, len: usize) {
        self.data.clear();
        self.data.resize(len, 0.0);
    }

    #[inline]
    pub fn fill(&mut self, value: f32) {
        self.data.fill(value);
    }

    #[inline]
    pub fn add_at(&mut self, index: usize, value: f32) {
        self.data[index] += value;
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum UnaryOp {
    Abs,
    Square,
    Cube,
    HalfNegative,
    QuarterNegative,
    Squeeze,
    Invert,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BinaryOp {
    Add,
    Mul,
    Min,
    Max,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RoundMode {
    Floor,
    Ceil,
    Round,
}

#[derive(Clone, Copy, Debug)]
pub struct SplinePoint {
    pub location: f32,
    pub value: f32,
    pub derivative: f32,
}

#[derive(Clone, Copy, Debug)]
pub struct IntervalBranch {
    pub min_inclusive: f32,
    pub max_exclusive: f32,
    pub node: usize,
}

#[derive(Clone, Debug)]
pub enum DensityNode {
    Constant(f32),
    YGradient {
        from_y: i32,
        to_y: i32,
        from_value: f32,
        to_value: f32,
    },
    Noise {
        stack_index: usize,
        xz_scale: f64,
        y_scale: f64,
        amplitude: f32,
    },
    NoiseTransposed {
        stack_index: usize,
        xz_scale: f64,
        amplitude: f32,
    },
    ShiftNoise {
        stack_index: usize,
        shift_x: usize,
        shift_y: usize,
        shift_z: usize,
        xz_scale: f64,
        y_scale: f64,
        amplitude: f32,
    },
    Unary {
        op: UnaryOp,
        input: usize,
    },
    Binary {
        op: BinaryOp,
        left: usize,
        right: usize,
    },
    Clamp {
        input: usize,
        min: f32,
        max: f32,
    },
    Lerp {
        alpha: usize,
        a: usize,
        b: usize,
    },
    RangeChoice {
        input: usize,
        min_inclusive: f32,
        max_exclusive: f32,
        in_range: usize,
        out_of_range: usize,
    },
    Spline {
        coordinate: usize,
        points: Vec<SplinePoint>,
    },
    DomainWarp {
        input: usize,
        warp_x: usize,
        warp_y: usize,
        warp_z: usize,
    },
    Upscale {
        input: usize,
        cell_width: usize,
        cell_height: usize,
    },
    FindTopSurface {
        density: usize,
        upper_bound: i32,
        lower_bound: i32,
        cell_height: i32,
    },
    IntervalSelect {
        input: usize,
        branches: Vec<IntervalBranch>,
        fallback: usize,
    },
    Pow {
        base: usize,
        exponent: f32,
    },
    Round {
        mode: RoundMode,
        input: usize,
    },
    Slice {
        input: usize,
        y_index: usize,
    },
    BlendDensity {
        input: usize,
        alpha: usize,
    },
    EndIsland {
        seed: i64,
    },
    DistanceToPoint {
        x: f32,
        y: f32,
        z: f32,
    },
}

fn eval_cubic_spline(x: f32, points: &[SplinePoint]) -> f32 {
    if points.is_empty() {
        return 0.0;
    }
    if points.len() == 1 || x <= points[0].location {
        let p = points[0];
        return p.value + p.derivative * (x - p.location);
    }
    let last = points[points.len() - 1];
    if x >= last.location {
        return last.value + last.derivative * (x - last.location);
    }
    let mut hi = 1usize;
    while hi < points.len() && points[hi].location < x {
        hi += 1;
    }
    let p0 = points[hi - 1];
    let p1 = points[hi];
    let dx = p1.location - p0.location;
    if dx == 0.0 {
        return p0.value;
    }
    let t = (x - p0.location) / dx;
    let t2 = t * t;
    let t3 = t2 * t;
    let h00 = 2.0 * t3 - 3.0 * t2 + 1.0;
    let h10 = t3 - 2.0 * t2 + t;
    let h01 = -2.0 * t3 + 3.0 * t2;
    let h11 = t3 - t2;
    h00 * p0.value + h10 * dx * p0.derivative + h01 * p1.value + h11 * dx * p1.derivative
}

fn sample_trilinear(buf: &[f32], vol: &DensityVolume, fx: f32, fy: f32, fz: f32) -> f32 {
    let max_x = (vol.size_x - 1) as f32;
    let max_y = (vol.size_y - 1) as f32;
    let max_z = (vol.size_z - 1) as f32;
    let cx = fx.clamp(0.0, max_x);
    let cy = fy.clamp(0.0, max_y);
    let cz = fz.clamp(0.0, max_z);
    let x0 = cx.floor() as usize;
    let y0 = cy.floor() as usize;
    let z0 = cz.floor() as usize;
    let x1 = (x0 + 1).min(vol.size_x - 1);
    let y1 = (y0 + 1).min(vol.size_y - 1);
    let z1 = (z0 + 1).min(vol.size_z - 1);
    let tx = cx - x0 as f32;
    let ty = cy - y0 as f32;
    let tz = cz - z0 as f32;
    let c000 = buf[vol.index_unchecked(x0, y0, z0)];
    let c001 = buf[vol.index_unchecked(x0, y0, z1)];
    let c010 = buf[vol.index_unchecked(x0, y1, z0)];
    let c011 = buf[vol.index_unchecked(x0, y1, z1)];
    let c100 = buf[vol.index_unchecked(x1, y0, z0)];
    let c101 = buf[vol.index_unchecked(x1, y0, z1)];
    let c110 = buf[vol.index_unchecked(x1, y1, z0)];
    let c111 = buf[vol.index_unchecked(x1, y1, z1)];
    let c00 = c000 + ty * (c010 - c000);
    let c01 = c001 + ty * (c011 - c001);
    let c10 = c100 + ty * (c110 - c100);
    let c11 = c101 + ty * (c111 - c101);
    let c0 = c00 + tz * (c01 - c00);
    let c1 = c10 + tz * (c11 - c10);
    c0 + tx * (c1 - c0)
}

fn end_island_height(x: i32, z: i32, seed: i64) -> f32 {
    let chunk_x = x / 2;
    let chunk_z = z / 2;
    let sub_x = x % 2;
    let sub_z = z % 2;
    let mut dist = 100.0 - ((x * x + z * z) as f64).sqrt() * 8.0;
    dist = dist.clamp(-100.0, 80.0);
    for dx in -12..=12 {
        for dz in -12..=12 {
            let ox = chunk_x + dx;
            let oz = chunk_z + dz;
            if ox * ox + oz * oz <= 4096 {
                let mut h = (ox as i64)
                    .wrapping_mul(341873128712)
                    .wrapping_add((oz as i64).wrapping_mul(132897987541))
                    .wrapping_add(seed);
                h ^= h >> 30;
                h = h.wrapping_mul(-4658895280553007687);
                h ^= h >> 27;
                if (h & 3) == 0 && ((h >> 8) & 15) == 0 {
                    let island_scale = ((h >> 16) as u64 % 14 + 9) as f64;
                    let gx = (sub_x - dx * 2) as f64;
                    let gz = (sub_z - dz * 2) as f64;
                    let candidate =
                        (100.0 - (gx * gx + gz * gz).sqrt() * island_scale).clamp(-100.0, 80.0);
                    if candidate > dist {
                        dist = candidate;
                    }
                }
            }
        }
    }
    ((dist - 8.0) / 128.0) as f32
}

#[derive(Clone, Debug, Default)]
pub struct DensityProgram {
    pub noises: Vec<NoiseStack>,
    pub nodes: Vec<DensityNode>,
}

impl DensityProgram {
    pub fn eval_volume(&self, volume: &DensityVolume, root: usize, pool: &mut Vec<DensityBuffer>) {
        let len = volume.size();
        while pool.len() < self.nodes.len() {
            pool.push(DensityBuffer::zeroed(len));
        }
        for i in 0..=root {
            pool[i].reset_zero(len);
            match &self.nodes[i] {
                DensityNode::Constant(v) => pool[i].fill(*v),
                DensityNode::YGradient {
                    from_y,
                    to_y,
                    from_value,
                    to_value,
                } => {
                    let span = (*to_y - *from_y) as f32;
                    let mut idx = 0usize;
                    for _ix in 0..volume.size_x {
                        for _iz in 0..volume.size_z {
                            for iy in 0..volume.size_y {
                                let by = volume.block_y(iy);
                                let val = if by <= *from_y {
                                    *from_value
                                } else if by >= *to_y {
                                    *to_value
                                } else {
                                    let t = (by - *from_y) as f32 / span;
                                    *from_value + t * (*to_value - *from_value)
                                };
                                pool[i].data[idx] = val;
                                idx += 1;
                            }
                        }
                    }
                }
                DensityNode::Noise {
                    stack_index,
                    xz_scale,
                    y_scale,
                    amplitude,
                } => {
                    self.noises[*stack_index].add_to_volume(
                        &mut pool[i],
                        volume,
                        *xz_scale,
                        *y_scale,
                        *amplitude,
                    );
                }
                DensityNode::NoiseTransposed {
                    stack_index,
                    xz_scale,
                    amplitude,
                } => {
                    let noise = &self.noises[*stack_index];
                    let mut idx = 0usize;
                    for ix in 0..volume.size_x {
                        let bx = volume.block_x(ix) as f64;
                        for iz in 0..volume.size_z {
                            let bz = volume.block_z(iz) as f64;
                            let value = noise.get(bz * *xz_scale, bx * *xz_scale, 0.0) * *amplitude;
                            for _iy in 0..volume.size_y {
                                pool[i].data[idx] = value;
                                idx += 1;
                            }
                        }
                    }
                }
                DensityNode::ShiftNoise {
                    stack_index,
                    shift_x,
                    shift_y,
                    shift_z,
                    xz_scale,
                    y_scale,
                    amplitude,
                } => {
                    let noise = &self.noises[*stack_index];
                    let mut idx = 0usize;
                    for ix in 0..volume.size_x {
                        let bx = volume.block_x(ix) as f64;
                        for iz in 0..volume.size_z {
                            let bz = volume.block_z(iz) as f64;
                            for iy in 0..volume.size_y {
                                let by = volume.block_y(iy) as f64;
                                let sx = bx * *xz_scale + pool[*shift_x].data[idx] as f64;
                                let sy = by * *y_scale + pool[*shift_y].data[idx] as f64;
                                let sz = bz * *xz_scale + pool[*shift_z].data[idx] as f64;
                                pool[i].data[idx] = noise.get(sx, sy, sz) * *amplitude;
                                idx += 1;
                            }
                        }
                    }
                }
                DensityNode::Unary { op, input } => {
                    for idx in 0..len {
                        let x = pool[*input].data[idx];
                        pool[i].data[idx] = match op {
                            UnaryOp::Abs => x.abs(),
                            UnaryOp::Square => x * x,
                            UnaryOp::Cube => x * x * x,
                            UnaryOp::HalfNegative => {
                                if x > 0.0 {
                                    x
                                } else {
                                    x * 0.5
                                }
                            }
                            UnaryOp::QuarterNegative => {
                                if x > 0.0 {
                                    x
                                } else {
                                    x * 0.25
                                }
                            }
                            UnaryOp::Squeeze => {
                                let c = x.clamp(-1.0, 1.0);
                                c * 0.5 - c * c * c / 24.0
                            }
                            UnaryOp::Invert => 1.0 / x,
                        };
                    }
                }
                DensityNode::Binary { op, left, right } => {
                    for idx in 0..len {
                        let a = pool[*left].data[idx];
                        let b = pool[*right].data[idx];
                        pool[i].data[idx] = match op {
                            BinaryOp::Add => a + b,
                            BinaryOp::Mul => a * b,
                            BinaryOp::Min => a.min(b),
                            BinaryOp::Max => a.max(b),
                        };
                    }
                }
                DensityNode::Clamp { input, min, max } => {
                    for idx in 0..len {
                        pool[i].data[idx] = pool[*input].data[idx].clamp(*min, *max);
                    }
                }
                DensityNode::Lerp { alpha, a, b } => {
                    for idx in 0..len {
                        let t = pool[*alpha].data[idx];
                        let va = pool[*a].data[idx];
                        let vb = pool[*b].data[idx];
                        pool[i].data[idx] = va + t * (vb - va);
                    }
                }
                DensityNode::RangeChoice {
                    input,
                    min_inclusive,
                    max_exclusive,
                    in_range,
                    out_of_range,
                } => {
                    for idx in 0..len {
                        let v = pool[*input].data[idx];
                        pool[i].data[idx] = if v >= *min_inclusive && v < *max_exclusive {
                            pool[*in_range].data[idx]
                        } else {
                            pool[*out_of_range].data[idx]
                        };
                    }
                }
                DensityNode::Spline { coordinate, points } => {
                    for idx in 0..len {
                        let x = pool[*coordinate].data[idx];
                        pool[i].data[idx] = eval_cubic_spline(x, points);
                    }
                }
                DensityNode::DomainWarp {
                    input,
                    warp_x,
                    warp_y,
                    warp_z,
                } => {
                    let src = pool[*input].data.clone();
                    for ix in 0..volume.size_x {
                        for iz in 0..volume.size_z {
                            for iy in 0..volume.size_y {
                                let idx = volume.index_unchecked(ix, iy, iz);
                                let fx = ix as f32 + pool[*warp_x].data[idx];
                                let fy = iy as f32 + pool[*warp_y].data[idx];
                                let fz = iz as f32 + pool[*warp_z].data[idx];
                                pool[i].data[idx] = sample_trilinear(&src, volume, fx, fy, fz);
                            }
                        }
                    }
                }
                DensityNode::Upscale {
                    input,
                    cell_width,
                    cell_height,
                } => {
                    let cw = (*cell_width).max(1) as f32;
                    let ch = (*cell_height).max(1) as f32;
                    let src = pool[*input].data.clone();
                    for ix in 0..volume.size_x {
                        let fx = (ix as f32 / cw).floor() * cw;
                        let nx = (fx + cw).min((volume.size_x - 1) as f32);
                        let tx = if nx > fx {
                            (ix as f32 - fx) / (nx - fx)
                        } else {
                            0.0
                        };
                        let x0 = fx as usize;
                        let x1 = nx as usize;
                        for iz in 0..volume.size_z {
                            let fz = (iz as f32 / cw).floor() * cw;
                            let nz = (fz + cw).min((volume.size_z - 1) as f32);
                            let tz = if nz > fz {
                                (iz as f32 - fz) / (nz - fz)
                            } else {
                                0.0
                            };
                            let z0 = fz as usize;
                            let z1 = nz as usize;
                            for iy in 0..volume.size_y {
                                let fy = (iy as f32 / ch).floor() * ch;
                                let ny = (fy + ch).min((volume.size_y - 1) as f32);
                                let ty = if ny > fy {
                                    (iy as f32 - fy) / (ny - fy)
                                } else {
                                    0.0
                                };
                                let y0 = fy as usize;
                                let y1 = ny as usize;
                                let c000 = src[volume.index_unchecked(x0, y0, z0)];
                                let c001 = src[volume.index_unchecked(x0, y0, z1)];
                                let c010 = src[volume.index_unchecked(x0, y1, z0)];
                                let c011 = src[volume.index_unchecked(x0, y1, z1)];
                                let c100 = src[volume.index_unchecked(x1, y0, z0)];
                                let c101 = src[volume.index_unchecked(x1, y0, z1)];
                                let c110 = src[volume.index_unchecked(x1, y1, z0)];
                                let c111 = src[volume.index_unchecked(x1, y1, z1)];
                                let c00 = c000 + ty * (c010 - c000);
                                let c01 = c001 + ty * (c011 - c001);
                                let c10 = c100 + ty * (c110 - c100);
                                let c11 = c101 + ty * (c111 - c101);
                                let c0 = c00 + tz * (c01 - c00);
                                let c1 = c10 + tz * (c11 - c10);
                                let idx = volume.index_unchecked(ix, iy, iz);
                                pool[i].data[idx] = c0 + tx * (c1 - c0);
                            }
                        }
                    }
                }
                DensityNode::FindTopSurface {
                    density,
                    upper_bound,
                    lower_bound,
                    cell_height,
                } => {
                    let step = (*cell_height).max(1);
                    for ix in 0..volume.size_x {
                        for iz in 0..volume.size_z {
                            let mut found = *lower_bound as f32;
                            for iy in (0..volume.size_y).rev() {
                                let by = volume.block_y(iy);
                                if by > *upper_bound || by < *lower_bound {
                                    continue;
                                }
                                if (by - *lower_bound) % step != 0 {
                                    continue;
                                }
                                if pool[*density].data[volume.index_unchecked(ix, iy, iz)] > 0.0 {
                                    found = by as f32;
                                    break;
                                }
                            }
                            for iy in 0..volume.size_y {
                                let idx = volume.index_unchecked(ix, iy, iz);
                                pool[i].data[idx] = found;
                            }
                        }
                    }
                }
                DensityNode::IntervalSelect {
                    input,
                    branches,
                    fallback,
                } => {
                    for idx in 0..len {
                        let v = pool[*input].data[idx];
                        let mut target = *fallback;
                        for b in branches {
                            if v >= b.min_inclusive && v < b.max_exclusive {
                                target = b.node;
                                break;
                            }
                        }
                        pool[i].data[idx] = pool[target].data[idx];
                    }
                }
                DensityNode::Pow { base, exponent } => {
                    for idx in 0..len {
                        pool[i].data[idx] = pool[*base].data[idx].powf(*exponent);
                    }
                }
                DensityNode::Round { mode, input } => {
                    for idx in 0..len {
                        let x = pool[*input].data[idx];
                        pool[i].data[idx] = match mode {
                            RoundMode::Floor => x.floor(),
                            RoundMode::Ceil => x.ceil(),
                            RoundMode::Round => x.round(),
                        };
                    }
                }
                DensityNode::Slice { input, y_index } => {
                    let y = (*y_index).min(volume.size_y - 1);
                    for ix in 0..volume.size_x {
                        for iz in 0..volume.size_z {
                            let val = pool[*input].data[volume.index_unchecked(ix, y, iz)];
                            for iy in 0..volume.size_y {
                                pool[i].data[volume.index_unchecked(ix, iy, iz)] = val;
                            }
                        }
                    }
                }
                DensityNode::BlendDensity { input, alpha } => {
                    for idx in 0..len {
                        let d = pool[*input].data[idx];
                        let a = pool[*alpha].data[idx].clamp(0.0, 1.0);
                        pool[i].data[idx] = if d < 0.0 {
                            d * (1.0 - a)
                        } else {
                            d + a * (1.0 - d)
                        };
                    }
                }
                DensityNode::EndIsland { seed } => {
                    for ix in 0..volume.size_x {
                        let bx = volume.block_x(ix);
                        for iz in 0..volume.size_z {
                            let bz = volume.block_z(iz);
                            let h = end_island_height(bx, bz, *seed);
                            for iy in 0..volume.size_y {
                                pool[i].data[volume.index_unchecked(ix, iy, iz)] = h;
                            }
                        }
                    }
                }
                DensityNode::DistanceToPoint { x, y, z } => {
                    for ix in 0..volume.size_x {
                        let dx = volume.block_x(ix) as f32 - *x;
                        for iz in 0..volume.size_z {
                            let dz = volume.block_z(iz) as f32 - *z;
                            for iy in 0..volume.size_y {
                                let dy = volume.block_y(iy) as f32 - *y;
                                pool[i].data[volume.index_unchecked(ix, iy, iz)] =
                                    (dx * dx + dy * dy + dz * dz).sqrt();
                            }
                        }
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn volume_indexing_is_y_contiguous() {
        let vol = DensityVolume::new(16, 384, 16, 0, -64, 0);
        let a = vol.index_unchecked(2, 10, 3);
        let b = vol.index_unchecked(2, 11, 3);
        assert_eq!(b - a, 1);
    }

    #[test]
    fn program_evaluates_gradient_and_clamp() {
        let vol = DensityVolume::new(1, 5, 1, 0, 0, 0);
        let program = DensityProgram {
            noises: Vec::new(),
            nodes: vec![
                DensityNode::YGradient {
                    from_y: 0,
                    to_y: 4,
                    from_value: -1.0,
                    to_value: 1.0,
                },
                DensityNode::Clamp {
                    input: 0,
                    min: -0.25,
                    max: 0.75,
                },
            ],
        };
        let mut pool = Vec::new();
        program.eval_volume(&vol, 1, &mut pool);
        assert_eq!(pool[1].data, vec![-0.25, -0.25, 0.0, 0.5, 0.75]);
    }

    #[test]
    fn program_evaluates_range_choice_and_binary_add() {
        let vol = DensityVolume::new(1, 1, 1, 0, 0, 0);
        let program = DensityProgram {
            noises: Vec::new(),
            nodes: vec![
                DensityNode::Constant(2.0),
                DensityNode::Constant(3.0),
                DensityNode::Binary {
                    op: BinaryOp::Add,
                    left: 0,
                    right: 1,
                },
                DensityNode::RangeChoice {
                    input: 2,
                    min_inclusive: 4.0,
                    max_exclusive: 6.0,
                    in_range: 1,
                    out_of_range: 0,
                },
            ],
        };
        let mut pool = Vec::new();
        program.eval_volume(&vol, 3, &mut pool);
        assert_eq!(pool[3].data[0], 3.0);
    }

    #[test]
    fn spline_interpolates_cubic_hermite() {
        let vol = DensityVolume::new(1, 1, 1, 0, 0, 0);
        let program = DensityProgram {
            noises: Vec::new(),
            nodes: vec![
                DensityNode::Constant(0.5),
                DensityNode::Spline {
                    coordinate: 0,
                    points: vec![
                        SplinePoint {
                            location: 0.0,
                            value: 0.0,
                            derivative: 0.0,
                        },
                        SplinePoint {
                            location: 1.0,
                            value: 10.0,
                            derivative: 0.0,
                        },
                    ],
                },
            ],
        };
        let mut pool = Vec::new();
        program.eval_volume(&vol, 1, &mut pool);
        assert!((pool[1].data[0] - 5.0).abs() < 1e-5);
    }

    #[test]
    fn distance_round_pow_and_interval_select_work() {
        let vol = DensityVolume::new(1, 1, 1, 3, 4, 0);
        let program = DensityProgram {
            noises: Vec::new(),
            nodes: vec![
                DensityNode::DistanceToPoint {
                    x: 0.0,
                    y: 0.0,
                    z: 0.0,
                },
                DensityNode::Pow {
                    base: 0,
                    exponent: 2.0,
                },
                DensityNode::Round {
                    mode: RoundMode::Round,
                    input: 1,
                },
                DensityNode::Constant(99.0),
                DensityNode::Constant(-1.0),
                DensityNode::IntervalSelect {
                    input: 2,
                    branches: vec![IntervalBranch {
                        min_inclusive: 20.0,
                        max_exclusive: 30.0,
                        node: 3,
                    }],
                    fallback: 4,
                },
            ],
        };
        let mut pool = Vec::new();
        program.eval_volume(&vol, 5, &mut pool);
        assert!((pool[0].data[0] - 5.0).abs() < 1e-5);
        assert!((pool[2].data[0] - 25.0).abs() < 1e-5);
        assert_eq!(pool[5].data[0], 99.0);
    }

    #[test]
    fn slice_and_find_top_surface_work() {
        let vol = DensityVolume::new(1, 4, 1, 0, 0, 0);
        let program = DensityProgram {
            noises: Vec::new(),
            nodes: vec![
                DensityNode::YGradient {
                    from_y: 0,
                    to_y: 3,
                    from_value: 2.0,
                    to_value: -2.0,
                },
                DensityNode::Slice {
                    input: 0,
                    y_index: 2,
                },
                DensityNode::FindTopSurface {
                    density: 0,
                    upper_bound: 3,
                    lower_bound: 0,
                    cell_height: 1,
                },
            ],
        };
        let mut pool = Vec::new();
        program.eval_volume(&vol, 2, &mut pool);
        let expected_slice = pool[0].data[2];
        assert!(pool[1]
            .data
            .iter()
            .all(|v| (*v - expected_slice).abs() < 1e-5));
        assert!(pool[2].data.iter().all(|v| (*v - 1.0).abs() < 1e-5));
    }
}
