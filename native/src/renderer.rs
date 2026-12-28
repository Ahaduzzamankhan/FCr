//! Resident Rust renderer: attached section meshes, frustum/visibility draw selection, per-layer
//! draw sorting and GPU resource lifecycle. Rust decides what is drawn and which GPU resource
//! backs each draw; Java only executes the RenderPearl calls on the render thread.

use std::collections::HashMap;

use crate::chunk::SectionKey;
use crate::frame::FrameState;
use crate::frustum;
use crate::gpu::{GpuQueue, ResourceIds};
use crate::render_pass::{GpuDraw, INDEX_PER_QUAD};
use crate::section::{SectionMesh, LAYERS};
use crate::shaders;

struct Resident {
    mesh: u64,
    x: i32,
    y: i32,
    z: i32,
    quads: [u32; LAYERS],
    resources: [u64; LAYERS],
}

pub struct Renderer {
    resident: HashMap<SectionKey, Resident>,
    resources: ResourceIds,
    gpu: GpuQueue,
    frame: FrameState,
    draws: Vec<GpuDraw>,
    attached: u64,
    detached: u64,
    culled: u64,
}

impl Default for Renderer {
    fn default() -> Self {
        Renderer {
            resident: HashMap::new(),
            resources: ResourceIds::default(),
            gpu: GpuQueue::default(),
            frame: FrameState::default(),
            draws: Vec::new(),
            attached: 0,
            detached: 0,
            culled: 0,
        }
    }
}

impl Renderer {
    pub fn begin_frame(&mut self, matrix: [f32; 16], x: f64, y: f64, z: f64) {
        self.frame.begin(matrix, x, y, z);
    }

    pub fn attach(&mut self, mesh_handle: u64, mesh: &SectionMesh, x: i32, y: i32, z: i32) {
        let key = SectionKey::new(x, y, z);
        if let Some(old) = self.resident.remove(&key) {
            if old.mesh == mesh_handle {
                // Re-attaching the same mesh: keep existing resources and just put it back.
                self.resident.insert(key, old);
                return;
            }
            for layer in 0..LAYERS {
                if old.resources[layer] != 0 {
                    self.gpu.enqueue_destroy(old.resources[layer], layer as u8);
                }
            }
        }
        let mut resources = [0u64; LAYERS];
        for layer in 0..LAYERS {
            if mesh.layers[layer].quad_count > 0 {
                let rid = self.resources.alloc();
                let size = mesh.layers[layer].bytes.len() as u32;
                self.gpu.enqueue_create(rid, mesh_handle, layer as u8, size);
                resources[layer] = rid;
            }
        }
        let quads = [
            mesh.layers[0].quad_count,
            mesh.layers[1].quad_count,
            mesh.layers[2].quad_count,
        ];
        self.resident.insert(
            key,
            Resident {
                mesh: mesh_handle,
                x,
                y,
                z,
                quads,
                resources,
            },
        );
        self.attached = self.attached.wrapping_add(1);
    }

    pub fn detach(&mut self, mesh_handle: u64) -> bool {
        let key = self
            .resident
            .iter()
            .find(|(_, r)| r.mesh == mesh_handle)
            .map(|(k, _)| *k);
        let Some(key) = key else {
            return false;
        };
        if let Some(old) = self.resident.remove(&key) {
            for layer in 0..LAYERS {
                if old.resources[layer] != 0 {
                    self.gpu.enqueue_destroy(old.resources[layer], layer as u8);
                }
            }
            self.detached = self.detached.wrapping_add(1);
        }
        true
    }

    pub fn detach_all(&mut self) -> usize {
        let keys: Vec<SectionKey> = self.resident.keys().copied().collect();
        let mut count = 0;
        for key in keys {
            if let Some(old) = self.resident.remove(&key) {
                for layer in 0..LAYERS {
                    if old.resources[layer] != 0 {
                        self.gpu.enqueue_destroy(old.resources[layer], layer as u8);
                    }
                }
                count += 1;
            }
        }
        self.detached = self.detached.wrapping_add(count as u64);
        count
    }

    pub fn next_gpu_command(&mut self) -> Option<crate::gpu::GpuCommand> {
        self.gpu.next_command()
    }

    pub fn mark_gpu_ready(&mut self, resource_id: u64, ok: bool) {
        self.gpu.mark_ready(resource_id, ok);
    }

