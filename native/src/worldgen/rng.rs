pub const GOLDEN_RATIO_64: u64 = (-7046029254386353131i64) as u64;
pub const SILVER_RATIO_64: u64 = 7640891576956012809u64;

const FLOAT_UNIT: f32 = 5.9604645e-8;
const DOUBLE_UNIT: f64 = 1.110223e-16_f32 as f64;

const LEGACY_MODULUS_MASK: u64 = 0xFFFF_FFFF_FFFF;
const LEGACY_MULTIPLIER: u64 = 25214903917;
const LEGACY_INCREMENT: u64 = 11;
const LEGACY_SCRAMBLE: u64 = 0x5DEECE66D;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Seed128bit {
    pub lo: u64,
    pub hi: u64,
}

impl Seed128bit {
    pub const fn new(lo: u64, hi: u64) -> Self {
        Self { lo, hi }
    }

    pub const fn xor_parts(self, lo: u64, hi: u64) -> Self {
        Self {
            lo: self.lo ^ lo,
            hi: self.hi ^ hi,
        }
    }

    pub const fn xor(self, other: Self) -> Self {
        self.xor_parts(other.lo, other.hi)
    }

    pub const fn mixed(self) -> Self {
        Self {
            lo: mix_stafford13(self.lo),
            hi: mix_stafford13(self.hi),
        }
    }
}

pub const fn mix_stafford13(mut z: u64) -> u64 {
    z = (z ^ (z >> 30)).wrapping_mul((-4658895280553007687i64) as u64);
    z = (z ^ (z >> 27)).wrapping_mul((-7723592293110705685i64) as u64);
    z ^ (z >> 31)
}

pub const fn upgrade_seed_to_128bit_unmixed(legacy_seed: i64) -> Seed128bit {
    let low = (legacy_seed as u64) ^ 0x6A09_E667_F3BC_C909;
    let high = low.wrapping_add(GOLDEN_RATIO_64);
    Seed128bit::new(low, high)
}

pub const fn upgrade_seed_to_128bit(legacy_seed: i64) -> Seed128bit {
    upgrade_seed_to_128bit_unmixed(legacy_seed).mixed()
}

pub const fn mth_get_seed(x: i32, y: i32, z: i32) -> i64 {
    let mut seed = (x as i64).wrapping_mul(3129871) ^ ((z as i64).wrapping_mul(116129781));
    seed = seed
        .wrapping_mul(seed)
        .wrapping_mul(42317861)
        .wrapping_add(seed.wrapping_mul(11))
        .wrapping_add(y as i64);
    seed >> 16
}

pub trait RandomSource {
    fn next_i32(&mut self) -> i32;
    fn next_i32_bounded(&mut self, bound: i32) -> i32;
    fn next_i64(&mut self) -> i64;
    fn next_bool(&mut self) -> bool;
    fn next_f32(&mut self) -> f32;
    fn next_f64(&mut self) -> f64;
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Xoroshiro128PlusPlus {
    seed_lo: u64,
    seed_hi: u64,
}

impl Xoroshiro128PlusPlus {
    pub fn from_seed128(seed: Seed128bit) -> Self {
        Self::new(seed.lo, seed.hi)
    }

    pub fn new(mut seed_lo: u64, mut seed_hi: u64) -> Self {
        if (seed_lo | seed_hi) == 0 {
            seed_lo = GOLDEN_RATIO_64;
            seed_hi = SILVER_RATIO_64;
        }
        Self { seed_lo, seed_hi }
    }

