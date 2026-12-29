use super::aquifer::{AquiferConfig, CELL_AIR, CELL_SOLID};
use super::density::{
    BinaryOp, DensityBuffer, DensityNode, DensityProgram, DensityVolume, RoundMode, UnaryOp,
};
use super::noise::{NoiseLayer, NoiseStack, PerlinNoise};
use super::rng::XoroshiroRandomSource;
use super::section::{block_index, pack_section, BlockFlags, HeightmapSet, SECTION_BLOCKS};
use super::surface::{SurfaceContext, SurfaceOp, SurfaceProgram};

pub const NOISE_LAYER_STRIDE_F64: usize = 5;
pub const NODE_STRIDE_F32: usize = 8;
pub const SURFACE_OP_STRIDE_I32: usize = 3;
pub const BLOCK_FLAG_STRIDE_U8: usize = 6;

pub const OP_CONSTANT: u32 = 0;
pub const OP_Y_GRADIENT: u32 = 1;
pub const OP_UNARY: u32 = 2;
pub const OP_BINARY: u32 = 3;
pub const OP_CLAMP: u32 = 4;
pub const OP_LERP: u32 = 5;
pub const OP_DISTANCE_TO_POINT: u32 = 6;
pub const OP_NOISE: u32 = 7;
pub const OP_SHIFT_NOISE: u32 = 8;
pub const OP_RANGE_CHOICE: u32 = 9;
pub const OP_POW: u32 = 10;
pub const OP_ROUND: u32 = 11;
pub const OP_SLICE: u32 = 12;
pub const OP_BLEND_DENSITY: u32 = 13;
pub const OP_END_ISLAND: u32 = 14;
pub const OP_NOISE_TRANSPOSED: u32 = 15;

pub const SOP_BLOCK: i32 = 0;
pub const SOP_JUMP_IF_BIOME_NOT: i32 = 1;
pub const SOP_JUMP_IF_Y_BELOW: i32 = 2;
pub const SOP_JUMP_IF_Y_ABOVE: i32 = 3;
pub const SOP_JUMP_IF_DEPTH_ABOVE: i32 = 4;
pub const SOP_JUMP_IF_BELOW_FLUID: i32 = 5;
pub const SOP_JUMP_IF_STEEP_BELOW: i32 = 6;
pub const SOP_JUMP: i32 = 7;
pub const SOP_RETURN_NONE: i32 = 8;

pub fn decode_noise_stacks(
    stack_layer_counts: &[u32],
    layers_f64: &[f64],
) -> Option<Vec<NoiseStack>> {
    let mut stacks = Vec::with_capacity(stack_layer_counts.len());
    let mut cursor = 0usize;
    for &count in stack_layer_counts {
        let n = count as usize;
        let needed = cursor.checked_add(n.checked_mul(NOISE_LAYER_STRIDE_F64)?)?;
        if needed > layers_f64.len() {
            return None;
        }
        let mut layers = Vec::with_capacity(n);
        for _ in 0..n {
            let stack_lo = layers_f64[cursor].to_bits();
            let stack_hi = layers_f64[cursor + 1].to_bits();
            let frequency = layers_f64[cursor + 2];
            let amplitude = layers_f64[cursor + 3] as f32;
            let offset_scale = layers_f64[cursor + 4];
            let mut rng = XoroshiroRandomSource::from_parts(stack_lo, stack_hi);
            let noise = if offset_scale > 0.0 {
                PerlinNoise::with_offset_scale(&mut rng, offset_scale)
            } else {
                PerlinNoise::new(&mut rng)
            };
            layers.push(NoiseLayer {
                noise,
                frequency,
                amplitude,
            });
            cursor += NOISE_LAYER_STRIDE_F64;
        }
        stacks.push(NoiseStack::new(layers));
    }
    Some(stacks)
}

