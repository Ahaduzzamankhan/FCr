use super::rng::{mth_get_seed, LegacyRandomSource, RandomSource, XoroshiroRandomSource};

const WRAP_PERIOD: f64 = 33_554_432.0;
const HALF_ROUND_OFF: f64 = f64::from_bits(16_777_216.0_f64.to_bits() - 1);

const GRAD_X: [i32; 16] = [1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0, 1, 0, -1, 0];
const GRAD_Y: [i32; 16] = [1, 1, -1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1];
const GRAD_Z: [i32; 16] = [0, 0, 0, 0, 1, 1, -1, -1, 1, 1, -1, -1, 0, 1, 0, -1];
const GRAD_XF: [f32; 16] = [
    1.0, -1.0, 1.0, -1.0, 1.0, -1.0, 1.0, -1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, -1.0, 0.0,
];
const GRAD_YF: [f32; 16] = [
    1.0, 1.0, -1.0, -1.0, 0.0, 0.0, 0.0, 0.0, 1.0, -1.0, 1.0, -1.0, 1.0, -1.0, 1.0, -1.0,
];
const GRAD_ZF: [f32; 16] = [
    0.0, 0.0, 0.0, 0.0, 1.0, 1.0, -1.0, -1.0, 1.0, 1.0, -1.0, -1.0, 0.0, 1.0, 0.0, -1.0,
];

#[inline]
pub fn wrap(x: f64) -> f64 {
    if x >= -HALF_ROUND_OFF && x < HALF_ROUND_OFF {
        x
    } else {
        x - (x / WRAP_PERIOD + 0.5).floor() * WRAP_PERIOD
    }
}

#[inline]
pub fn smoothstep(t: f32) -> f32 {
    t * t * t * (t * (t * 6.0 - 15.0) + 10.0)
}

#[inline]
pub fn lerp(delta: f32, start: f32, end: f32) -> f32 {
    start + delta * (end - start)
}

#[inline]
pub fn lerp2(dx: f32, dy: f32, x0y0: f32, x1y0: f32, x0y1: f32, x1y1: f32) -> f32 {
    lerp(dy, lerp(dx, x0y0, x1y0), lerp(dx, x0y1, x1y1))
}

#[inline]
#[allow(clippy::too_many_arguments)]
pub fn lerp3(
    dx: f32,
    dy: f32,
    dz: f32,
    v000: f32,
    v100: f32,
    v010: f32,
    v110: f32,
    v001: f32,
    v101: f32,
    v011: f32,
    v111: f32,
) -> f32 {
    lerp(
        dz,
        lerp2(dx, dy, v000, v100, v010, v110),
        lerp2(dx, dy, v001, v101, v011, v111),
    )
}

pub enum Rng {
    Xoro(XoroshiroRandomSource),
    Legacy(LegacyRandomSource),
}

impl Rng {
    pub fn from_parts(kind: u8, lo: u64, hi: u64) -> Self {
        if kind == 1 {
            Rng::Legacy(LegacyRandomSource::from_state(lo))
        } else {
            Rng::Xoro(XoroshiroRandomSource::from_parts(lo, hi))
        }
    }

    #[inline]
    pub fn next_f64(&mut self) -> f64 {
        match self {
            Rng::Xoro(r) => r.next_f64(),
            Rng::Legacy(r) => r.next_f64(),
        }
    }

    #[inline]
    pub fn next_f32(&mut self) -> f32 {
        match self {
            Rng::Xoro(r) => r.next_f32(),
            Rng::Legacy(r) => r.next_f32(),
        }
    }

    #[inline]
    pub fn next_i32_bounded(&mut self, bound: i32) -> i32 {
        match self {
            Rng::Xoro(r) => r.next_i32_bounded(bound),
            Rng::Legacy(r) => r.next_i32_bounded(bound),
        }
    }

    #[inline]
    pub fn next_i64(&mut self) -> i64 {
        match self {
            Rng::Xoro(r) => r.next_i64(),
            Rng::Legacy(r) => r.next_i64(),
        }
    }

