//! Rust section mesher. Java only extracts primitive Minecraft data (block/fluid ids, light,
//! tint, solidity and model quad templates). Face culling, ambient occlusion, smooth lighting,
//! tint, vertex/index record packing, baked-quad deduplication and visibility resolution happen
//! here, producing the exact Minecraft 26.4.1 terrain buffer format consumed by `terrain.vsh`.

use std::collections::HashMap;
use std::sync::Arc;

use crate::section::{LayerMesh, SectionMesh, LAYERS};
use crate::shaders;
use crate::visibility::{mask_from_solid, side_index};

pub const MODEL_META_STRIDE: usize = 5;
pub const FACE_SIZE: usize = 32;
pub const BAKED_FACE_SIZE: usize = 128;
pub const BAKED_VERTEX_SIZE: usize = 32;
pub const TEXEL_SIZE: usize = 16;
pub const MAX_VERTICES: u32 = 16_777_215;

#[derive(Clone)]
pub struct QuadTemplate {
    pub pos: [[f32; 3]; 4],
    pub uv: [i64; 4],
    pub dir: u8,
    pub layer: u8,
    pub tint_index: i32,
    pub light_emission: u8,
    pub ao: bool,
}

#[derive(Clone)]
pub struct Model {
    pub quads: Vec<QuadTemplate>,
}

#[derive(Clone)]
pub struct FluidModel {
    pub layer: u8,
    pub color_argb: u32,
    pub top_rect: [f32; 4],
    pub side_rect: [f32; 4],
}

#[derive(Default)]
pub struct ModelStore {
    pub models: HashMap<u32, Arc<Model>>,
    pub fluids: HashMap<u32, FluidModel>,
}

impl ModelStore {
    pub fn snapshot(&self) -> (HashMap<u32, Arc<Model>>, HashMap<u32, FluidModel>) {
        (self.models.clone(), self.fluids.clone())
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Hash)]
struct QuadKey {
    pos_bits: [u32; 12],
    uv: [i64; 4],
}

impl QuadKey {
    fn from_quad(q: &QuadTemplate) -> Self {
        let mut pos_bits = [0u32; 12];
        for i in 0..4 {
            pos_bits[i * 3] = q.pos[i][0].to_bits();
            pos_bits[i * 3 + 1] = q.pos[i][1].to_bits();
            pos_bits[i * 3 + 2] = q.pos[i][2].to_bits();
        }
        QuadKey {
            pos_bits,
            uv: q.uv,
        }
    }
}

struct FaceRec {
    pos_packed: u32,
    color_argb: u32,
    brightness: u32,
    light: u64,
    baked_index: u32,
}

#[derive(Default)]
struct BuiltLayer {
    faces: Vec<FaceRec>,
    templates: Vec<QuadTemplate>,
    template_index: HashMap<QuadKey, u32>,
}

impl BuiltLayer {
    fn template_id(&mut self, quad: &QuadTemplate) -> u32 {
        let key = QuadKey::from_quad(quad);
        if let Some(&id) = self.template_index.get(&key) {
            return id;
        }
        let id = self.templates.len() as u32;
        self.templates.push(quad.clone());
        self.template_index.insert(key, id);
        id
    }
}

#[inline]
fn pack_position_channel(value: f32) -> u32 {
    (((value * 15.0).round() as i32 + 7) & 0xFF) as u32
}

#[inline]
fn pack_position(x: f32, y: f32, z: f32) -> u32 {
    pack_position_channel(x) | (pack_position_channel(y) << 8) | (pack_position_channel(z) << 16)
}

const NORMAL: [(i32, i32, i32); 6] = [
    (0, -1, 0), // DOWN
    (0, 1, 0),  // UP
    (0, 0, -1), // NORTH
    (0, 0, 1),  // SOUTH
    (-1, 0, 0), // WEST
    (1, 0, 0),  // EAST
];

const SHADE: [f32; 6] = [0.5, 1.0, 0.8, 0.8, 0.6, 0.6];
const TANGENT_AXES: [[usize; 2]; 6] = [[0, 2], [0, 2], [0, 1], [0, 1], [1, 2], [1, 2]];

#[inline]
fn clamp_grid(v: i32) -> i32 {
    v.clamp(-1, 16)
}

#[inline]
fn light_at(light: &[u16], x: i32, y: i32, z: i32) -> (u32, u32) {
    let value = light[side_index(clamp_grid(x), clamp_grid(y), clamp_grid(z))];
    ((value & 0xFF) as u32, ((value >> 8) & 0xFF) as u32)
}

#[inline]
fn solid_at(solid: &[u8], x: i32, y: i32, z: i32) -> bool {
    solid[side_index(clamp_grid(x), clamp_grid(y), clamp_grid(z))] != 0
}