pub fn decode_density_program_full(
    noises: Vec<NoiseStack>,
    raw_nodes: &[f32],
    node_count: usize,
) -> Option<DensityProgram> {
    if raw_nodes.len() < node_count.checked_mul(NODE_STRIDE_F32)? {
        return None;
    }
    let noise_len = noises.len();
    let mut nodes = Vec::with_capacity(node_count);
    for i in 0..node_count {
        let b = i * NODE_STRIDE_F32;
        let op = raw_nodes[b] as u32;
        let node = match op {
            OP_CONSTANT => DensityNode::Constant(raw_nodes[b + 1]),
            OP_Y_GRADIENT => DensityNode::YGradient {
                from_y: raw_nodes[b + 1] as i32,
                to_y: raw_nodes[b + 2] as i32,
                from_value: raw_nodes[b + 3],
                to_value: raw_nodes[b + 4],
            },
            OP_UNARY => {
                let uop = match raw_nodes[b + 1] as u32 {
                    0 => UnaryOp::Abs,
                    1 => UnaryOp::Square,
                    2 => UnaryOp::Cube,
                    3 => UnaryOp::HalfNegative,
                    4 => UnaryOp::QuarterNegative,
                    5 => UnaryOp::Squeeze,
                    6 => UnaryOp::Invert,
                    _ => return None,
                };
                let input = raw_nodes[b + 2] as usize;
                if input >= i {
                    return None;
                }
                DensityNode::Unary { op: uop, input }
            }
            OP_BINARY => {
                let bop = match raw_nodes[b + 1] as u32 {
                    0 => BinaryOp::Add,
                    1 => BinaryOp::Mul,
                    2 => BinaryOp::Min,
                    3 => BinaryOp::Max,
                    _ => return None,
                };
                let left = raw_nodes[b + 2] as usize;
                let right = raw_nodes[b + 3] as usize;
                if left >= i || right >= i {
                    return None;
                }
                DensityNode::Binary {
                    op: bop,
                    left,
                    right,
                }
            }
            OP_CLAMP => {
                let input = raw_nodes[b + 1] as usize;
                if input >= i {
                    return None;
                }
                DensityNode::Clamp {
                    input,
                    min: raw_nodes[b + 2],
                    max: raw_nodes[b + 3],
                }
            }
            OP_LERP => {
                let alpha = raw_nodes[b + 1] as usize;
                let a = raw_nodes[b + 2] as usize;
                let bv = raw_nodes[b + 3] as usize;
                if alpha >= i || a >= i || bv >= i {
                    return None;
                }
                DensityNode::Lerp { alpha, a, b: bv }
            }
            OP_DISTANCE_TO_POINT => DensityNode::DistanceToPoint {
                x: raw_nodes[b + 1],
                y: raw_nodes[b + 2],
                z: raw_nodes[b + 3],
            },
            OP_NOISE => {
                let stack_index = raw_nodes[b + 1] as usize;
                if stack_index >= noise_len {
                    return None;
                }
                DensityNode::Noise {
                    stack_index,
                    xz_scale: raw_nodes[b + 2] as f64,
                    y_scale: raw_nodes[b + 3] as f64,
                    amplitude: raw_nodes[b + 4],
                }
            }
            OP_SHIFT_NOISE => {
                let stack_index = raw_nodes[b + 1] as usize;
                let shift_x = raw_nodes[b + 2] as usize;
                let shift_y = raw_nodes[b + 3] as usize;
                let shift_z = raw_nodes[b + 4] as usize;
                if stack_index >= noise_len || shift_x >= i || shift_y >= i || shift_z >= i {
                    return None;
                }
                DensityNode::ShiftNoise {
                    stack_index,
                    shift_x,
                    shift_y,
                    shift_z,
                    xz_scale: raw_nodes[b + 5] as f64,
                    y_scale: raw_nodes[b + 6] as f64,
                    amplitude: raw_nodes[b + 7],
                }
            }
            OP_RANGE_CHOICE => {
                let input = raw_nodes[b + 1] as usize;
                let in_range = raw_nodes[b + 4] as usize;
                let out_of_range = raw_nodes[b + 5] as usize;
                if input >= i || in_range >= i || out_of_range >= i {
                    return None;
                }
                DensityNode::RangeChoice {
                    input,
                    min_inclusive: raw_nodes[b + 2],
                    max_exclusive: raw_nodes[b + 3],
                    in_range,
                    out_of_range,
                }
            }
            OP_POW => {
                let base = raw_nodes[b + 1] as usize;
                if base >= i {
                    return None;
                }
                DensityNode::Pow {
                    base,
                    exponent: raw_nodes[b + 2],
                }
            }
            OP_ROUND => {
                let mode = match raw_nodes[b + 1] as u32 {
                    0 => RoundMode::Floor,
                    1 => RoundMode::Ceil,
                    2 => RoundMode::Round,
                    _ => return None,
                };
                let input = raw_nodes[b + 2] as usize;
                if input >= i {
                    return None;
                }
                DensityNode::Round { mode, input }
            }
            OP_SLICE => {
                let input = raw_nodes[b + 1] as usize;
                if input >= i {
                    return None;
                }
                DensityNode::Slice {
                    input,
                    y_index: raw_nodes[b + 2] as usize,
                }
            }
            OP_BLEND_DENSITY => {
                let input = raw_nodes[b + 1] as usize;
                let alpha = raw_nodes[b + 2] as usize;
                if input >= i || alpha >= i {
                    return None;
                }
                DensityNode::BlendDensity { input, alpha }
            }
            OP_NOISE_TRANSPOSED => {
                let stack_index = raw_nodes[b + 1] as usize;
                if stack_index >= noise_len {
                    return None;
                }
                DensityNode::NoiseTransposed {
                    stack_index,
                    xz_scale: raw_nodes[b + 2] as f64,
                    amplitude: raw_nodes[b + 3],
                }
            }
            OP_END_ISLAND => {
                let lo = raw_nodes[b + 1].to_bits() as u64;
                let hi = raw_nodes[b + 2].to_bits() as u64;
                DensityNode::EndIsland {
                    seed: (lo | (hi << 32)) as i64,
                }
            }
            _ => return None,
        };
        nodes.push(node);
    }
    Some(DensityProgram { noises, nodes })
}