    pub fn consume_count(&mut self, n: usize) {
        match self {
            Rng::Xoro(r) => {
                for _ in 0..n {
                    r.next_i32();
                }
            }
            Rng::Legacy(r) => {
                for _ in 0..n {
                    r.next_bits(32);
                }
            }
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub enum PosFactory {
    Xoro { lo: u64, hi: u64 },
    Legacy { seed: u64 },
}

impl PosFactory {
    pub fn at(&self, x: i32, y: i32, z: i32) -> Rng {
        let pos = mth_get_seed(x, y, z);
        match *self {
            PosFactory::Xoro { lo, hi } => {
                Rng::Xoro(XoroshiroRandomSource::from_parts((pos as u64) ^ lo, hi))
            }
            PosFactory::Legacy { seed } => {
                Rng::Legacy(LegacyRandomSource::new(pos ^ (seed as i64)))
            }
        }
    }
}

#[derive(Clone, Debug)]
pub struct PerlinV2 {
    pub perms: [u8; 256],
    pub ox: f64,
    pub oy: f64,
    pub oz: f64,
    pub fudge: Option<f64>,
}

impl PerlinV2 {
    pub fn from_rng(rng: &mut Rng, offset_scale: f64, fudge: Option<f64>) -> Self {
        let ox = rng.next_f64() * offset_scale;
        let oy = rng.next_f64() * offset_scale;
        let oz = rng.next_f64() * offset_scale;
        let mut perms = [0u8; 256];
        for (i, p) in perms.iter_mut().enumerate() {
            *p = i as u8;
        }
        for i in 0..256 {
            let offset = rng.next_i32_bounded((256 - i) as i32) as usize;
            perms.swap(i, i + offset);
        }
        Self {
            perms,
            ox,
            oy,
            oz,
            fudge,
        }
    }

    pub fn raw(perms: [u8; 256], ox: f64, oy: f64, oz: f64, fudge: Option<f64>) -> Self {
        Self {
            perms,
            ox,
            oy,
            oz,
            fudge,
        }
    }

    #[inline]
    fn permute(&self, x: i32) -> i32 {
        self.perms[(x & 0xFF) as usize] as i32
    }

    #[inline]
    fn grad_dot(&self, hash: i32, x: f32, y: f32, z: f32) -> f32 {
        let i = (hash & 0xF) as usize;
        GRAD_X[i] as f32 * x + GRAD_Y[i] as f32 * y + GRAD_Z[i] as f32 * z
    }

    #[inline]
    fn fudge_rel(&self, original_y: f64, relative_y: f64) -> f64 {
        match self.fudge {
            None => relative_y,
            Some(scale) => {
                let limit = if original_y >= 0.0 && original_y < relative_y {
                    original_y
                } else {
                    relative_y
                };
                let f = (limit / scale + 1.0e-7_f64).floor() * scale;
                relative_y - f
            }
        }
    }

    pub fn get_with_y(
        &self,
        x_in: f64,
        y_in: f64,
        z_in: f64,
        y_offset: f64,
        y_scale: f64,
    ) -> f32 {
        let x = wrap(x_in) + self.ox;
        let y = wrap(y_in) + self.oy;
        let z = wrap(z_in) + self.oz;
        let fx = x.floor() as i32;
        let fy = y.floor() as i32;
        let fz = z.floor() as i32;
        let rx = (x - fx as f64) as f32;
        let rz = (z - fz as f64) as f32;
        let h = y - fy as f64;
        let m = if y_offset == 0.0 {
            0.0
        } else {
            let o = if y_scale >= 0.0 && y_offset < h {
                y_offset
            } else {
                h
            };
            (o / y_offset + 1.0e-7).floor() * y_offset
        };
        let ry = (h - m) as f32;
        let x0 = self.permute(fx);
        let x1 = self.permute(fx + 1);
        let xy00 = self.permute(x0 + fy);
        let xy01 = self.permute(x0 + fy + 1);
        let xy10 = self.permute(x1 + fy);
        let xy11 = self.permute(x1 + fy + 1);
        let d000 = self.grad_dot(self.permute(xy00 + fz), rx, ry, rz);
        let d100 = self.grad_dot(self.permute(xy10 + fz), rx - 1.0, ry, rz);
        let d010 = self.grad_dot(self.permute(xy01 + fz), rx, ry - 1.0, rz);
        let d110 = self.grad_dot(self.permute(xy11 + fz), rx - 1.0, ry - 1.0, rz);
        let d001 = self.grad_dot(self.permute(xy00 + fz + 1), rx, ry, rz - 1.0);
        let d101 = self.grad_dot(self.permute(xy10 + fz + 1), rx - 1.0, ry, rz - 1.0);
        let d011 = self.grad_dot(self.permute(xy01 + fz + 1), rx, ry - 1.0, rz - 1.0);
        let d111 = self.grad_dot(self.permute(xy11 + fz + 1), rx - 1.0, ry - 1.0, rz - 1.0);
        lerp3(
            smoothstep(rx),
            smoothstep(h as f32),
            smoothstep(rz),
            d000,
            d100,
            d010,
            d110,
            d001,
            d101,
            d011,
            d111,
        )
    }

    pub fn get(&self, x_in: f64, y_in: f64, z_in: f64) -> f32 {
        let x = wrap(x_in) + self.ox;
        let y = wrap(y_in) + self.oy;
        let z = wrap(z_in) + self.oz;
        let fx = x.floor() as i32;
        let fy = y.floor() as i32;
        let fz = z.floor() as i32;
        let rx = (x - fx as f64) as f32;
        let rz = (z - fz as f64) as f32;
        let relative_y_d = y - fy as f64;
        let ry_orig = relative_y_d as f32;
        let ry = self.fudge_rel(y_in, relative_y_d) as f32;
        let x0 = self.permute(fx);
        let x1 = self.permute(fx + 1);
        let xy00 = self.permute(x0 + fy);
        let xy01 = self.permute(x0 + fy + 1);
        let xy10 = self.permute(x1 + fy);
        let xy11 = self.permute(x1 + fy + 1);
        let d000 = self.grad_dot(self.permute(xy00 + fz), rx, ry, rz);
        let d100 = self.grad_dot(self.permute(xy10 + fz), rx - 1.0, ry, rz);
        let d010 = self.grad_dot(self.permute(xy01 + fz), rx, ry - 1.0, rz);
        let d110 = self.grad_dot(self.permute(xy11 + fz), rx - 1.0, ry - 1.0, rz);
        let d001 = self.grad_dot(self.permute(xy00 + fz + 1), rx, ry, rz - 1.0);
        let d101 = self.grad_dot(self.permute(xy10 + fz + 1), rx - 1.0, ry, rz - 1.0);
        let d011 = self.grad_dot(self.permute(xy01 + fz + 1), rx, ry - 1.0, rz - 1.0);
        let d111 = self.grad_dot(self.permute(xy11 + fz + 1), rx - 1.0, ry - 1.0, rz - 1.0);
        lerp3(
            smoothstep(rx),
            smoothstep(ry_orig),
            smoothstep(rz),
            d000,
            d100,
            d010,
            d110,
            d001,
            d101,
            d011,
            d111,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub fn add_to_volume(
        &self,
        out: &mut [f32],
        size_x: usize,
        size_y: usize,
        size_z: usize,
        min_x: i32,
        min_y: i32,
        min_z: i32,
        step_x: i32,
        step_y: i32,
        step_z: i32,
        xz_scale: f64,
        y_scale: f64,
        amplitude: f32,
    ) {
        self.add_to_volume_masked(
            out, size_x, size_y, size_z, min_x, min_y, min_z, step_x, step_y, step_z, xz_scale,
            y_scale, amplitude, None,
        );
    }

    #[allow(clippy::too_many_arguments)]
    pub fn add_to_volume_masked(
        &self,
        out: &mut [f32],
        size_x: usize,
        size_y: usize,
        size_z: usize,
        min_x: i32,
        min_y: i32,
        min_z: i32,
        step_x: i32,
        step_y: i32,
        step_z: i32,
        xz_scale: f64,
        y_scale: f64,
        amplitude: f32,
        skip_mask: Option<&[bool]>,
    ) {
        if skip_mask.is_some() {
            self.add_volume_impl::<true>(
                out, size_x, size_y, size_z, min_x, min_y, min_z, step_x, step_y, step_z, xz_scale,
                y_scale, amplitude, skip_mask,
            );
        } else {
            self.add_volume_impl::<false>(
                out, size_x, size_y, size_z, min_x, min_y, min_z, step_x, step_y, step_z, xz_scale,
                y_scale, amplitude, None,
            );
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn add_volume_impl<const MASKED: bool>(
        &self,
        out: &mut [f32],
        size_x: usize,
        size_y: usize,
        size_z: usize,
        min_x: i32,
        min_y: i32,
        min_z: i32,
        step_x: i32,
        step_y: i32,
        step_z: i32,
        xz_scale: f64,
        y_scale: f64,
        amplitude: f32,
        skip_mask: Option<&[bool]>,
    ) {
        let mask = skip_mask;
        let mut y_floor_pre = Vec::with_capacity(size_y);
        let mut y_ry_pre = Vec::with_capacity(size_y);
        let mut y_smooth_pre = Vec::with_capacity(size_y);
        for iy in 0..size_y {
            let original_y = (min_y + iy as i32 * step_y) as f64 * y_scale;
            let y = wrap(original_y) + self.oy;
            let floor_y = y.floor() as i32;
            let relative_y_d = y - floor_y as f64;
            y_floor_pre.push(floor_y);
            y_ry_pre.push(self.fudge_rel(original_y, relative_y_d) as f32);
            y_smooth_pre.push(smoothstep(relative_y_d as f32));
        }
        let mut d000xz = 0.0_f32;
        let mut d100xz = 0.0_f32;
        let mut d010xz = 0.0_f32;
        let mut d110xz = 0.0_f32;
        let mut d001xz = 0.0_f32;
        let mut d101xz = 0.0_f32;
        let mut d011xz = 0.0_f32;
        let mut d111xz = 0.0_f32;
        let mut g000y = 0.0_f32;
        let mut g100y = 0.0_f32;
        let mut g010y = 0.0_f32;
        let mut g110y = 0.0_f32;
        let mut g001y = 0.0_f32;
        let mut g101y = 0.0_f32;
        let mut g011y = 0.0_f32;
        let mut g111y = 0.0_f32;
        let mut index = 0usize;
        for ix in 0..size_x {
            let bx = (min_x + ix as i32 * step_x) as f64 * xz_scale;
            let x = wrap(bx) + self.ox;
            let floor_x = x.floor() as i32;
            let rx = (x - floor_x as f64) as f32;
            let x0 = self.permute(floor_x);
            let x1 = self.permute(floor_x + 1);
            let alpha_x = smoothstep(rx);
            for iz in 0..size_z {
                let bz = (min_z + iz as i32 * step_z) as f64 * xz_scale;
                let z = wrap(bz) + self.oz;
                let floor_z = z.floor() as i32;
                let rz = (z - floor_z as f64) as f32;
                let alpha_z = smoothstep(rz);
                let mut last_floor_y = i32::MIN;
                for iy in 0..size_y {
                    if MASKED && mask.map_or(false, |m| m.get(index).copied().unwrap_or(false)) {
                        index += 1;
                        continue;
                    }
                    let floor_y = y_floor_pre[iy];
                    let ry = y_ry_pre[iy];
                    if last_floor_y != floor_y {
                        let xy00 = self.permute(x0 + floor_y);
                        let xy01 = self.permute(x0 + floor_y + 1);
                        let xy10 = self.permute(x1 + floor_y);
                        let xy11 = self.permute(x1 + floor_y + 1);
                        let set = |hash: i32| -> (f32, f32) {
                            let gi = (hash & 0xF) as usize;
                            (GRAD_XF[gi] * rx + GRAD_ZF[gi] * rz, GRAD_YF[gi])
                        };
                        let (v, yv) = set(self.permute(xy00 + floor_z));
                        d000xz = v;
                        g000y = yv;
                        let (v, yv) = set(self.permute(xy10 + floor_z));
                        d100xz = v;
                        g100y = yv;
                        let (v, yv) = set(self.permute(xy01 + floor_z));
                        d010xz = v;
                        g010y = yv;
                        let (v, yv) = set(self.permute(xy11 + floor_z));
                        d110xz = v;
                        g110y = yv;
                        let (v, yv) = set(self.permute(xy00 + floor_z + 1));
                        d001xz = v;
                        g001y = yv;
                        let (v, yv) = set(self.permute(xy10 + floor_z + 1));
                        d101xz = v;
                        g101y = yv;
                        let (v, yv) = set(self.permute(xy01 + floor_z + 1));
                        d011xz = v;
                        g011y = yv;
                        let (v, yv) = set(self.permute(xy11 + floor_z + 1));
                        d111xz = v;
                        g111y = yv;
                        last_floor_y = floor_y;
                    }
                    let val = lerp3(
                        alpha_x,
                        y_smooth_pre[iy],
                        alpha_z,
                        d000xz + g000y * ry,
                        d100xz + g100y * ry,
                        d010xz + g010y * (ry - 1.0),
                        d110xz + g110y * (ry - 1.0),
                        d001xz + g001y * ry,
                        d101xz + g101y * ry,
                        d011xz + g011y * (ry - 1.0),
                        d111xz + g111y * (ry - 1.0),
                    );
                    out[index] += amplitude * val;
                    index += 1;
                }
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn add_blended_to_volume(
        &self,
        out: &mut [f32],
        size_x: usize,
        size_y: usize,
        size_z: usize,
        min_x: i32,
        min_y: i32,
        min_z: i32,
        step_x: i32,
        step_y: i32,
        step_z: i32,
        xz_scale: f64,
        y_scale: f64,
        y_offset: f64,
        y_scale_coord: f64,
        amplitude: f32,
        skip_mask: Option<&[bool]>,
    ) {
        let mut d000xz = 0.0_f32;
        let mut d100xz = 0.0_f32;
        let mut d010xz = 0.0_f32;
        let mut d110xz = 0.0_f32;
        let mut d001xz = 0.0_f32;
        let mut d101xz = 0.0_f32;
        let mut d011xz = 0.0_f32;
        let mut d111xz = 0.0_f32;
        let mut g000y = 0.0_f32;
        let mut g100y = 0.0_f32;
        let mut g010y = 0.0_f32;
        let mut g110y = 0.0_f32;
        let mut g001y = 0.0_f32;
        let mut g101y = 0.0_f32;
        let mut g011y = 0.0_f32;
        let mut g111y = 0.0_f32;
        let mut y_floor = Vec::with_capacity(size_y);
        let mut y_ry = Vec::with_capacity(size_y);
        let mut y_smooth = Vec::with_capacity(size_y);
        for iy in 0..size_y {
            let original_y = (min_y + iy as i32 * step_y) as f64 * y_scale;
            let y = wrap(original_y) + self.oy;
            let floor_y = y.floor() as i32;
            let h = y - floor_y as f64;
            let ry = if y_offset == 0.0 {
                h
            } else {
                let o = if y_scale_coord >= 0.0 && y_offset < h {
                    y_offset
                } else {
                    h
                };
                let m = (o / y_offset + 1.0e-7).floor() * y_offset;
                h - m
            } as f32;
            y_floor.push(floor_y);
            y_ry.push(ry);
            y_smooth.push(smoothstep(h as f32));
        }
        let mut index = 0usize;
        for ix in 0..size_x {
            let bx = (min_x + ix as i32 * step_x) as f64 * xz_scale;
            let x = wrap(bx) + self.ox;
            let floor_x = x.floor() as i32;
            let rx = (x - floor_x as f64) as f32;
            let x0 = self.permute(floor_x);
            let x1 = self.permute(floor_x + 1);
            let alpha_x = smoothstep(rx);
            for iz in 0..size_z {
                let bz = (min_z + iz as i32 * step_z) as f64 * xz_scale;
                let z = wrap(bz) + self.oz;
                let floor_z = z.floor() as i32;
                let rz = (z - floor_z as f64) as f32;
                let alpha_z = smoothstep(rz);
                let mut last_floor_y = i32::MIN;
                for iy in 0..size_y {
                    if skip_mask.is_some_and(|m| m.get(index).copied().unwrap_or(false)) {
                        index += 1;
                        continue;
                    }
                    let floor_y = y_floor[iy];
                    let ry = y_ry[iy];
                    if last_floor_y != floor_y {
                        let xy00 = self.permute(x0 + floor_y);
                        let xy01 = self.permute(x0 + floor_y + 1);
                        let xy10 = self.permute(x1 + floor_y);
                        let xy11 = self.permute(x1 + floor_y + 1);
                        let set = |hash: i32| -> (f32, f32) {
                            let gi = (hash & 0xF) as usize;
                            (GRAD_XF[gi] * rx + GRAD_ZF[gi] * rz, GRAD_YF[gi])
                        };
                        let (v, yv) = set(self.permute(xy00 + floor_z));
                        d000xz = v;
                        g000y = yv;
                        let (v, yv) = set(self.permute(xy10 + floor_z));
                        d100xz = v;
                        g100y = yv;
                        let (v, yv) = set(self.permute(xy01 + floor_z));
                        d010xz = v;
                        g010y = yv;
                        let (v, yv) = set(self.permute(xy11 + floor_z));
                        d110xz = v;
                        g110y = yv;
                        let (v, yv) = set(self.permute(xy00 + floor_z + 1));
                        d001xz = v;
                        g001y = yv;
                        let (v, yv) = set(self.permute(xy10 + floor_z + 1));
                        d101xz = v;
                        g101y = yv;
                        let (v, yv) = set(self.permute(xy01 + floor_z + 1));
                        d011xz = v;
                        g011y = yv;
                        let (v, yv) = set(self.permute(xy11 + floor_z + 1));
                        d111xz = v;
                        g111y = yv;
                        last_floor_y = floor_y;
                    }
                    let val = lerp3(
                        alpha_x,
                        y_smooth[iy],
                        alpha_z,
                        d000xz + g000y * ry,
                        d100xz + g100y * ry,
                        d010xz + g010y * (ry - 1.0),
                        d110xz + g110y * (ry - 1.0),
                        d001xz + g001y * ry,
                        d101xz + g101y * ry,
                        d011xz + g011y * (ry - 1.0),
                        d111xz + g111y * (ry - 1.0),
                    );
                    out[index] += amplitude * val;
                    index += 1;
                }
            }
        }
    }
}

#[derive(Clone, Debug)]
pub struct NoiseLayerV2 {
    pub noise: PerlinV2,
    pub freq: f64,
    pub amp: f32,
}

#[derive(Clone, Debug, Default)]
pub struct NoiseStackV2 {
    pub layers: Vec<NoiseLayerV2>,
}

impl NoiseStackV2 {
    pub fn prune_insignificant(&mut self) {
        if self.layers.len() <= 1 {
            return;
        }
        let bounds: Vec<f64> = self
            .layers
            .iter()
            .map(|l| l.amp.abs() as f64 * if l.noise.fudge.is_some() { 4.0 } else { 2.0 })
            .collect();
        let total: f64 = bounds.iter().sum();
        if total <= 0.0 {
            return;
        }
        let threshold = (total * 0.005).max(1.0e-4);
        let strongest = bounds
            .iter()
            .enumerate()
            .max_by(|a, b| a.1.partial_cmp(b.1).unwrap_or(std::cmp::Ordering::Equal))
            .map(|(index, _)| index)
            .unwrap_or(0);
        let old = std::mem::take(&mut self.layers);
        self.layers = old
            .into_iter()
            .enumerate()
            .filter(|(index, _)| *index == strongest || bounds[*index] >= threshold)
            .map(|(_, layer)| layer)
            .collect();
    }

    pub fn get(&self, x: f64, y: f64, z: f64) -> f32 {
        let mut v = 0.0_f32;
        for l in &self.layers {
            v += l.amp * l.noise.get(x * l.freq, y * l.freq, z * l.freq);
        }
        v
    }

    pub fn blended_octave_sum(
        &self,
        xc: f64,
        yc: f64,
        zc: f64,
        y_offset_base: f64,
        y_scale_coord: f64,
        max_octaves: usize,
    ) -> f64 {
        let mut sum = 0.0_f64;
        let mut f = 1.0_f64;
        for layer in self.layers.iter().take(max_octaves) {
            sum += layer
                .noise
                .get_with_y(xc * f, yc * f, zc * f, y_offset_base * f, y_scale_coord * f)
                as f64
                / f;
            f /= 2.0;
        }
        sum
    }

    #[allow(clippy::too_many_arguments)]
    pub fn blended_octave_sum_volume(
        &self,
        out: &mut [f32],
        size_x: usize,
        size_y: usize,
        size_z: usize,
        min_x: i32,
        min_y: i32,
        min_z: i32,
        step_x: i32,
        step_y: i32,
        step_z: i32,
        xc_scale: f64,
        yc_scale: f64,
        y_offset_base: f64,
        y_scale_coord: f64,
        max_octaves: usize,
        skip_mask: Option<&[bool]>,
    ) {
        let mut f = 1.0_f64;
        for layer in self.layers.iter().take(max_octaves) {
            layer.noise.add_blended_to_volume(
                out,
                size_x,
                size_y,
                size_z,
                min_x,
                min_y,
                min_z,
                step_x,
                step_y,
                step_z,
                xc_scale * f,
                yc_scale * f,
                y_offset_base * f,
                y_scale_coord * f,
                (1.0 / f) as f32,
                skip_mask,
            );
            f /= 2.0;
        }
    }

    pub fn get_2d(&self, x: f64, z: f64) -> f32 {
        let mut v = 0.0_f32;
        for l in &self.layers {
            v += l.amp * l.noise.get(x * l.freq, 0.0, z * l.freq);
        }
        v
    }

    #[allow(clippy::too_many_arguments)]
    pub fn add_to_volume(
        &self,
        out: &mut [f32],
        size_x: usize,
        size_y: usize,
        size_z: usize,
        min_x: i32,
        min_y: i32,
        min_z: i32,
        step_x: i32,
        step_y: i32,
        step_z: i32,
        xz_scale: f64,
        y_scale: f64,
        amplitude: f32,
    ) {
        self.add_to_volume_masked(
            out, size_x, size_y, size_z, min_x, min_y, min_z, step_x, step_y, step_z, xz_scale,
            y_scale, amplitude, None,
        );
    }

    #[allow(clippy::too_many_arguments)]
    pub fn add_to_volume_masked(
        &self,
        out: &mut [f32],
        size_x: usize,
        size_y: usize,
        size_z: usize,
        min_x: i32,
        min_y: i32,
        min_z: i32,
        step_x: i32,
        step_y: i32,
        step_z: i32,
        xz_scale: f64,
        y_scale: f64,
        amplitude: f32,
        skip_mask: Option<&[bool]>,
    ) {
        for l in &self.layers {
            l.noise.add_to_volume_masked(
                out,
                size_x,
                size_y,
                size_z,
                min_x,
                min_y,
                min_z,
                step_x,
                step_y,
                step_z,
                xz_scale * l.freq,
                y_scale * l.freq,
                amplitude * l.amp,
                skip_mask,
            );
        }
    }
}

#[derive(Clone, Debug)]
pub struct SimplexNoise {
    perms: [u8; 256],
    ox: f64,
    oy: f64,
    oz: f64,
}

impl SimplexNoise {
    pub fn from_rng(rng: &mut Rng, discard_offset: bool) -> Self {
        let scale = if discard_offset { 0.0 } else { 256.0 };
        let ox = rng.next_f64() * scale;
        let oy = rng.next_f64() * scale;
        let oz = rng.next_f64() * scale;
        let mut perms = [0u8; 256];
        for (i, p) in perms.iter_mut().enumerate() {
            *p = i as u8;
        }
        for i in 0..256 {
            let offset = rng.next_i32_bounded((256 - i) as i32) as usize;
            perms.swap(i, i + offset);
        }
        Self { perms, ox, oy, oz }
    }

    #[inline]
    fn permute(&self, x: i32) -> i32 {
        self.perms[(x & 0xFF) as usize] as i32
    }

    #[inline]
    fn corner(&self, index: i32, x: f64, y: f64, z: f64, base: f64) -> f64 {
        let mut t = base - x * x - y * y - z * z;
        if t < 0.0 {
            0.0
        } else {
            t *= t;
            let i = index as usize;
            t * t * (GRAD_X[i] as f64 * x + GRAD_Y[i] as f64 * y + GRAD_Z[i] as f64 * z)
        }
    }

    pub fn get_2d(&self, x_in: f64, y_in: f64) -> f32 {
        const SQRT_3: f64 = 1.7320508075688772;
        const F2: f64 = 0.5 * (SQRT_3 - 1.0);
        const G2: f64 = (3.0 - SQRT_3) / 6.0;
        let xin = x_in + self.ox;
        let yin = y_in + self.oy;
        let s = (xin + yin) * F2;
        let i = (xin + s).floor() as i32;
        let j = (yin + s).floor() as i32;
        let t = (i + j) as f64 * G2;
        let x0 = xin - (i as f64 - t);
        let y0 = yin - (j as f64 - t);
        let (i1, j1) = if x0 > y0 { (1, 0) } else { (0, 1) };
        let x1 = x0 - i1 as f64 + G2;
        let y1 = y0 - j1 as f64 + G2;
        let x2 = x0 - 1.0 + 2.0 * G2;
        let y2 = y0 - 1.0 + 2.0 * G2;
        let ii = i & 0xFF;
        let jj = j & 0xFF;
        let gi0 = (self.permute(ii + self.permute(jj)) % 12) as usize;
        let gi1 = (self.permute(ii + i1 + self.permute(jj + j1)) % 12) as usize;
        let gi2 = (self.permute(ii + 1 + self.permute(jj + 1)) % 12) as usize;
        let n0 = self.corner(gi0 as i32, x0, y0, 0.0, 0.5);
        let n1 = self.corner(gi1 as i32, x1, y1, 0.0, 0.5);
        let n2 = self.corner(gi2 as i32, x2, y2, 0.0, 0.5);
        (70.0 * (n0 + n1 + n2)) as f32
    }

    pub fn get_3d(&self, x_in: f64, y_in: f64, z_in: f64) -> f32 {
        let xin = x_in + self.ox;
        let yin = y_in + self.oy;
        let zin = z_in + self.oz;
        let s = (xin + yin + zin) * 0.3333333333333333;
        let i = (xin + s).floor() as i32;
        let j = (yin + s).floor() as i32;
        let k = (zin + s).floor() as i32;
        let t = (i + j + k) as f64 * 0.16666666666666666;
        let x0 = xin - (i as f64 - t);
        let y0 = yin - (j as f64 - t);
        let z0 = zin - (k as f64 - t);
        let (i1, j1, k1, i2, j2, k2) = if x0 >= y0 {
            if y0 >= z0 {
                (1, 0, 0, 1, 1, 0)
            } else if x0 >= z0 {
                (1, 0, 0, 1, 0, 1)
            } else {
                (0, 0, 1, 1, 0, 1)
            }
        } else if y0 < z0 {
            (0, 0, 1, 0, 1, 1)
        } else if x0 < z0 {
            (0, 1, 0, 0, 1, 1)
        } else {
            (0, 1, 0, 1, 1, 0)
        };
        let x1 = x0 - i1 as f64 + 0.16666666666666666;
        let y1 = y0 - j1 as f64 + 0.16666666666666666;
        let z1 = z0 - k1 as f64 + 0.16666666666666666;
        let x2 = x0 - i2 as f64 + 0.3333333333333333;
        let y2 = y0 - j2 as f64 + 0.3333333333333333;
        let z2 = z0 - k2 as f64 + 0.3333333333333333;
        let x3 = x0 - 1.0 + 0.5;
        let y3 = y0 - 1.0 + 0.5;
        let z3 = z0 - 1.0 + 0.5;
        let ii = i & 0xFF;
        let jj = j & 0xFF;
        let kk = k & 0xFF;
        let gi0 = self.permute(ii + self.permute(jj + self.permute(kk))) % 12;
        let gi1 = self.permute(ii + i1 + self.permute(jj + j1 + self.permute(kk + k1))) % 12;
        let gi2 = self.permute(ii + i2 + self.permute(jj + j2 + self.permute(kk + k2))) % 12;
        let gi3 = self.permute(ii + 1 + self.permute(jj + 1 + self.permute(kk + 1))) % 12;
        let n0 = self.corner(gi0, x0, y0, z0, 0.6);
        let n1 = self.corner(gi1, x1, y1, z1, 0.6);
        let n2 = self.corner(gi2, x2, y2, z2, 0.6);
        let n3 = self.corner(gi3, x3, y3, z3, 0.6);
        (32.0 * (n0 + n1 + n2 + n3)) as f32
    }
}
