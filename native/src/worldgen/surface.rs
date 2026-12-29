#[derive(Clone, Copy, Debug)]
pub struct SurfaceContext {
    pub block_x: i32,
    pub block_y: i32,
    pub block_z: i32,
    pub solid_above_depth: i32,
    pub solid_below_depth: i32,
    pub fluid_height: i32,
    pub biome_id: u32,
    pub gradient_x: i32,
    pub gradient_z: i32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SurfaceOp {
    Block(u32),
    JumpIfBiomeNot { biome_id: u32, target: usize },
    JumpIfYBelow { min_y: i32, target: usize },
    JumpIfYAbove { max_y: i32, target: usize },
    JumpIfDepthAbove { max_depth: i32, target: usize },
    JumpIfBelowFluid { target: usize },
    JumpIfSteepBelow { min_grad_sq: i32, target: usize },
    Jump(usize),
    ReturnNone,
}

#[derive(Clone, Debug, Default)]
pub struct SurfaceProgram {
    pub ops: Vec<SurfaceOp>,
}

impl SurfaceProgram {
    pub fn evaluate(&self, ctx: &SurfaceContext) -> Option<u32> {
        let mut pc = 0usize;
        while pc < self.ops.len() {
            match self.ops[pc] {
                SurfaceOp::Block(id) => return Some(id),
                SurfaceOp::ReturnNone => return None,
                SurfaceOp::Jump(target) => pc = target,
                SurfaceOp::JumpIfBiomeNot { biome_id, target } => {
                    pc = if ctx.biome_id != biome_id {
                        target
                    } else {
                        pc + 1
                    };
                }
                SurfaceOp::JumpIfYBelow { min_y, target } => {
                    pc = if ctx.block_y < min_y { target } else { pc + 1 };
                }
                SurfaceOp::JumpIfYAbove { max_y, target } => {
                    pc = if ctx.block_y > max_y { target } else { pc + 1 };
                }
                SurfaceOp::JumpIfDepthAbove { max_depth, target } => {
                    pc = if ctx.solid_above_depth > max_depth {
                        target
                    } else {
                        pc + 1
                    };
                }
                SurfaceOp::JumpIfBelowFluid { target } => {
                    pc = if ctx.block_y < ctx.fluid_height {
                        target
                    } else {
                        pc + 1
                    };
                }
                SurfaceOp::JumpIfSteepBelow {
                    min_grad_sq,
                    target,
                } => {
                    let sq = ctx.gradient_x * ctx.gradient_x + ctx.gradient_z * ctx.gradient_z;
                    pc = if sq < min_grad_sq { target } else { pc + 1 };
                }
            }
        }
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn surface_vm_applies_grass_dirt_stone_layers() {
        const GRASS: u32 = 1;
        const DIRT: u32 = 2;
        const STONE: u32 = 3;

        let prog = SurfaceProgram {
            ops: vec![
                SurfaceOp::JumpIfDepthAbove {
                    max_depth: 1,
                    target: 3,
                },
                SurfaceOp::JumpIfBelowFluid { target: 3 },
                SurfaceOp::Block(GRASS),
                SurfaceOp::JumpIfDepthAbove {
                    max_depth: 4,
                    target: 5,
                },
                SurfaceOp::Block(DIRT),
                SurfaceOp::Block(STONE),
            ],
        };

        let top = SurfaceContext {
            block_x: 0,
            block_y: 70,
            block_z: 0,
            solid_above_depth: 1,
            solid_below_depth: 64,
            fluid_height: 63,
            biome_id: 0,
            gradient_x: 0,
            gradient_z: 0,
        };
        assert_eq!(prog.evaluate(&top), Some(GRASS));

        let mid = SurfaceContext {
            solid_above_depth: 3,
            ..top
        };
        assert_eq!(prog.evaluate(&mid), Some(DIRT));

        let deep = SurfaceContext {
            solid_above_depth: 8,
            ..top
        };
        assert_eq!(prog.evaluate(&deep), Some(STONE));
    }
}