#[inline]
fn cell_index(x: i32, y: i32, z: i32) -> usize {
    (y as usize) * 256 + (z as usize) * 16 + (x as usize)
}

struct Context<'a> {
    models: &'a HashMap<u32, Arc<Model>>,
    fluids: &'a HashMap<u32, FluidModel>,
    model_ids: &'a [u32],
    fluid_ids: &'a [u32],
    fluid_colors: &'a [u32],
    heights: &'a [u8],
    solid: &'a [u8],
    light: &'a [u16],
    tints: &'a [u32],
    offsets: Option<&'a [f32]>,
    cull_mask: Option<&'a [u8]>,
}

impl<'a> Context<'a> {
    fn quad_light_and_brightness(
        &self,
        quad: &QuadTemplate,
        x: i32,
        y: i32,
        z: i32,
    ) -> (u64, u32) {
        let dir = quad.dir;
        let mut light_packed = 0u64;
        let mut brightness_packed = 0u32;
        let (shade, base_dx, base_dy, base_dz, axes) = if dir < 6 {
            let n = NORMAL[dir as usize];
            (SHADE[dir as usize], n.0, n.1, n.2, TANGENT_AXES[dir as usize])
        } else {
            (1.0, 0, 0, 0, [0, 2])
        };
        for corner in 0..4 {
            let local = quad.pos[corner];
            let off1 = if local[axes[0]] >= 0.5 { 1 } else { -1 };
            let off2 = if local[axes[1]] >= 0.5 { 1 } else { -1 };
            let mut d1 = [0i32; 3];
            let mut d2 = [0i32; 3];
            d1[axes[0]] = off1;
            d2[axes[1]] = off2;
            let bx = x + base_dx;
            let by = y + base_dy;
            let bz = z + base_dz;
            let s1 = (bx + d1[0], by + d1[1], bz + d1[2]);
            let s2 = (bx + d2[0], by + d2[1], bz + d2[2]);
            let sc = (
                bx + d1[0] + d2[0],
                by + d1[1] + d2[1],
                bz + d1[2] + d2[2],
            );
            let o1 = solid_at(self.solid, s1.0, s1.1, s1.2);
            let o2 = solid_at(self.solid, s2.0, s2.1, s2.2);
            let oc = solid_at(self.solid, sc.0, sc.1, sc.2);
            let ao = if !quad.ao {
                1.0f32
            } else if o1 && o2 {
                0.25f32
            } else {
                1.0 - 0.25 * (o1 as i32 + o2 as i32 + oc as i32) as f32
            };
            let (mut sky, mut block) = light_at(self.light, bx, by, bz);
            if quad.ao {
                let (s1_sky, s1_block) = light_at(self.light, s1.0, s1.1, s1.2);
                let (s2_sky, s2_block) = light_at(self.light, s2.0, s2.1, s2.2);
                let (c_sky, c_block) = light_at(self.light, sc.0, sc.1, sc.2);
                sky = (sky + s1_sky + s2_sky + c_sky + 2) / 4;
                block = (block + s1_block + s2_block + c_block + 2) / 4;
            }
            let emission = quad.light_emission as u32;
            if emission > 0 {
                block = block.max(emission);
            }
            let sky = sky.min(15);
            let block = block.min(15);
            let coord16 = ((block << 4) | (sky << 12)) as u64;
            light_packed |= (coord16 & 0xFFFF) << (16 * corner);
            let bright = ((shade * ao).clamp(0.0, 1.0) * 255.0).round() as u32;
            brightness_packed |= (bright & 0xFF) << (8 * corner);
        }
        (light_packed, brightness_packed)
    }

    fn tint_color(&self, cell: usize, tint_index: i32) -> u32 {
        if tint_index < 0 {
            return 0xFFFF_FFFF;
        }
        let idx = (tint_index as usize).min(2);
        let value = self.tints.get(cell * 3 + idx).copied().unwrap_or(0xFFFF_FFFF);
        if value == 0 {
            0xFFFF_FFFF
        } else {
            value
        }
    }

    fn emit_block_quad(
        &self,
        layers: &mut [BuiltLayer; LAYERS],
        cell: usize,
        x: i32,
        y: i32,
        z: i32,
        quad: &QuadTemplate,
    ) -> Result<(), String> {
        let layer = quad.layer as usize;
        if layer >= LAYERS {
            return Err(format!("quad has invalid layer {}", quad.layer));
        }
        if quad.dir < 6 {
            if let Some(mask) = self.cull_mask {
                if (mask[cell] & (1u8 << quad.dir)) == 0 {
                    return Ok(());
                }
            } else {
                let n = NORMAL[quad.dir as usize];
                if solid_at(self.solid, x + n.0, y + n.1, z + n.2) {
                    return Ok(());
                }
            }
        }
        let (light, brightness) = self.quad_light_and_brightness(quad, x, y, z);
        let color = self.tint_color(cell, quad.tint_index);
        let (ox, oy, oz) = if let Some(offsets) = self.offsets {
            let base = cell * 3;
            (offsets[base], offsets[base + 1], offsets[base + 2])
        } else {
            (0.0, 0.0, 0.0)
        };
        let built = &mut layers[layer];
        let baked = built.template_id(quad);
        built.faces.push(FaceRec {
            pos_packed: pack_position(x as f32 + ox, y as f32 + oy, z as f32 + oz),
            color_argb: color,
            brightness,
            light,
            baked_index: baked,
        });
        if built.faces.len() as u32 > MAX_VERTICES / 4 {
            return Err("section has too many quads".to_string());
        }
        Ok(())
    }

