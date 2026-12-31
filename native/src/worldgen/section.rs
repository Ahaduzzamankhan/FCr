pub const SECTION_SIZE: usize = 16;
pub const SECTION_BLOCKS: usize = SECTION_SIZE * SECTION_SIZE * SECTION_SIZE;

#[inline]
pub fn block_index(x: usize, y: usize, z: usize) -> usize {
    (y << 8) | (z << 4) | x
}

#[derive(Clone, Copy, Debug, Default)]
pub struct BlockFlags {
    pub is_air: bool,
    pub is_fluid: bool,
    pub is_ticking_block: bool,
    pub is_ticking_fluid: bool,
    pub blocks_motion: bool,
    pub is_leaf: bool,
}

#[derive(Clone, Debug, Default)]
pub struct PackedSection {
    pub bits_per_entry: u8,
    pub non_empty_count: u16,
    pub fluid_count: u16,
    pub ticking_block_count: u16,
    pub ticking_fluid_count: u16,
    pub palette: Vec<u32>,
    pub data: Vec<u64>,
}

pub fn min_bits_for_palette(palette_len: usize, global_bits: u8) -> u8 {
    if palette_len <= 1 {
        return 0;
    }
    let raw = (usize::BITS - (palette_len - 1).leading_zeros()) as u8;
    match raw {
        0 => 0,
        1..=4 => 4,
        5..=8 => raw,
        _ => global_bits.max(raw),
    }
}

pub fn pack_section(
    blocks: &[u32; SECTION_BLOCKS],
    flags_table: &[BlockFlags],
    global_bits: u8,
) -> PackedSection {
    let first = blocks[0];
    let mut uniform = true;
    for &b in &blocks[1..] {
        if b != first {
            uniform = false;
            break;
        }
    }
    if uniform {
        let mut non_empty = 0u16;
        let mut fluid = 0u16;
        let mut ticking_block = 0u16;
        let mut ticking_fluid = 0u16;
        if let Some(f) = flags_table.get(first as usize) {
            if !f.is_air {
                non_empty = SECTION_BLOCKS as u16;
                if f.is_ticking_block {
                    ticking_block = SECTION_BLOCKS as u16;
                }
                if f.is_fluid {
                    fluid = SECTION_BLOCKS as u16;
                    if f.is_ticking_fluid {
                        ticking_fluid = SECTION_BLOCKS as u16;
                    }
                }
            }
        } else if first != 0 {
            non_empty = SECTION_BLOCKS as u16;
        }
        return PackedSection {
            bits_per_entry: 0,
            non_empty_count: non_empty,
            fluid_count: fluid,
            ticking_block_count: ticking_block,
            ticking_fluid_count: ticking_fluid,
            palette: vec![first],
            data: Vec::new(),
        };
    }

    let mut non_empty = 0u16;
    let mut fluid = 0u16;
    let mut ticking_block = 0u16;
    let mut ticking_fluid = 0u16;

    let mut palette: Vec<u32> = Vec::with_capacity(16);
    palette.push(first);
    let mut last_state = first;
    let mut last_idx = 0usize;
    let mut indices = [0u32; SECTION_BLOCKS];

    for (i, &state_id) in blocks.iter().enumerate() {
        if let Some(f) = flags_table.get(state_id as usize) {
            if !f.is_air {
                non_empty = non_empty.saturating_add(1);
                if f.is_ticking_block {
                    ticking_block = ticking_block.saturating_add(1);
                }
                if f.is_fluid {
                    fluid = fluid.saturating_add(1);
                    if f.is_ticking_fluid {
                        ticking_fluid = ticking_fluid.saturating_add(1);
                    }
                }
            }
        } else if state_id != 0 {
            non_empty = non_empty.saturating_add(1);
        }

        let pos = if state_id == last_state {
            last_idx
        } else {
            let found = match palette.iter().position(|&p| p == state_id) {
                Some(p) => p,
                None => {
                    palette.push(state_id);
                    palette.len() - 1
                }
            };
            last_state = state_id;
            last_idx = found;
            found
        };
        indices[i] = pos as u32;
    }

    let bits = min_bits_for_palette(palette.len(), global_bits);
    if bits == 0 {
        return PackedSection {
            bits_per_entry: 0,
            non_empty_count: non_empty,
            fluid_count: fluid,
            ticking_block_count: ticking_block,
            ticking_fluid_count: ticking_fluid,
            palette,
            data: Vec::new(),
        };
    }

    let use_global = bits > 8;
    let values_per_long = 64usize / bits as usize;
    let longs = (SECTION_BLOCKS + values_per_long - 1) / values_per_long;
    let mask = (1u64 << bits) - 1;
    let mut data = vec![0u64; longs];

    for i in 0..SECTION_BLOCKS {
        let val = if use_global { blocks[i] } else { indices[i] } as u64;
        let word_idx = i / values_per_long;
        let bit_offset = (i % values_per_long) * bits as usize;
        data[word_idx] |= (val & mask) << bit_offset;
    }

    PackedSection {
        bits_per_entry: bits,
        non_empty_count: non_empty,
        fluid_count: fluid,
        ticking_block_count: ticking_block,
        ticking_fluid_count: ticking_fluid,
        palette: if use_global { Vec::new() } else { palette },
        data,
    }
}