pub fn decode_surface_program(raw_ops: &[i32], op_count: usize) -> Option<SurfaceProgram> {
    if raw_ops.len() < op_count.checked_mul(SURFACE_OP_STRIDE_I32)? {
        return None;
    }
    let mut ops = Vec::with_capacity(op_count);
    for i in 0..op_count {
        let b = i * SURFACE_OP_STRIDE_I32;
        let opcode = raw_ops[b];
        let a = raw_ops[b + 1];
        let c = raw_ops[b + 2];
        let op = match opcode {
            SOP_BLOCK => SurfaceOp::Block(a as u32),
            SOP_JUMP_IF_BIOME_NOT => SurfaceOp::JumpIfBiomeNot {
                biome_id: a as u32,
                target: c as usize,
            },
            SOP_JUMP_IF_Y_BELOW => SurfaceOp::JumpIfYBelow {
                min_y: a,
                target: c as usize,
            },
            SOP_JUMP_IF_Y_ABOVE => SurfaceOp::JumpIfYAbove {
                max_y: a,
                target: c as usize,
            },
            SOP_JUMP_IF_DEPTH_ABOVE => SurfaceOp::JumpIfDepthAbove {
                max_depth: a,
                target: c as usize,
            },
            SOP_JUMP_IF_BELOW_FLUID => SurfaceOp::JumpIfBelowFluid { target: a as usize },
            SOP_JUMP_IF_STEEP_BELOW => SurfaceOp::JumpIfSteepBelow {
                min_grad_sq: a,
                target: c as usize,
            },
            SOP_JUMP => SurfaceOp::Jump(a as usize),
            SOP_RETURN_NONE => SurfaceOp::ReturnNone,
            _ => return None,
        };
        ops.push(op);
    }
    Some(SurfaceProgram { ops })
}

pub fn decode_block_flags(raw_flags: &[u8], count: usize) -> Option<Vec<BlockFlags>> {
    if raw_flags.len() < count.checked_mul(BLOCK_FLAG_STRIDE_U8)? {
        return None;
    }
    let mut out = Vec::with_capacity(count);
    for i in 0..count {
        let b = i * BLOCK_FLAG_STRIDE_U8;
        out.push(BlockFlags {
            is_air: raw_flags[b] != 0,
            is_fluid: raw_flags[b + 1] != 0,
            is_ticking_block: raw_flags[b + 2] != 0,
            is_ticking_fluid: raw_flags[b + 3] != 0,
            blocks_motion: raw_flags[b + 4] != 0,
            is_leaf: raw_flags[b + 5] != 0,
        });
    }
    Some(out)
}

