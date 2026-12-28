//! Section face-visibility helpers. The flood-fill itself lives in the crate root and is shared
//! with the legacy ABI 1/2 entry points; this module converts the mesher's 18^3 solidity field
//! into the 16^3 opaque map and resolves the 36-bit face visibility mask.

use crate::{resolve_inline, CELLS, OPAQUE_WORDS};

pub const SIDE: usize = 18;
pub const SIDE_CELLS: usize = SIDE * SIDE * SIDE;

#[inline]
pub fn side_index(x: i32, y: i32, z: i32) -> usize {
    // x, y, z are in -1..=16
    ((y + 1) as usize) * 324 + ((z + 1) as usize) * 18 + (x + 1) as usize
}

/// Resolves the 36-bit visibility mask from the 18^3 solidity field (16^3 interior cells).
pub fn mask_from_solid(solid: &[u8]) -> (u64, u32) {
    if solid.len() < SIDE_CELLS {
        return (0, 0);
    }
    let mut words = [0u64; OPAQUE_WORDS];
    let mut open = 0u32;
    for y in 0..16i32 {
        for z in 0..16i32 {
            for x in 0..16i32 {
                let cell = (x as usize) | ((z as usize) << 4) | ((y as usize) << 8);
                let opaque = solid[side_index(x, y, z)] != 0;
                if opaque {
                    words[cell >> 6] |= 1u64 << (cell & 63);
                } else {
                    open += 1;
                }
            }
        }
    }
    let open = open.min(CELLS as u32);
    (resolve_inline(&words, open), open)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ALL_PAIRS;

    #[test]
    fn empty_section_sees_all_faces() {
        let solid = vec![0u8; SIDE_CELLS];
        let (mask, open) = mask_from_solid(&solid);
        assert_eq!(open, 4096);
        assert_eq!(mask, ALL_PAIRS);
    }

    #[test]
    fn fully_solid_section_has_no_open_faces() {
        let solid = vec![1u8; SIDE_CELLS];
        let (mask, open) = mask_from_solid(&solid);
        assert_eq!(open, 0);
        assert_eq!(mask, 0);
    }
}
