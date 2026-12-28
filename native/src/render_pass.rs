//! Native render-pass draw list layout. Rust builds and sorts the draw list; Java replays it into
//! the active RenderPearl pass with the Rust-selected layer pipeline.

/// Stable C layout for one terrain draw. Java reads fields at fixed byte offsets.
#[repr(C)]
#[derive(Clone, Copy, Default)]
pub struct GpuDraw {
    pub layer: i32,
    pub _pad: i32,
    pub resource_id: u64,
    pub index_count: i32,
    pub quad_count: i32,
    pub section_x: i32,
    pub section_y: i32,
    pub section_z: i32,
    pub buffer_start_offset: i32,
    pub baked_buffer_offset: i32,
    pub visibility: f32,
    pub _trailing_pad: i32,
}

impl GpuDraw {
    #[inline]
    pub fn distance_sq(&self, cam: (f64, f64, f64)) -> f64 {
        let cx = self.section_x as f64 + 8.0 - cam.0;
        let cy = self.section_y as f64 + 8.0 - cam.1;
        let cz = self.section_z as f64 + 8.0 - cam.2;
        cx * cx + cy * cy + cz * cz
    }
}

pub const INDEX_PER_QUAD: i32 = 6;
