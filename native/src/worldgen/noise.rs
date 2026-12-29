use super::density::{DensityBuffer, DensityVolume};
use super::rng::RandomSource;

pub const NORMAL_INPUT_FACTOR: f64 = 1.0181268882175227;
pub const NORMAL_TARGET_DEVIATION: f64 = 0.3333333333333333;
pub const PERLIN_STANDARD_DEVIATION: f64 = 0.2702247831245211;

const WRAP_PERIOD: f64 = 33_554_432.0;
const HALF_ROUND_OFF: f64 = f64::from_bits(16_777_216.0_f64.to_bits() - 1);

#[derive(Clone, Copy, Debug)]
struct Gradient {
    x: f32,
    y: f32,
    z: f32,
}

impl Gradient {
    const fn new(x: i32, y: i32, z: i32) -> Self {
        Self {
            x: x as f32,
            y: y as f32,
            z: z as f32,
        }
    }

    #[inline]
    fn dot(self, x: f32, y: f32, z: f32) -> f32 {
        self.x * x + self.y * y + self.z * z
    }

    #[inline]
    fn dot_xz(self, x: f32, z: f32) -> f32 {
        self.x * x + self.z * z
    }
}

const GRADIENT: [Gradient; 16] = [
    Gradient::new(1, 1, 0),
    Gradient::new(-1, 1, 0),
    Gradient::new(1, -1, 0),
    Gradient::new(-1, -1, 0),
    Gradient::new(1, 0, 1),
    Gradient::new(-1, 0, 1),
    Gradient::new(1, 0, -1),
    Gradient::new(-1, 0, -1),
    Gradient::new(0, 1, 1),
    Gradient::new(0, -1, 1),
    Gradient::new(0, 1, -1),
    Gradient::new(0, -1, -1),
    Gradient::new(1, 1, 0),
    Gradient::new(0, -1, 1),
    Gradient::new(-1, 1, 0),
    Gradient::new(0, -1, -1),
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
pub fn lerp2(delta_x: f32, delta_y: f32, x0y0: f32, x1y0: f32, x0y1: f32, x1y1: f32) -> f32 {
    lerp(
        delta_y,
        lerp(delta_x, x0y0, x1y0),
        lerp(delta_x, x0y1, x1y1),
    )
}

#[inline]
#[allow(clippy::too_many_arguments)]
pub fn lerp3(
    delta_x: f32,
    delta_y: f32,
    delta_z: f32,
    x0y0z0: f32,
    x1y0z0: f32,
    x0y1z0: f32,
    x1y1z0: f32,
    x0y0z1: f32,
    x1y0z1: f32,
    x0y1z1: f32,
    x1y1z1: f32,
) -> f32 {
    lerp(
        delta_z,
        lerp2(delta_x, delta_y, x0y0z0, x1y0z0, x0y1z0, x1y1z0),
        lerp2(delta_x, delta_y, x0y0z1, x1y0z1, x0y1z1, x1y1z1),
    )
}

#[derive(Clone, Debug)]
pub struct PerlinNoise {
    perms: [u8; 256],
    pub offset_x: f64,
    pub offset_y: f64,
    pub offset_z: f64,
}

impl PerlinNoise {
    pub fn new<R: RandomSource>(random: &mut R) -> Self {
        Self::with_offset_scale(random, 256.0)
    }

    pub fn with_offset_scale<R: RandomSource>(random: &mut R, offset_scale: f64) -> Self {
        let offset_x = random.next_f64() * offset_scale;
        let offset_y = random.next_f64() * offset_scale;
        let offset_z = random.next_f64() * offset_scale;
        let mut perms = [0u8; 256];
        for (i, p) in perms.iter_mut().enumerate() {
            *p = i as u8;
        }
        for i in 0..256 {
            let offset = random.next_i32_bounded((256 - i) as i32) as usize;
            perms.swap(i, i + offset);
        }
        Self {
            perms,
            offset_x,
            offset_y,
            offset_z,
        }
    }

    #[inline]
    fn permute(&self, x: i32) -> i32 {
        self.perms[(x & 0xFF) as usize] as i32
    }

    #[inline]
    fn permute_to_grad(&self, x: i32) -> Gradient {
        GRADIENT[(self.permute(x) & 0xF) as usize]
    }

    #[inline]
    pub fn get_2d(&self, x: f64, y: f64) -> f32 {
        self.get(wrap(x), 0.0, wrap(y))
    }

    pub fn get(&self, x_in: f64, y_in: f64, z_in: f64) -> f32 {
        let x = wrap(x_in) + self.offset_x;
        let y = wrap(y_in) + self.offset_y;
        let z = wrap(z_in) + self.offset_z;
        let floor_x = x.floor() as i32;
        let floor_y = y.floor() as i32;
        let floor_z = z.floor() as i32;
        let rx = (x - floor_x as f64) as f32;
        let ry = (y - floor_y as f64) as f32;
        let rz = (z - floor_z as f64) as f32;

        let x0 = self.permute(floor_x);
        let x1 = self.permute(floor_x + 1);
        let xy00 = self.permute(x0 + floor_y);
        let xy01 = self.permute(x0 + floor_y + 1);
        let xy10 = self.permute(x1 + floor_y);
        let xy11 = self.permute(x1 + floor_y + 1);

        let d000 = self.permute_to_grad(xy00 + floor_z).dot(rx, ry, rz);
        let d100 = self.permute_to_grad(xy10 + floor_z).dot(rx - 1.0, ry, rz);
        let d010 = self.permute_to_grad(xy01 + floor_z).dot(rx, ry - 1.0, rz);
        let d110 = self
            .permute_to_grad(xy11 + floor_z)
            .dot(rx - 1.0, ry - 1.0, rz);
        let d001 = self
            .permute_to_grad(xy00 + floor_z + 1)
            .dot(rx, ry, rz - 1.0);
        let d101 = self
            .permute_to_grad(xy10 + floor_z + 1)
            .dot(rx - 1.0, ry, rz - 1.0);
        let d011 = self
            .permute_to_grad(xy01 + floor_z + 1)
            .dot(rx, ry - 1.0, rz - 1.0);
        let d111 = self
            .permute_to_grad(xy11 + floor_z + 1)
            .dot(rx - 1.0, ry - 1.0, rz - 1.0);

        lerp3(
            smoothstep(rx),
            smoothstep(ry),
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

    pub fn add_to_volume(
        &self,
        buffer: &mut DensityBuffer,
        volume: &DensityVolume,
        xz_scale: f64,
        y_scale: f64,
        amplitude: f32,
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

        let mut index = 0usize;
        for ix in 0..volume.size_x {
            let x = wrap(volume.block_x(ix) as f64 * xz_scale) + self.offset_x;
            let floor_x = x.floor() as i32;
            let rx = (x - floor_x as f64) as f32;
            let x0 = self.permute(floor_x);
            let x1 = self.permute(floor_x + 1);
            let alpha_x = smoothstep(rx);

            for iz in 0..volume.size_z {
                let z = wrap(volume.block_z(iz) as f64 * xz_scale) + self.offset_z;
                let floor_z = z.floor() as i32;
                let rz = (z - floor_z as f64) as f32;
                let alpha_z = smoothstep(rz);
                let mut last_floor_y = i32::MIN;

                for iy in 0..volume.size_y {
                    let y = wrap(volume.block_y(iy) as f64 * y_scale) + self.offset_y;
                    let floor_y = y.floor() as i32;
                    let ry = (y - floor_y as f64) as f32;
                    let alpha_y = smoothstep(ry);

                    if last_floor_y != floor_y {
                        let xy00 = self.permute(x0 + floor_y);
                        let xy01 = self.permute(x0 + floor_y + 1);
                        let xy10 = self.permute(x1 + floor_y);
                        let xy11 = self.permute(x1 + floor_y + 1);

                        let g000 = self.permute_to_grad(xy00 + floor_z);
                        d000xz = g000.dot_xz(rx, rz);
                        g000y = g000.y;
                        let g100 = self.permute_to_grad(xy10 + floor_z);
                        d100xz = g100.dot_xz(rx - 1.0, rz);
                        g100y = g100.y;
                        let g010 = self.permute_to_grad(xy01 + floor_z);
                        d010xz = g010.dot_xz(rx, rz);
                        g010y = g010.y;
                        let g110 = self.permute_to_grad(xy11 + floor_z);
                        d110xz = g110.dot_xz(rx - 1.0, rz);
                        g110y = g110.y;
                        let g001 = self.permute_to_grad(xy00 + floor_z + 1);
                        d001xz = g001.dot_xz(rx, rz - 1.0);
                        g001y = g001.y;
                        let g101 = self.permute_to_grad(xy10 + floor_z + 1);
                        d101xz = g101.dot_xz(rx - 1.0, rz - 1.0);
                        g101y = g101.y;
                        let g011 = self.permute_to_grad(xy01 + floor_z + 1);
                        d011xz = g011.dot_xz(rx, rz - 1.0);
                        g011y = g011.y;
                        let g111 = self.permute_to_grad(xy11 + floor_z + 1);
                        d111xz = g111.dot_xz(rx - 1.0, rz - 1.0);
                        g111y = g111.y;

                        last_floor_y = floor_y;
                    }

                    let val = lerp3(
                        alpha_x,
                        alpha_y,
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
                    buffer.add_at(index, amplitude * val);
                    index += 1;
                }
            }
        }
    }
}

#[derive(Clone, Debug)]
pub struct NoiseLayer {
    pub noise: PerlinNoise,
    pub frequency: f64,
    pub amplitude: f32,
}

#[derive(Clone, Debug, Default)]
pub struct NoiseStack {
    pub layers: Vec<NoiseLayer>,
}

impl NoiseStack {
    pub fn new(layers: Vec<NoiseLayer>) -> Self {
        Self { layers }
    }

    pub fn get(&self, x: f64, y: f64, z: f64) -> f32 {
        let mut value = 0.0_f32;
        for layer in &self.layers {
            let f = layer.frequency;
            value += layer.amplitude * layer.noise.get(x * f, y * f, z * f);
        }
        value
    }

    pub fn get_2d(&self, x: f64, y: f64) -> f32 {
        let mut value = 0.0_f32;
        for layer in &self.layers {
            let f = layer.frequency;
            value += layer.amplitude * layer.noise.get_2d(x * f, y * f);
        }
        value
    }

    pub fn add_to_volume(
        &self,
        buffer: &mut DensityBuffer,
        volume: &DensityVolume,
        xz_scale: f64,
        y_scale: f64,
        amplitude: f32,
    ) {
        for layer in &self.layers {
            let f = layer.frequency;
            layer.noise.add_to_volume(
                buffer,
                volume,
                xz_scale * f,
                y_scale * f,
                amplitude * layer.amplitude,
            );
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct OctaveInfo {
    pub octave: i32,
    pub frequency: f64,
    pub amplitude: f64,
}

pub fn build_normal_octaves(
    base_octave: i32,
    base_amplitude: f64,
    octave_count: usize,
    normalize: bool,
    amplitude_modifiers: &[f64],
) -> Vec<OctaveInfo> {
    let mut frequency = 2.0_f64.powi(base_octave);
    let mut amplitude = base_amplitude;
    if normalize && octave_count > 0 {
        amplitude *= 0.5_f64.powi(-((octave_count as i32) - 1))
            / (0.5_f64.powi(-(octave_count as i32)) - 1.0);
    }
    let mut out = Vec::with_capacity(octave_count);
    for i in 0..octave_count {
        let modifier = if amplitude_modifiers.is_empty() {
            1.0
        } else {
            amplitude_modifiers[i]
        };
        if modifier != 0.0 {
            out.push(OctaveInfo {
                octave: base_octave + i as i32,
                frequency,
                amplitude: amplitude * modifier,
            });
        }
        frequency *= 2.0;
        amplitude *= 0.5;
    }
    out
}

pub fn compute_normalization_factor(target_amplitude: f64, octaves: &[OctaveInfo]) -> f64 {
    let mut variance = 0.0_f64;
    for octave in octaves {
        let layer_dev = PERLIN_STANDARD_DEVIATION * octave.amplitude.abs();
        variance += layer_dev * layer_dev;
    }
    let input_dev = variance.sqrt();
    if input_dev == 0.0 {
        return 0.0;
    }
    let input_sum_dev = input_dev * std::f64::consts::SQRT_2;
    (target_amplitude * NORMAL_TARGET_DEVIATION) / input_sum_dev
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::worldgen::rng::XoroshiroRandomSource;

    #[test]
    fn perlin_volume_matches_point_sampling() {
        let mut rng = XoroshiroRandomSource::from_legacy_seed(777);
        let perlin = PerlinNoise::new(&mut rng);
        let volume = DensityVolume::new(4, 6, 4, -8, 16, 12);
        let mut buf = DensityBuffer::zeroed(volume.size());
        perlin.add_to_volume(&mut buf, &volume, 0.125, 0.25, 0.75);

        for ix in 0..volume.size_x {
            for iz in 0..volume.size_z {
                for iy in 0..volume.size_y {
                    let idx = volume.index_unchecked(ix, iy, iz);
                    let expected = 0.75
                        * perlin.get(
                            volume.block_x(ix) as f64 * 0.125,
                            volume.block_y(iy) as f64 * 0.25,
                            volume.block_z(iz) as f64 * 0.125,
                        );
                    assert!(
                        (buf.data[idx] - expected).abs() < 1e-5,
                        "mismatch at ({ix},{iy},{iz}): {} vs {expected}",
                        buf.data[idx]
                    );
                }
            }
        }
    }

    #[test]
    fn normal_octave_builder_skips_zero_modifiers() {
        let octaves = build_normal_octaves(-7, 1.0, 4, true, &[1.0, 0.0, 2.0, 1.0]);
        assert_eq!(octaves.len(), 3);
        assert_eq!(octaves[0].octave, -7);
        assert_eq!(octaves[1].octave, -5);
        assert_eq!(octaves[2].octave, -4);
    }

    #[test]
    fn wrap_keeps_small_values_and_wraps_large_values() {
        assert_eq!(wrap(123.5), 123.5);
        let wrapped = wrap(WRAP_PERIOD + 42.25);
        assert!((wrapped - 42.25).abs() < 1e-6);
    }
}