    fn emit_fluid_quad(
        &self,
        layers: &mut [BuiltLayer; LAYERS],
        layer: u8,
        dir: u8,
        pos: [[f32; 3]; 4],
        uv: [[f32; 2]; 4],
        color_argb: u32,
        x: i32,
        y: i32,
        z: i32,
        top_y: f32,
    ) -> Result<(), String> {
        let li = layer as usize;
        if li >= LAYERS {
            return Err(format!("fluid has invalid layer {}", layer));
        }
        let mut packed_uv = [0i64; 4];
        for i in 0..4 {
            let u = uv[i][0].to_bits() as i64;
            let v = uv[i][1].to_bits() as i64;
            packed_uv[i] = u | (v << 32);
        }
        let quad = QuadTemplate {
            pos,
            uv: packed_uv,
            dir,
            layer,
            tint_index: -1,
            light_emission: 0,
            ao: false,
        };
        // Fluid lighting uses the cell's own light and the face shade, with no AO.
        let shade = if dir < 6 { SHADE[dir as usize] } else { 1.0 };
        let (sky, block) = light_at(self.light, x, y, z);
        let coord16 = (((block.min(15)) << 4) | ((sky.min(15)) << 12)) as u64;
        let mut light_packed = 0u64;
        let mut brightness = 0u32;
        let b = ((shade.clamp(0.0, 1.0)) * 255.0).round() as u32 & 0xFF;
        for corner in 0..4 {
            light_packed |= (coord16 & 0xFFFF) << (16 * corner);
            brightness |= b << (8 * corner);
        }
        let built = &mut layers[li];
        let baked = built.template_id(&quad);
        let _ = top_y;
        built.faces.push(FaceRec {
            pos_packed: pack_position(x as f32, y as f32, z as f32),
            color_argb: if color_argb == 0 { 0xFFFF_FFFF } else { color_argb },
            brightness,
            light: light_packed,
            baked_index: baked,
        });
        Ok(())
    }

    fn fluid_height_at(&self, x: i32, y: i32, z: i32, fid: u32) -> f32 {
        if !(0..16).contains(&x) || !(0..16).contains(&y) || !(0..16).contains(&z) {
            return if solid_at(self.solid, x, y, z) { -1.0 } else { 0.0 };
        }
        let idx = cell_index(x, y, z);
        if self.fluid_ids[idx] == fid {
            if y < 15 && self.fluid_ids[idx + 256] == fid {
                return 1.0;
            }
            return (self.heights[idx] as f32 / 16.0).clamp(1.0 / 16.0, 1.0);
        }
        if !solid_at(self.solid, x, y, z) {
            0.0
        } else {
            -1.0
        }
    }

    fn avg_corner_height(&self, fid: u32, h_self: f32, h2: f32, h1: f32, cx: i32, cy: i32, cz: i32) -> f32 {
        if h1 >= 1.0 || h2 >= 1.0 {
            return 1.0;
        }
        let mut sum = 0.0f32;
        let mut weight = 0.0f32;
        let add_weighted = |s: &mut f32, w: &mut f32, h: f32| {
            if h >= 0.8 {
                *s += h * 10.0;
                *w += 10.0;
            } else if h >= 0.0 {
                *s += h;
                *w += 1.0;
            }
        };
        if h1 > 0.0 || h2 > 0.0 {
            let hc = self.fluid_height_at(cx, cy, cz, fid);
            if hc >= 1.0 {
                return 1.0;
            }
            add_weighted(&mut sum, &mut weight, hc);
        }
        add_weighted(&mut sum, &mut weight, h_self);
        add_weighted(&mut sum, &mut weight, h1);
        add_weighted(&mut sum, &mut weight, h2);
        if weight > 0.0 { sum / weight } else { h_self }
    }

