//! Terrain shader/pipeline selection owned by the Rust renderer.
//!
//! Minecraft 26.4.1 uses RenderPearl pipelines whose terrain vertex/fragment programs decode the
//! buffer format produced by [`crate::mesh`]. Rust chooses the layer pipeline (solid, cutout,
//! translucent) and the per-layer render state; Java only resolves the selected layer to the
//! already compiled Minecraft pipeline and binds it to the current RenderPearl pass.

pub const LAYER_SOLID: u8 = 0;
pub const LAYER_CUTOUT: u8 = 1;
pub const LAYER_TRANSLUCENT: u8 = 2;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PipelineSelection {
    pub layer: u8,
    pub translucent: bool,
    pub sorted_back_to_front: bool,
}

pub fn select(layer: u8) -> Option<PipelineSelection> {
    match layer {
        LAYER_SOLID => Some(PipelineSelection {
            layer,
            translucent: false,
            sorted_back_to_front: false,
        }),
        LAYER_CUTOUT => Some(PipelineSelection {
            layer,
            translucent: false,
            sorted_back_to_front: false,
        }),
        LAYER_TRANSLUCENT => Some(PipelineSelection {
            layer,
            translucent: true,
            sorted_back_to_front: true,
        }),
        _ => None,
    }
}

#[allow(dead_code)]
pub fn pipeline_variant_name(layer: u8) -> &'static str {
    match layer {
        LAYER_SOLID => "solid",
        LAYER_CUTOUT => "cutout",
        LAYER_TRANSLUCENT => "translucent",
        _ => "unknown",
    }
}
