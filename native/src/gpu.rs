//! GPU resource lifecycle commands owned by the Rust renderer.
//!
//! Rust assigns resource IDs, tracks the create/destroy lifecycle and owns the upload bytes.
//! Java only executes the RenderPearl calls on the Minecraft render thread (a thin executor).

use std::collections::{HashMap, HashSet, VecDeque};

pub const CMD_NONE: i32 = 0;
pub const CMD_CREATE_VERTEX_BUFFER: i32 = 1;
pub const CMD_DESTROY_BUFFER: i32 = 2;

/// Stable C layout for one GPU command polled by the Java bridge.
#[repr(C)]
#[derive(Clone, Copy, Default)]
pub struct GpuCommand {
    pub op: i32,
    pub layer: i32,
    pub resource_id: u64,
    pub mesh_handle: u64,
    pub size: u32,
    pub _pad: u32,
}

#[derive(Default)]
pub struct GpuQueue {
    pub commands: VecDeque<GpuCommand>,
    pub ready: HashSet<u64>,
    pub failed: HashSet<u64>,
    pub last_polled: GpuCommand,
    pub last_polled_valid: bool,
    pub created: u64,
    pub destroyed: u64,
}

impl GpuQueue {
    pub fn enqueue_create(&mut self, resource_id: u64, mesh_handle: u64, layer: u8, size: u32) {
        self.commands.push_back(GpuCommand {
            op: CMD_CREATE_VERTEX_BUFFER,
            layer: layer as i32,
            resource_id,
            mesh_handle,
            size,
            _pad: 0,
        });
    }

    pub fn enqueue_destroy(&mut self, resource_id: u64, layer: u8) {
        self.ready.remove(&resource_id);
        self.failed.remove(&resource_id);
        self.commands.push_back(GpuCommand {
            op: CMD_DESTROY_BUFFER,
            layer: layer as i32,
            resource_id,
            mesh_handle: 0,
            size: 0,
            _pad: 0,
        });
    }

    pub fn next_command(&mut self) -> Option<GpuCommand> {
        let cmd = self.commands.pop_front()?;
        self.last_polled = cmd;
        self.last_polled_valid = true;
        Some(cmd)
    }

    pub fn mark_ready(&mut self, resource_id: u64, ok: bool) {
        if ok {
            self.failed.remove(&resource_id);
            self.ready.insert(resource_id);
            self.created = self.created.wrapping_add(1);
        } else {
            self.ready.remove(&resource_id);
            self.failed.insert(resource_id);
        }
    }

    pub fn is_usable(&self, resource_id: u64) -> bool {
        resource_id != 0 && self.ready.contains(&resource_id) && !self.failed.contains(&resource_id)
    }
}

#[derive(Default)]
pub struct ResourceIds {
    pub next: u64,
}

impl ResourceIds {
    pub fn alloc(&mut self) -> u64 {
        self.next += 1;
        self.next
    }
}

/// Java-side resource execution statistics mirrored by native IDs.
#[allow(dead_code)]
pub struct ExecutorHandles {
    pub by_id: HashMap<u64, u64>,
}