    fn mesh_fluids(&self, layers: &mut [BuiltLayer; LAYERS]) -> Result<(), String> {
        for y in 0..16i32 {
            for z in 0..16i32 {
                for x in 0..16i32 {
                    let cell = cell_index(x, y, z);
                    let fid = *self.fluid_ids.get(cell).unwrap_or(&0);
                    if fid == 0 {
                        continue;
                    }
                    let Some(fm) = self.fluids.get(&fid) else {
                        continue;
                    };
                    let h_self = self.fluid_height_at(x, y, z, fid);
                    let (h_ne, h_nw, h_se, h_sw) = if h_self >= 1.0 {
                        (1.0, 1.0, 1.0, 1.0)
                    } else {
                        let h_n = self.fluid_height_at(x, y, z - 1, fid);
                        let h_s = self.fluid_height_at(x, y, z + 1, fid);
                        let h_e = self.fluid_height_at(x + 1, y, z, fid);
                        let h_w = self.fluid_height_at(x - 1, y, z, fid);
                        (
                            self.avg_corner_height(fid, h_self, h_n, h_e, x + 1, y, z - 1),
                            self.avg_corner_height(fid, h_self, h_n, h_w, x - 1, y, z - 1),
                            self.avg_corner_height(fid, h_self, h_s, h_e, x + 1, y, z + 1),
                            self.avg_corner_height(fid, h_self, h_s, h_w, x - 1, y, z + 1),
                        )
                    };
                    let cell_color = self.fluid_colors.get(cell).copied().unwrap_or(0);
                    let base_color = if cell_color == 0 { fm.color_argb } else { cell_color };
                    let color = if base_color == 0 { 0xFFFF_FFFF } else { base_color };
                    let [u0, v0, u1, v1] = fm.top_rect;
                    let above_solid = solid_at(self.solid, x, y + 1, z);
                    let above_same = y < 15 && self.fluid_ids[cell + 256] == fid;
                    let below_solid = solid_at(self.solid, x, y - 1, z);
                    let below_same = y > 0 && self.fluid_ids[cell - 256] == fid;
                    let render_down = !below_solid && !below_same;
                    let bottom_y = if render_down { 0.001 } else { 0.0 };
                    let t_nw = (h_nw - 0.001).max(0.0);
                    let t_sw = (h_sw - 0.001).max(0.0);
                    let t_se = (h_se - 0.001).max(0.0);
                    let t_ne = (h_ne - 0.001).max(0.0);
                    if !above_solid && !above_same {
                        // Vertices stay block-local [0..1]; emit_fluid_quad packs (x, y, z)
                        // into FaceRec.pos_packed (FluidRenderer.java:167-171).
                        let pos = [
                            [0.0, t_nw, 0.0],
                            [0.0, t_sw, 1.0],
                            [1.0, t_se, 1.0],
                            [1.0, t_ne, 0.0],
                        ];
                        let uv = [[u0, v0], [u0, v1], [u1, v1], [u1, v0]];
                        self.emit_fluid_quad(layers, fm.layer, 1, pos, uv, color, x, y, z, h_self)?;
                    }
                    if render_down {
                        // Match FluidRenderer.java:173-186 bottom face.
                        let pos = [
                            [0.0, bottom_y, 0.0],
                            [1.0, bottom_y, 0.0],
                            [1.0, bottom_y, 1.0],
                            [0.0, bottom_y, 1.0],
                        ];
                        let uv = [[u0, v0], [u1, v0], [u1, v1], [u0, v1]];
                        self.emit_fluid_quad(layers, fm.layer, 0, pos, uv, color, x, y, z, h_self)?;
                    }
                    let [su0, sv0, su1, sv1] = fm.side_rect;
                    let mut try_side = |dx: i32, dz: i32, dir: u8, hh0: f32, hh1: f32, pos: [[f32; 3]; 4]| -> Result<(), String> {
                        if solid_at(self.solid, x + dx, y, z + dz) {
                            return Ok(());
                        }
                        let nx = x + dx;
                        let nz = z + dz;
                        if (0..16).contains(&nx) && (0..16).contains(&nz) && self.fluid_ids[cell_index(nx, y, nz)] == fid {
                            return Ok(());
                        }
                        let span_v = sv1 - sv0;
                        let tv0 = sv0 + (1.0 - hh0) * span_v;
                        let tv1 = sv0 + (1.0 - hh1) * span_v;
                        let side_uv = [[su0, tv0], [su1, tv1], [su1, sv1], [su0, sv1]];
                        self.emit_fluid_quad(layers, fm.layer, dir, pos, side_uv, color, x, y, z, h_self)?;
                        // Match FluidRenderer.java:269-272: emit backface for underwater visibility.
                        let back_dir = match dir { 2 => 3, 3 => 2, 4 => 5, 5 => 4, _ => dir };
                        let back_pos = [pos[0], pos[3], pos[2], pos[1]];
                        let back_uv = [side_uv[0], side_uv[3], side_uv[2], side_uv[1]];
                        self.emit_fluid_quad(layers, fm.layer, back_dir, back_pos, back_uv, color, x, y, z, h_self)
                    };
                    // Match FluidRenderer.java:198-259 horizontal sides + corner heights.
                    try_side(
                        0, -1, 2, t_nw, t_ne,
                        [[0.0, t_nw, 0.001], [1.0, t_ne, 0.001], [1.0, bottom_y, 0.001], [0.0, bottom_y, 0.001]],
                    )?;
                    try_side(
                        0, 1, 3, t_se, t_sw,
                        [[1.0, t_se, 0.999], [0.0, t_sw, 0.999], [0.0, bottom_y, 0.999], [1.0, bottom_y, 0.999]],
                    )?;
                    try_side(
                        -1, 0, 4, t_sw, t_nw,
                        [[0.001, t_sw, 1.0], [0.001, t_nw, 0.0], [0.001, bottom_y, 0.0], [0.001, bottom_y, 1.0]],
                    )?;
                    try_side(
                        1, 0, 5, t_ne, t_se,
                        [[0.999, t_ne, 0.0], [0.999, t_se, 1.0], [0.999, bottom_y, 1.0], [0.999, bottom_y, 0.0]],
                    )?;
                }
            }
        }
        Ok(())
    }

