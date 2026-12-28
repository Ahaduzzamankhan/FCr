//! Frustum AABB tests used by the native renderer. The plane extraction lives in the crate's
//! ABI 2 entry point so the math is shared, not duplicated.

use crate::fcr_frustum_test_aabb;

pub const INSIDE: i32 = -2;
pub const INTERSECT: i32 = -1;
pub const OUTSIDE: i32 = 0;

/// Tests a section AABB. `matrix` is a column-major view-projection matrix (16 f32 values).
#[inline]
pub fn test_section(
    matrix: &[f32; 16],
    min_x: f64,
    min_y: f64,
    min_z: f64,
    max_x: f64,
    max_y: f64,
    max_z: f64,
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
) -> i32 {
    fcr_frustum_test_aabb(
        std::ptr::null_mut(),
        matrix.as_ptr(),
        min_x,
        min_y,
        min_z,
        max_x,
        max_y,
        max_z,
        cam_x,
        cam_y,
        cam_z,
    )
}
