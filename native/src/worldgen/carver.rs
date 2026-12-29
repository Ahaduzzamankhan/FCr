#[derive(Clone, Debug)]
pub struct CarvingMask {
    pub min_y: i32,
    pub max_y: i32,
    pub height: usize,
    words_per_col: usize,
    words: Vec<u64>,
}

impl CarvingMask {
    pub fn new(min_y: i32, max_y: i32) -> Self {
        let height = if max_y >= min_y {
            (max_y - min_y + 1) as usize
        } else {
            0
        };
        let words_per_col = (height + 63) / 64;
        Self {
            min_y,
            max_y,
            height,
            words_per_col,
            words: vec![0u64; 256 * words_per_col],
        }
    }

    #[inline]
    fn col_base(&self, x: usize, z: usize) -> usize {
        ((x << 4) | z) * self.words_per_col
    }

    #[inline]
    pub fn carve(&mut self, x: usize, block_y: i32, z: usize) {
        if x >= 16 || z >= 16 || block_y < self.min_y || block_y > self.max_y {
            return;
        }
        let iy = (block_y - self.min_y) as usize;
        let idx = self.col_base(x, z) + (iy >> 6);
        self.words[idx] |= 1u64 << (iy & 63);
    }

    #[inline]
    pub fn is_carved(&self, x: usize, block_y: i32, z: usize) -> bool {
        if x >= 16 || z >= 16 || block_y < self.min_y || block_y > self.max_y {
            return false;
        }
        let iy = (block_y - self.min_y) as usize;
        let idx = self.col_base(x, z) + (iy >> 6);
        (self.words[idx] & (1u64 << (iy & 63))) != 0
    }

    pub fn is_empty(&self) -> bool {
        self.words.iter().all(|&w| w == 0)
    }

    pub fn clear(&mut self) {
        self.words.fill(0);
    }

    #[allow(clippy::too_many_arguments)]
    pub fn carve_ellipsoid(
        &mut self,
        chunk_min_x: i32,
        chunk_min_z: i32,
        cx: f64,
        cy: f64,
        cz: f64,
        horizontal_radius: f64,
        vertical_radius: f64,
    ) -> usize {
        if self.height == 0 || horizontal_radius <= 0.0 || vertical_radius <= 0.0 {
            return 0;
        }
        let min_x = ((cx - horizontal_radius).floor() as i32 - chunk_min_x).max(0) as usize;
        let max_x = ((cx + horizontal_radius).floor() as i32 - chunk_min_x).min(15);
        let min_z = ((cz - horizontal_radius).floor() as i32 - chunk_min_z).max(0) as usize;
        let max_z = ((cz + horizontal_radius).floor() as i32 - chunk_min_z).min(15);
        let min_y = ((cy - vertical_radius).floor() as i32).max(self.min_y);
        let max_y = ((cy + vertical_radius).floor() as i32).min(self.max_y);
        if max_x < min_x as i32 || max_z < min_z as i32 || max_y < min_y {
            return 0;
        }

        let inv_hr = 1.0 / horizontal_radius;
        let inv_vr = 1.0 / vertical_radius;
        let mut carved_count = 0usize;

        for lx in min_x..=(max_x as usize) {
            let dx = ((chunk_min_x + lx as i32) as f64 + 0.5 - cx) * inv_hr;
            let dx2 = dx * dx;
            if dx2 >= 1.0 {
                continue;
            }
            for lz in min_z..=(max_z as usize) {
                let dz = ((chunk_min_z + lz as i32) as f64 + 0.5 - cz) * inv_hr;
                let h2 = dx2 + dz * dz;
                if h2 >= 1.0 {
                    continue;
                }
                for by in min_y..=max_y {
                    let dy = (by as f64 + 0.5 - cy) * inv_vr;
                    if dy > -0.7 && h2 + dy * dy < 1.0 {
                        if !self.is_carved(lx, by, lz) {
                            self.carve(lx, by, lz);
                            carved_count += 1;
                        }
                    }
                }
            }
        }
        carved_count
    }

    pub fn apply_filter<F>(&mut self, mut predicate: F)
    where
        F: FnMut(usize, i32, usize) -> bool,
    {
        if self.is_empty() {
            return;
        }
        for x in 0..16usize {
            for z in 0..16usize {
                let base = self.col_base(x, z);
                for wi in 0..self.words_per_col {
                    let mut word = self.words[base + wi];
                    if word == 0 {
                        continue;
                    }
                    let mut keep = 0u64;
                    while word != 0 {
                        let bit = word.trailing_zeros() as usize;
                        word &= word - 1;
                        let iy = (wi << 6) + bit;
                        if iy < self.height && predicate(x, self.min_y + iy as i32, z) {
                            keep |= 1u64 << bit;
                        }
                    }
                    self.words[base + wi] = keep;
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn carving_mask_sets_and_filters_bits() {
        let mut mask = CarvingMask::new(-64, 128);
        assert!(mask.is_empty());
        let count = mask.carve_ellipsoid(0, 0, 8.0, 20.0, 8.0, 3.0, 3.0);
        assert!(count > 0);
        assert!(mask.is_carved(8, 20, 8));
        assert!(!mask.is_carved(0, 20, 0));
        mask.apply_filter(|_x, y, _z| y >= 20);
        assert!(mask.is_carved(8, 20, 8));
        assert!(!mask.is_carved(8, 18, 8));
    }
}