    fn mesh_blocks(&self, layers: &mut [BuiltLayer; LAYERS]) -> Result<(), String> {
        for y in 0..16i32 {
            for z in 0..16i32 {
                for x in 0..16i32 {
                    let cell = cell_index(x, y, z);
                    let model_id = *self.model_ids.get(cell).unwrap_or(&0);
                    if model_id == 0 {
                        continue;
                    }
                    let Some(model) = self.models.get(&model_id) else {
                        return Err(format!("unknown model id {model_id} at cell {cell}"));
                    };
                    for quad in &model.quads {
                        self.emit_block_quad(layers, cell, x, y, z, quad)?;
                    }
                }
            }
        }
        Ok(())
    }
}

fn write_u32(bytes: &mut [u8], offset: usize, value: u32) {
    bytes[offset..offset + 4].copy_from_slice(&value.to_le_bytes());
}

fn write_u64(bytes: &mut [u8], offset: usize, value: u64) {
    bytes[offset..offset + 8].copy_from_slice(&value.to_le_bytes());
}

fn serialize_layer(built: &BuiltLayer) -> Result<LayerMesh, String> {
    let quad_count = built.faces.len();
    if quad_count == 0 {
        return Ok(LayerMesh::default());
    }
    let face_bytes = quad_count * FACE_SIZE;
    let baked_bytes = built.templates.len() * BAKED_FACE_SIZE;
    let mut bytes = vec![0u8; face_bytes + baked_bytes];
    for (i, face) in built.faces.iter().enumerate() {
        let base = i * FACE_SIZE;
        write_u32(&mut bytes, base, face.pos_packed);
        // The shader reads bytes 5..7 of the face record as R,G,B (texel 0 yzw).
        bytes[base + 5] = ((face.color_argb >> 16) & 0xFF) as u8;
        bytes[base + 6] = ((face.color_argb >> 8) & 0xFF) as u8;
        bytes[base + 7] = (face.color_argb & 0xFF) as u8;
        write_u32(&mut bytes, base + 8, face.brightness);
        write_u64(&mut bytes, base + 12, face.light);
        write_u32(&mut bytes, base + 20, face.baked_index);
    }
    for (t, template) in built.templates.iter().enumerate() {
        let template_base = face_bytes + t * BAKED_FACE_SIZE;
        for corner in 0..4 {
            let base = template_base + corner * BAKED_VERTEX_SIZE;
            let p = template.pos[corner];
            bytes[base..base + 4].copy_from_slice(&p[0].to_le_bytes());
            bytes[base + 4..base + 8].copy_from_slice(&p[1].to_le_bytes());
            bytes[base + 8..base + 12].copy_from_slice(&p[2].to_le_bytes());
            write_u64(&mut bytes, base + 12, template.uv[corner] as u64);
        }
    }
    let _ = TEXEL_SIZE;
    Ok(LayerMesh {
        bytes,
        quad_count: quad_count as u32,
    })
}

/// Compiles one section mesh from extracted Minecraft data (without per-cell block offsets).
#[allow(clippy::too_many_arguments)]
pub fn compile_section(
    models: &HashMap<u32, Arc<Model>>,
    fluids: &HashMap<u32, FluidModel>,
    model_ids: &[u32],
    fluid_ids: &[u32],
    fluid_colors: &[u32],
    heights: &[u8],
    solid: &[u8],
    light: &[u16],
    tints: &[u32],
) -> Result<SectionMesh, String> {
    compile_section_with_offsets(
        models,
        fluids,
        model_ids,
        fluid_ids,
        fluid_colors,
        heights,
        solid,
        light,
        tints,
        None,
    )
}

