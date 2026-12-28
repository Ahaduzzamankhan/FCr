//! CPU-side native mesh memory accounting. Rust owns every section mesh byte buffer; this module
//! reports the memory held by the resident store for diagnostics and reuse decisions.

use crate::section::SectionMesh;

pub fn mesh_bytes(mesh: &SectionMesh) -> u64 {
    mesh.bytes() as u64
}

pub fn mesh_meta_bytes(mesh: &SectionMesh) -> u64 {
    (std::mem::size_of::<SectionMesh>() + mesh.layers.len() * std::mem::size_of::<Vec<u8>>()) as u64
}