    #[inline]
    pub fn next_u64(&mut self) -> u64 {
        let s0 = self.seed_lo;
        let mut s1 = self.seed_hi;
        let result = s0.wrapping_add(s1).rotate_left(17).wrapping_add(s0);
        s1 ^= s0;
        self.seed_lo = s0.rotate_left(49) ^ s1 ^ (s1 << 21);
        self.seed_hi = s1.rotate_left(28);
        result
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct XoroshiroRandomSource {
    rng: Xoroshiro128PlusPlus,
}

impl XoroshiroRandomSource {
    pub fn from_legacy_seed(seed: i64) -> Self {
        Self {
            rng: Xoroshiro128PlusPlus::from_seed128(upgrade_seed_to_128bit(seed)),
        }
    }

    pub fn from_seed128(seed: Seed128bit) -> Self {
        Self {
            rng: Xoroshiro128PlusPlus::from_seed128(seed),
        }
    }

    pub fn from_parts(seed_lo: u64, seed_hi: u64) -> Self {
        Self {
            rng: Xoroshiro128PlusPlus::new(seed_lo, seed_hi),
        }
    }

    pub fn fork(&mut self) -> Self {
        let lo = self.rng.next_u64();
        let hi = self.rng.next_u64();
        Self::from_parts(lo, hi)
    }

    pub fn fork_positional(&mut self) -> XoroshiroPositionalRandomFactory {
        let lo = self.rng.next_u64();
        let hi = self.rng.next_u64();
        XoroshiroPositionalRandomFactory::new(lo, hi)
    }

    pub fn consume_count(&mut self, rounds: usize) {
        for _ in 0..rounds {
            self.rng.next_u64();
        }
    }

    #[inline]
    fn next_bits(&mut self, bits: u32) -> u64 {
        self.rng.next_u64() >> (64 - bits)
    }
}

impl RandomSource for XoroshiroRandomSource {
    #[inline]
    fn next_i32(&mut self) -> i32 {
        self.rng.next_u64() as i32
    }

    fn next_i32_bounded(&mut self, bound: i32) -> i32 {
        assert!(bound > 0, "bound must be positive");
        let b = bound as u64;
        let mut random_bits = (self.next_i32() as u32) as u64;
        let mut multiplied = random_bits.wrapping_mul(b);
        let mut fractional = multiplied & 0xFFFF_FFFF;
        if fractional < b {
            let threshold = ((!(bound as u32)).wrapping_add(1) % (bound as u32)) as u64;
            while fractional < threshold {
                random_bits = (self.next_i32() as u32) as u64;
                multiplied = random_bits.wrapping_mul(b);
                fractional = multiplied & 0xFFFF_FFFF;
            }
        }
        (multiplied >> 32) as i32
    }

    #[inline]
    fn next_i64(&mut self) -> i64 {
        self.rng.next_u64() as i64
    }

    #[inline]
    fn next_bool(&mut self) -> bool {
        (self.rng.next_u64() & 1) != 0
    }

    #[inline]
    fn next_f32(&mut self) -> f32 {
        (self.next_bits(24) as f32) * FLOAT_UNIT
    }

    #[inline]
    fn next_f64(&mut self) -> f64 {
        (self.next_bits(53) as f64) * DOUBLE_UNIT
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct XoroshiroPositionalRandomFactory {
    seed_lo: u64,
    seed_hi: u64,
}

impl XoroshiroPositionalRandomFactory {
    pub const fn new(seed_lo: u64, seed_hi: u64) -> Self {
        Self { seed_lo, seed_hi }
    }

    pub fn at(&self, x: i32, y: i32, z: i32) -> XoroshiroRandomSource {
        let pos_seed = mth_get_seed(x, y, z) as u64;
        XoroshiroRandomSource::from_parts(pos_seed ^ self.seed_lo, self.seed_hi)
    }

    pub fn from_hash128(&self, hash: Seed128bit) -> XoroshiroRandomSource {
        XoroshiroRandomSource::from_parts(hash.lo ^ self.seed_lo, hash.hi ^ self.seed_hi)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LegacyRandomSource {
    seed: u64,
}

impl LegacyRandomSource {
    pub fn new(seed: i64) -> Self {
        Self {
            seed: ((seed as u64) ^ LEGACY_SCRAMBLE) & LEGACY_MODULUS_MASK,
        }
    }

    pub fn set_seed(&mut self, seed: i64) {
        self.seed = ((seed as u64) ^ LEGACY_SCRAMBLE) & LEGACY_MODULUS_MASK;
    }

    pub fn from_state(state: u64) -> Self {
        Self {
            seed: state & LEGACY_MODULUS_MASK,
        }
    }

    #[inline]
    pub fn next_bits(&mut self, bits: u32) -> i32 {
        self.seed = self
            .seed
            .wrapping_mul(LEGACY_MULTIPLIER)
            .wrapping_add(LEGACY_INCREMENT)
            & LEGACY_MODULUS_MASK;
        (self.seed >> (48 - bits)) as i32
    }

    pub fn fork(&mut self) -> Self {
        Self::new(self.next_i64())
    }
}

impl RandomSource for LegacyRandomSource {
    #[inline]
    fn next_i32(&mut self) -> i32 {
        self.next_bits(32)
    }

    fn next_i32_bounded(&mut self, bound: i32) -> i32 {
        assert!(bound > 0, "bound must be positive");
        if (bound & (bound - 1)) == 0 {
            return (((bound as i64).wrapping_mul(self.next_bits(31) as i64)) >> 31) as i32;
        }
        loop {
            let bits = self.next_bits(31);
            let value = bits % bound;
            if bits - value + (bound - 1) >= 0 {
                return value;
            }
        }
    }

    #[inline]
    fn next_i64(&mut self) -> i64 {
        let hi = self.next_bits(32) as i64;
        let lo = self.next_bits(32) as i64;
        (hi << 32).wrapping_add(lo)
    }

    #[inline]
    fn next_bool(&mut self) -> bool {
        self.next_bits(1) != 0
    }

    #[inline]
    fn next_f32(&mut self) -> f32 {
        (self.next_bits(24) as f32) * FLOAT_UNIT
    }

    #[inline]
    fn next_f64(&mut self) -> f64 {
        let hi = (self.next_bits(26) as i64) << 27;
        let lo = self.next_bits(27) as i64;
        ((hi + lo) as f64) * DOUBLE_UNIT
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn xoroshiro_zero_seed_uses_golden_silver_ratios() {
        let mut a = Xoroshiro128PlusPlus::new(0, 0);
        let mut b = Xoroshiro128PlusPlus::new(GOLDEN_RATIO_64, SILVER_RATIO_64);
        for _ in 0..8 {
            assert_eq!(a.next_u64(), b.next_u64());
        }
    }

    #[test]
    fn xoroshiro_is_deterministic_for_same_seed() {
        let mut r1 = XoroshiroRandomSource::from_legacy_seed(123456789);
        let mut r2 = XoroshiroRandomSource::from_legacy_seed(123456789);
        for _ in 0..64 {
            assert_eq!(r1.next_i64(), r2.next_i64());
        }
    }

    #[test]
    fn legacy_random_matches_java_lcg_sequence() {
        let mut r = LegacyRandomSource::new(42);
        let first = r.next_i32();
        let second = r.next_i32();
        assert_eq!(first, -1170105035);
        assert_eq!(second, 234785527);
    }

    #[test]
    fn bounded_values_stay_in_range() {
        let mut x = XoroshiroRandomSource::from_legacy_seed(99);
        let mut l = LegacyRandomSource::new(99);
        for b in [1, 2, 3, 7, 16, 256] {
            for _ in 0..64 {
                let xv = x.next_i32_bounded(b);
                let lv = l.next_i32_bounded(b);
                assert!(xv >= 0 && xv < b);
                assert!(lv >= 0 && lv < b);
            }
        }
    }

    #[test]
    fn stafford13_mixes_zero_deterministically() {
        assert_eq!(mix_stafford13(0), 0);
        let m = mix_stafford13(1);
        assert_ne!(m, 0);
        assert_eq!(m, mix_stafford13(1));
    }
}