/// Compiles one section mesh with optional per-cell block offsets (`blockState.getOffset(pos)`),
/// matching vanilla `ModelBlockRenderer` placement for bamboo, grass, flowers, and hanging plants.
#[allow(clippy::too_many_arguments)]
pub fn compile_section_with_offsets(
    models: &HashMap<u32, Arc<Model>>,
    fluids: &HashMap<u32, FluidModel>,
    model_ids: &[u32],
    fluid_ids: &[u32],
    fluid_colors: &[u32],
    heights: &[u8],
    solid: &[u8],
    light: &[u16],
    tints: &[u32],
    offsets: Option<&[f32]>,
) -> Result<SectionMesh, String> {
    compile_section_v2(
        models,
        fluids,
        model_ids,
        fluid_ids,
        fluid_colors,
        heights,
        solid,
        light,
        tints,
        offsets,
        None,
    )
}

/// Compiles one section mesh with optional per-cell block offsets and vanilla
/// `Block.shouldRenderFace` face-culling bitmasks (bits 0..5 = DOWN..EAST).
#[allow(clippy::too_many_arguments)]
pub fn compile_section_v2(
    models: &HashMap<u32, Arc<Model>>,
    fluids: &HashMap<u32, FluidModel>,
    model_ids: &[u32],
    fluid_ids: &[u32],
    fluid_colors: &[u32],
    heights: &[u8],
    solid: &[u8],
    light: &[u16],
    tints: &[u32],
    offsets: Option<&[f32]>,
    cull_mask: Option<&[u8]>,
) -> Result<SectionMesh, String> {
    if model_ids.len() < 4096
        || fluid_ids.len() < 4096
        || fluid_colors.len() < 4096
        || heights.len() < 4096
        || solid.len() < crate::visibility::SIDE_CELLS
        || light.len() < crate::visibility::SIDE_CELLS
        || tints.len() < 4096 * 3
        || offsets.is_some_and(|o| o.len() < 4096 * 3)
        || cull_mask.is_some_and(|m| m.len() < 4096)
    {
        return Err("section compile: input buffers are smaller than the section layout".to_string());
    }
    let ctx = Context {
        models,
        fluids,
        model_ids,
        fluid_ids,
        fluid_colors,
        heights,
        solid,
        light,
        tints,
        offsets,
        cull_mask,
    };
    let mut layers: [BuiltLayer; LAYERS] = std::array::from_fn(|_| BuiltLayer::default());
    ctx.mesh_fluids(&mut layers)?;
    ctx.mesh_blocks(&mut layers)?;
    let (visibility, _open) = mask_from_solid(solid);
    let serialized: [LayerMesh; LAYERS] = [
        serialize_layer(&layers[0])?,
        serialize_layer(&layers[1])?,
        serialize_layer(&layers[2])?,
    ];
    let _ = shaders::select;
    Ok(SectionMesh::new(visibility, serialized))
}

/// Registers model quad templates. `meta` has 5 ints per quad:
/// direction, layer, tintIndex, lightEmission, flags (bit 0 = ambient occlusion).
pub fn register_model(
    store: &mut ModelStore,
    model_id: u32,
    quad_count: u32,
    positions: &[f32],
    uvs: &[i64],
    meta: &[i32],
) -> Result<(), String> {
    let n = quad_count as usize;
    if positions.len() < n * 12 || uvs.len() < n * 4 || meta.len() < n * MODEL_META_STRIDE {
        return Err("model_register: input buffers are too small".to_string());
    }
    if n > 65_536 {
        return Err("model_register: too many quads in model".to_string());
    }
    let mut quads = Vec::with_capacity(n);
    for i in 0..n {
        let mut pos = [[0f32; 3]; 4];
        for corner in 0..4 {
            let base = i * 12 + corner * 3;
            pos[corner] = [positions[base], positions[base + 1], positions[base + 2]];
        }
        let mut uv = [0i64; 4];
        uv.copy_from_slice(&uvs[i * 4..i * 4 + 4]);
        let m = &meta[i * MODEL_META_STRIDE..(i + 1) * MODEL_META_STRIDE];
        let dir = m[0];
        let layer = m[1];
        if !(0..=6).contains(&dir) || !(0..3).contains(&layer) {
            return Err(format!("model_register: invalid direction/layer ({dir}/{layer})"));
        }
        quads.push(QuadTemplate {
            pos,
            uv,
            dir: dir as u8,
            layer: layer as u8,
            tint_index: m[2],
            light_emission: m[3].clamp(0, 15) as u8,
            ao: (m[4] & 1) != 0,
        });
    }
    store.models.insert(model_id, Arc::new(Model { quads }));
    Ok(())
}

