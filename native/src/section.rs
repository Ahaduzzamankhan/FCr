//! Section mesh containers owned by the Rust engine.

pub const LAYERS: usize = 3;

#[derive(Default)]
pub struct LayerMesh {
    pub bytes: Vec<u8>,
    pub quad_count: u32,
}

pub struct SectionMesh {
    pub layers: [LayerMesh; LAYERS],
    pub visibility: u64,
    pub quads: [u32; LAYERS],
}

impl SectionMesh {
    pub fn new(visibility: u64, layers: [LayerMesh; LAYERS]) -> Self {
        let quads = [
            layers[0].quad_count,
            layers[1].quad_count,
            layers[2].quad_count,
        ];
        SectionMesh {
            layers,
            visibility,
            quads,
        }
    }

    pub fn bytes(&self) -> usize {
        self.layers.iter().map(|l| l.bytes.len()).sum()
    }
}

impl Default for SectionMesh {
    fn default() -> Self {
        SectionMesh {
            layers: std::array::from_fn(|_| LayerMesh::default()),
            visibility: 0,
            quads: [0; LAYERS],
        }
    }
}