#[derive(Clone, Debug)]
pub struct HeightmapSet {
    pub min_y: i32,
    pub world_surface: [i32; 256],
    pub ocean_floor: [i32; 256],
    pub motion_blocking: [i32; 256],
    pub motion_blocking_no_leaves: [i32; 256],
}

impl HeightmapSet {
    pub fn compute_from_sections(
        sections: &[[u32; SECTION_BLOCKS]],
        min_y: i32,
        flags_table: &[BlockFlags],
    ) -> Self {
        let mut ws = [min_y; 256];
        let mut of = [min_y; 256];
        let mut mb = [min_y; 256];
        let mut mbnl = [min_y; 256];

        let sec_count = sections.len();
        let mut sec_has_non_air = vec![false; sec_count];
        for (s, sec) in sections.iter().enumerate() {
            let mut non_air = false;
            for &id in sec.iter() {
                let is_air = flags_table
                    .get(id as usize)
                    .map(|f| f.is_air)
                    .unwrap_or(id == 0);
                if !is_air {
                    non_air = true;
                    break;
                }
            }
            sec_has_non_air[s] = non_air;
        }

        for z in 0..16usize {
            for x in 0..16usize {
                let col = (z << 4) | x;
                let mut found_ws = false;
                let mut found_of = false;
                let mut found_mb = false;
                let mut found_mbnl = false;

                for s in (0..sec_count).rev() {
                    if !sec_has_non_air[s] {
                        continue;
                    }
                    let sec = &sections[s];
                    for ly in (0..16usize).rev() {
                        let by = min_y + (s * 16 + ly) as i32;
                        let id = sec[block_index(x, ly, z)];
                        let f = flags_table.get(id as usize).copied().unwrap_or(BlockFlags {
                            is_air: id == 0,
                            blocks_motion: id != 0,
                            ..BlockFlags::default()
                        });
                        if !found_ws && !f.is_air {
                            ws[col] = by + 1;
                            found_ws = true;
                        }
                        if !found_of && f.blocks_motion {
                            of[col] = by + 1;
                            found_of = true;
                        }
                        if !found_mb && (f.blocks_motion || f.is_fluid) {
                            mb[col] = by + 1;
                            found_mb = true;
                        }
                        if !found_mbnl && ((f.blocks_motion && !f.is_leaf) || f.is_fluid) {
                            mbnl[col] = by + 1;
                            found_mbnl = true;
                        }
                        if found_ws && found_of && found_mb && found_mbnl {
                            break;
                        }
                    }
                    if found_ws && found_of && found_mb && found_mbnl {
                        break;
                    }
                }
            }
        }

        Self {
            min_y,
            world_surface: ws,
            ocean_floor: of,
            motion_blocking: mb,
            motion_blocking_no_leaves: mbnl,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn single_value_section_uses_zero_bits() {
        let blocks = [0u32; SECTION_BLOCKS];
        let flags = [BlockFlags {
            is_air: true,
            ..BlockFlags::default()
        }];
        let packed = pack_section(&blocks, &flags, 15);
        assert_eq!(packed.bits_per_entry, 0);
        assert_eq!(packed.non_empty_count, 0);
        assert_eq!(packed.palette, vec![0]);
        assert!(packed.data.is_empty());
    }

    #[test]
    fn two_value_section_packs_with_4_bits_and_counts() {
        let mut blocks = [0u32; SECTION_BLOCKS];
        blocks[0] = 1;
        blocks[17] = 2;
        let flags = [
            BlockFlags {
                is_air: true,
                ..BlockFlags::default()
            },
            BlockFlags {
                blocks_motion: true,
                ..BlockFlags::default()
            },
            BlockFlags {
                is_fluid: true,
                is_ticking_fluid: true,
                ..BlockFlags::default()
            },
        ];
        let packed = pack_section(&blocks, &flags, 15);
        assert_eq!(packed.bits_per_entry, 4);
        assert_eq!(packed.non_empty_count, 2);
        assert_eq!(packed.fluid_count, 1);
        assert_eq!(packed.ticking_fluid_count, 1);
        assert_eq!(packed.data.len(), 256);
    }

    #[test]
    fn heightmaps_distinguish_leaves_and_fluid() {
        let mut sec = [0u32; SECTION_BLOCKS];
        sec[block_index(2, 1, 3)] = 1;
        sec[block_index(2, 4, 3)] = 2;
        sec[block_index(2, 8, 3)] = 3;
        let flags = [
            BlockFlags {
                is_air: true,
                ..BlockFlags::default()
            },
            BlockFlags {
                blocks_motion: true,
                ..BlockFlags::default()
            },
            BlockFlags {
                is_fluid: true,
                ..BlockFlags::default()
            },
            BlockFlags {
                blocks_motion: true,
                is_leaf: true,
                ..BlockFlags::default()
            },
        ];
        let hm = HeightmapSet::compute_from_sections(&[sec], 0, &flags);
        let col = (3 << 4) | 2;
        assert_eq!(hm.world_surface[col], 9);
        assert_eq!(hm.ocean_floor[col], 9);
        assert_eq!(hm.motion_blocking[col], 9);
        assert_eq!(hm.motion_blocking_no_leaves[col], 5);
    }
}