    /// Builds the sorted draw list for one layer. Returns the draw count.
    pub fn build_layer(&mut self, layer: u8) -> usize {
        self.draws.clear();
        let Some(selection) = shaders::select(layer) else {
            return 0;
        };
        let camera = self.frame.camera;
        for resident in self.resident.values() {
            let rid = resident.resources[layer as usize];
            if !self.gpu.is_usable(rid) {
                continue;
            }
            let quads = resident.quads[layer as usize];
            if quads == 0 {
                continue;
            }
            let min_x = resident.x as f64 * 16.0;
            let min_y = resident.y as f64 * 16.0;
            let min_z = resident.z as f64 * 16.0;
            if camera.valid
                && frustum::test_section(
                    &camera.matrix,
                    min_x,
                    min_y,
                    min_z,
                    min_x + 16.0,
                    min_y + 16.0,
                    min_z + 16.0,
                    camera.x,
                    camera.y,
                    camera.z,
                ) == frustum::OUTSIDE
            {
                self.culled = self.culled.wrapping_add(1);
                continue;
            }
            self.draws.push(GpuDraw {
                layer: layer as i32,
                _pad: 0,
                resource_id: rid,
                index_count: (quads as i32).saturating_mul(INDEX_PER_QUAD),
                quad_count: quads as i32,
                section_x: resident.x * 16,
                section_y: resident.y * 16,
                section_z: resident.z * 16,
                buffer_start_offset: 0,
                baked_buffer_offset: (quads * 2) as i32,
                visibility: 1.0,
                _trailing_pad: 0,
            });
        }
        let cam = (camera.x, camera.y, camera.z);
        if selection.sorted_back_to_front {
            self.draws.sort_by(|a, b| {
                b.distance_sq(cam)
                    .total_cmp(&a.distance_sq(cam))
                    .then_with(|| a.resource_id.cmp(&b.resource_id))
            });
        } else {
            self.draws.sort_by(|a, b| {
                a.distance_sq(cam)
                    .total_cmp(&b.distance_sq(cam))
                    .then_with(|| a.resource_id.cmp(&b.resource_id))
            });
        }
        self.draws.len()
    }

    pub fn draw(&self, index: usize) -> Option<GpuDraw> {
        self.draws.get(index).copied()
    }

    pub fn resident_count(&self) -> usize {
        self.resident.len()
    }

    pub fn stats(&self) -> [u64; 4] {
        [self.attached, self.detached, self.culled, self.frame.frame_index]
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::section::LayerMesh;

    fn mesh(quads: u32) -> SectionMesh {
        let layers: [LayerMesh; LAYERS] = std::array::from_fn(|i| {
            if i == 0 && quads > 0 {
                LayerMesh {
                    bytes: vec![0u8; quads as usize * 160],
                    quad_count: quads,
                }
            } else {
                LayerMesh::default()
            }
        });
        SectionMesh::new(crate::ALL_PAIRS, layers)
    }

    #[test]
    fn attach_creates_gpu_resources_and_draws_after_ready() {
        let mut r = Renderer::default();
        let m = mesh(2);
        r.attach(10, &m, 0, 0, 0);
        assert_eq!(r.resident_count(), 1);
        let cmd = r.next_gpu_command().unwrap();
        assert_eq!(cmd.op, crate::gpu::CMD_CREATE_VERTEX_BUFFER);
        assert_eq!(cmd.layer, 0);
        // Not ready yet -> no draw.
        assert_eq!(r.build_layer(0), 0);
        r.mark_gpu_ready(cmd.resource_id, true);
        assert_eq!(r.build_layer(0), 1);
        let draw = r.draw(0).unwrap();
        assert_eq!(draw.index_count, 12);
        assert_eq!(draw.quad_count, 2);
        assert_eq!(draw.baked_buffer_offset, 4);
        assert_eq!(draw.buffer_start_offset, 0);
        // Replacing the section destroys old resources.
        let m2 = mesh(1);
        r.attach(11, &m2, 0, 0, 0);
        let destroy = r.next_gpu_command().unwrap();
        assert_eq!(destroy.op, crate::gpu::CMD_DESTROY_BUFFER);
        assert_eq!(destroy.resource_id, cmd.resource_id);
    }

    #[test]
    fn detach_removes_draw_and_queues_destroy() {
        let mut r = Renderer::default();
        let m = mesh(1);
        r.attach(5, &m, 1, 2, 3);
        let cmd = r.next_gpu_command().unwrap();
        r.mark_gpu_ready(cmd.resource_id, true);
        assert_eq!(r.build_layer(0), 1);
        assert!(r.detach(5));
        assert_eq!(r.build_layer(0), 0);
        let destroy = r.next_gpu_command().unwrap();
        assert_eq!(destroy.op, crate::gpu::CMD_DESTROY_BUFFER);
    }

    #[test]
    fn frustum_culls_outside_sections() {
        let mut r = Renderer::default();
        let identity: [f32; 16] = [
            1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0,
        ];
        r.begin_frame(identity, 0.0, 0.0, 0.0);
        let m = mesh(1);
        r.attach(1, &m, 0, 0, 0);
        r.attach(2, &m, 10, 0, 0);
        for _ in 0..2 {
            let cmd = r.next_gpu_command().unwrap();
            r.mark_gpu_ready(cmd.resource_id, true);
        }
        // Identity frustum: the far section at x=160..176 is outside -1..1.
        assert_eq!(r.build_layer(0), 1);
        let draw = r.draw(0).unwrap();
        assert_eq!(draw.section_x, 0);
    }
}