/// Registers a fluid surface model. `uvs` has 16 floats: top rect (u0,v0,u1,v1) then side rect.
pub fn register_fluid(
    store: &mut ModelStore,
    fluid_model_id: u32,
    layer: i32,
    color_argb: u32,
    uvs: &[f32],
) -> Result<(), String> {
    if !(0..3).contains(&layer) || uvs.len() < 8 {
        return Err("fluid_register: invalid layer or uv buffer".to_string());
    }
    let top_rect = [uvs[0], uvs[1], uvs[2], uvs[3]];
    let side_rect = [uvs[4], uvs[5], uvs[6], uvs[7]];
    store.fluids.insert(
        fluid_model_id,
        FluidModel {
            layer: layer as u8,
            color_argb,
            top_rect,
            side_rect,
        },
    );
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn one_quad_model(dir: u8) -> ModelStore {
        let mut store = ModelStore::default();
        // A full cube top face.
        let positions = [
            0.0f32, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 0.0,
        ];
        let uv = [
            0i64, 0, 0, 0, 0, 0, 0, 0, // low/high halves are float bit patterns in real data
        ];
        let meta = [dir as i32, 0, -1, 0, 1];
        register_model(&mut store, 7, 1, &positions, &uv, &meta).unwrap();
        store
    }

    #[test]
    fn mesh_layout_matches_terrain_buffer_format() {
        let store = one_quad_model(1);
        let (models, fluids) = store.snapshot();
        let mut model_ids = vec![0u32; 4096];
        model_ids[0] = 7;
        let fluid_ids = vec![0u32; 4096];
        let fluid_colors = vec![0u32; 4096];
        let heights = vec![0u8; 4096];
        let solid = vec![0u8; crate::visibility::SIDE_CELLS];
        let light = vec![(15u16 << 8); crate::visibility::SIDE_CELLS]; // sky 0, block 15
        let tints = vec![0xFFFF_FFFFu32; 4096 * 3];
        let mesh = compile_section(
            &models,
            &fluids,
            &model_ids,
            &fluid_ids,
            &fluid_colors,
            &heights,
            &solid,
            &light,
            &tints,
        )
        .unwrap();
        assert_eq!(mesh.quads, [1, 0, 0]);
        let bytes = &mesh.layers[0].bytes;
        assert_eq!(bytes.len(), FACE_SIZE + BAKED_FACE_SIZE);
        assert_eq!(bytes.len() % TEXEL_SIZE, 0);
        // Position packed at section-local (0,0,0): channel 7 in each byte.
        assert_eq!(u32::from_le_bytes(bytes[0..4].try_into().unwrap()), 7 | (7 << 8) | (7 << 16));
        // RGB bytes start at offset 5 (white).
        assert_eq!(&bytes[5..8], &[255, 255, 255]);
        // Brightness for UP face, no AO: 255 each corner.
        assert_eq!(u32::from_le_bytes(bytes[8..12].try_into().unwrap()), u32::MAX);
        // Light: block 15 -> low byte 240, sky 0, repeated in all 16-bit coords.
        let light_long = u64::from_le_bytes(bytes[12..20].try_into().unwrap());
        assert_eq!(light_long & 0xFFFF, 15 << 4);
        assert_eq!((light_long >> 16) & 0xFFFF, 15 << 4);
        // Baked face offset for one quad is quadCount * 2 texels.
        assert_eq!(mesh.layers[0].quad_count * 2, 2);
        // Baked template position floats are preserved.
        let baked = &bytes[FACE_SIZE..];
        assert_eq!(f32::from_le_bytes(baked[4..8].try_into().unwrap()), 1.0);
    }

    #[test]
    fn solid_neighbor_culls_block_face() {
        let store = one_quad_model(1);
        let (models, fluids) = store.snapshot();
        let mut model_ids = vec![0u32; 4096];
        model_ids[0] = 7;
        let solid = vec![0u8; crate::visibility::SIDE_CELLS];
        let mut solid_with_neighbor = solid.clone();
        solid_with_neighbor[side_index(0, 1, 0)] = 1;
        let fluid_ids = vec![0u32; 4096];
        let fluid_colors = vec![0u32; 4096];
        let heights = vec![0u8; 4096];
        let light = vec![0u16; crate::visibility::SIDE_CELLS];
        let tints = vec![0xFFFF_FFFFu32; 4096 * 3];
        let args = (
            &models,
            &fluids,
            &model_ids[..],
            &fluid_ids[..],
            &fluid_colors[..],
            &heights[..],
            &light[..],
            &tints[..],
        );
        let open = compile_section(
            args.0,
            args.1,
            args.2,
            args.3,
            args.4,
            args.5,
            &solid,
            args.6,
            args.7,
        )
        .unwrap();
        assert_eq!(open.quads[0], 1);
        let culled = compile_section(
            args.0,
            args.1,
            args.2,
            args.3,
            args.4,
            args.5,
            &solid_with_neighbor,
            args.6,
            args.7,
        )
        .unwrap();
        assert_eq!(culled.quads[0], 0);
    }

    #[test]
    fn sodium_style_fluid_generates_top_and_sides() {
        let mut store = ModelStore::default();
        register_fluid(&mut store, 3, 2, 0xFF3F76E4, &[0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 1.0, 1.0]).unwrap();
        let (models, fluids) = store.snapshot();
        let model_ids = vec![0u32; 4096];
        let mut fluid_ids = vec![0u32; 4096];
        // Place fluid away from origin (5, 3, 7) to ensure baked template vertices stay block-local [0..1]
        // and are not double-offset by FaceRec.pos_packed.
        fluid_ids[cell_index(5, 3, 7)] = 3;
        let fluid_colors = vec![0u32; 4096];
        let mut heights = vec![0u8; 4096];
        heights[cell_index(5, 3, 7)] = 16;
        let solid = vec![0u8; crate::visibility::SIDE_CELLS];
        let light = vec![0u16; crate::visibility::SIDE_CELLS];
        let tints = vec![0xFFFF_FFFFu32; 4096 * 3];
        let mesh = compile_section(
            &models,
            &fluids,
            &model_ids,
            &fluid_ids,
            &fluid_colors,
            &heights,
            &solid,
            &light,
            &tints,
        )
        .unwrap();
        // Top + bottom + four horizontal sides (front + backface each for underwater parity).
        assert_eq!(mesh.quads[2], 10);
        assert_eq!(mesh.quads[0], 0);
        // Verify baked vertices are block-local (0.0..=1.0), not offset by (5, 3, 7).
        let bytes = &mesh.layers[2].bytes;
        let baked_start = 10 * FACE_SIZE;
        let vx = f32::from_le_bytes(bytes[baked_start..baked_start + 4].try_into().unwrap());
        let vy = f32::from_le_bytes(bytes[baked_start + 4..baked_start + 8].try_into().unwrap());
        let vz = f32::from_le_bytes(bytes[baked_start + 8..baked_start + 12].try_into().unwrap());
        assert!((0.0..=1.0).contains(&vx) && (0.0..=1.0).contains(&vy) && (0.0..=1.0).contains(&vz));
    }

    #[test]
    fn compile_section_with_offsets_shifts_packed_position() {
        let store = one_quad_model(6); // unculled quad
        let (models, fluids) = store.snapshot();
        let mut model_ids = vec![0u32; 4096];
        model_ids[0] = 7;
        let fluid_ids = vec![0u32; 4096];
        let fluid_colors = vec![0u32; 4096];
        let heights = vec![0u8; 4096];
        let solid = vec![0u8; crate::visibility::SIDE_CELLS];
        let light = vec![(15u16 << 8); crate::visibility::SIDE_CELLS];
        let tints = vec![0xFFFF_FFFFu32; 4096 * 3];
        let mut offsets = vec![0.0f32; 4096 * 3];
        offsets[0] = 0.25;
        offsets[1] = 0.0;
        offsets[2] = -0.25;
        let mesh = compile_section_with_offsets(
            &models,
            &fluids,
            &model_ids,
            &fluid_ids,
            &fluid_colors,
            &heights,
            &solid,
            &light,
            &tints,
            Some(&offsets),
        )
        .unwrap();
        assert_eq!(mesh.quads[0], 1);
        let bytes = &mesh.layers[0].bytes;
        let packed = u32::from_le_bytes(bytes[0..4].try_into().unwrap());
        let expected = pack_position(0.25, 0.0, -0.25);
        assert_eq!(packed, expected);
    }

    #[test]
    fn cull_mask_overrides_solid_face_culling() {
        let store = one_quad_model(1); // UP face
        let (models, fluids) = store.snapshot();
        let mut model_ids = vec![0u32; 4096];
        model_ids[0] = 7;
        let fluid_ids = vec![0u32; 4096];
        let fluid_colors = vec![0u32; 4096];
        let heights = vec![0u8; 4096];
        let solid = vec![0u8; crate::visibility::SIDE_CELLS];
        let light = vec![0u16; crate::visibility::SIDE_CELLS];
        let tints = vec![0xFFFF_FFFFu32; 4096 * 3];
        let mut mask_hidden = vec![0u8; 4096];
        let mut mask_visible = vec![0u8; 4096];
        mask_visible[0] = 1u8 << 1; // UP allowed
        let hidden = compile_section_v2(
            &models, &fluids, &model_ids, &fluid_ids, &fluid_colors,
            &heights, &solid, &light, &tints, None, Some(&mask_hidden),
        ).unwrap();
        assert_eq!(hidden.quads[0], 0);
        mask_hidden[0] = 1u8 << 1;
        let visible = compile_section_v2(
            &models, &fluids, &model_ids, &fluid_ids, &fluid_colors,
            &heights, &solid, &light, &tints, None, Some(&mask_visible),
        ).unwrap();
        assert_eq!(visible.quads[0], 1);
    }
}