#[allow(clippy::too_many_arguments)]
pub fn build_terrain_chunk(
    program: &DensityProgram,
    final_density_root: usize,
    surface: &SurfaceProgram,
    aquifer: &AquiferConfig,
    flags_table: &[BlockFlags],
    default_block_id: u32,
    sections_count: usize,
    chunk_min_x: i32,
    min_y: i32,
    chunk_min_z: i32,
    out_blocks: &mut [u32],
    out_counters: &mut [u16],
    out_heightmaps: &mut [i32],
) -> bool {
    let height = sections_count * 16;
    if final_density_root >= program.nodes.len()
        || sections_count == 0
        || out_blocks.len() < sections_count * SECTION_BLOCKS
        || out_counters.len() < sections_count * 4
        || out_heightmaps.len() < 256 * 4
    {
        return false;
    }

    thread_local! {
        static SCRATCH: std::cell::RefCell<(Vec<DensityBuffer>, Vec<[u32; SECTION_BLOCKS]>)> =
            const { std::cell::RefCell::new((Vec::new(), Vec::new())) };
    }

    let vol = DensityVolume::new(16, height, 16, chunk_min_x, min_y, chunk_min_z);
    SCRATCH.with(|cell| {
        let mut guard = cell.borrow_mut();
        let (ref mut pool, ref mut sections) = *guard;
        program.eval_volume(&vol, final_density_root, pool);
        let density = &pool[final_density_root].data;

        if sections.len() < sections_count {
            sections.resize(sections_count, [CELL_AIR; SECTION_BLOCKS]);
        }
        let sec_slice = &mut sections[..sections_count];
        for ix in 0..16usize {
            let bx = chunk_min_x + ix as i32;
            for iz in 0..16usize {
                let bz = chunk_min_z + iz as i32;
                let mut solid_depth = 0i32;
                for iy in (0..height).rev() {
                    let by = min_y + iy as i32;
                    let d = density[vol.index_unchecked(ix, iy, iz)];
                    let cell_val = aquifer.compute_substance_disabled(by, d);
                    let final_id = if cell_val == CELL_SOLID {
                        solid_depth += 1;
                        let ctx = SurfaceContext {
                            block_x: bx,
                            block_y: by,
                            block_z: bz,
                            solid_above_depth: solid_depth,
                            solid_below_depth: iy as i32,
                            fluid_height: aquifer.sea_level,
                            biome_id: 0,
                            gradient_x: 0,
                            gradient_z: 0,
                        };
                        surface.evaluate(&ctx).unwrap_or(default_block_id)
                    } else {
                        solid_depth = 0;
                        cell_val
                    };
                    sec_slice[iy >> 4][block_index(ix, iy & 15, iz)] = final_id;
                }
            }
        }

        for (s, sec) in sec_slice.iter().enumerate() {
            let dst = &mut out_blocks[s * SECTION_BLOCKS..(s + 1) * SECTION_BLOCKS];
            dst.copy_from_slice(sec);
            let packed = pack_section(sec, flags_table, 15);
            let cb = s * 4;
            out_counters[cb] = packed.non_empty_count;
            out_counters[cb + 1] = packed.fluid_count;
            out_counters[cb + 2] = packed.ticking_block_count;
            out_counters[cb + 3] = packed.ticking_fluid_count;
        }

        let hm: HeightmapSet = HeightmapSet::compute_from_sections(sec_slice, min_y, flags_table);
        out_heightmaps[0..256].copy_from_slice(&hm.world_surface);
        out_heightmaps[256..512].copy_from_slice(&hm.ocean_floor);
        out_heightmaps[512..768].copy_from_slice(&hm.motion_blocking);
        out_heightmaps[768..1024].copy_from_slice(&hm.motion_blocking_no_leaves);
    });
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn terrain_plan_generates_surface_counters_and_heightmaps() {
        const AIR: u32 = 0;
        const STONE: u32 = 1;
        const GRASS: u32 = 2;
        const WATER: u32 = 3;

        let raw_nodes: [f32; NODE_STRIDE_F32] =
            [OP_Y_GRADIENT as f32, 0.0, 15.0, 1.0, -1.0, 0.0, 0.0, 0.0];
        let program = decode_density_program_full(Vec::new(), &raw_nodes, 1).unwrap();
        let raw_ops: [i32; SURFACE_OP_STRIDE_I32 * 3] = [
            SOP_JUMP_IF_DEPTH_ABOVE,
            1,
            2,
            SOP_BLOCK,
            GRASS as i32,
            0,
            SOP_BLOCK,
            STONE as i32,
            0,
        ];
        let surface = decode_surface_program(&raw_ops, 3).unwrap();
        let flags = vec![
            BlockFlags {
                is_air: true,
                ..BlockFlags::default()
            },
            BlockFlags {
                blocks_motion: true,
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
        let aq = AquiferConfig {
            sea_level: 4,
            lava_level: -54,
            water_state_id: WATER,
            lava_state_id: STONE,
            fluids_enabled: true,
        };
        let mut blocks = vec![AIR; SECTION_BLOCKS];
        let mut counters = vec![0u16; 4];
        let mut heightmaps = vec![0i32; 1024];

        let ok = build_terrain_chunk(
            &program,
            0,
            &surface,
            &aq,
            &flags,
            STONE,
            1,
            0,
            0,
            0,
            &mut blocks,
            &mut counters,
            &mut heightmaps,
        );
        assert!(ok);
        assert_eq!(blocks[block_index(0, 0, 0)], STONE);
        assert_eq!(blocks[block_index(0, 7, 0)], GRASS);
        assert_eq!(blocks[block_index(0, 8, 0)], AIR);
        assert!(counters[0] > 0);
        assert_eq!(heightmaps[0], 8);
    }
}
