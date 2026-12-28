//! Renderer frame lifecycle state: camera and frame counter, updated by the Java frame callback.

#[derive(Clone, Copy)]
pub struct Camera {
    pub matrix: [f32; 16],
    pub x: f64,
    pub y: f64,
    pub z: f64,
    pub valid: bool,
}

impl Default for Camera {
    fn default() -> Self {
        Camera {
            matrix: [0.0; 16],
            x: 0.0,
            y: 0.0,
            z: 0.0,
            valid: false,
        }
    }
}

pub struct FrameState {
    pub camera: Camera,
    pub frame_index: u64,
}

impl Default for FrameState {
    fn default() -> Self {
        FrameState {
            camera: Camera::default(),
            frame_index: 0,
        }
    }
}

impl FrameState {
    pub fn begin(&mut self, matrix: [f32; 16], x: f64, y: f64, z: f64) {
        self.frame_index = self.frame_index.wrapping_add(1);
        let finite = matrix.iter().all(|v| v.is_finite()) && x.is_finite() && y.is_finite() && z.is_finite();
        self.camera = Camera {
            matrix,
            x,
            y,
            z,
            valid: finite,
        };
    }
}
