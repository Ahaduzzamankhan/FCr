//! GPU-safe pacing policy for the integration layer.
//!
//! Sodium owns the graphics device, buffers and draw submission. This module never calls a GPU
//! API. It only supplies conservative CPU-side frame and upload budgets so chunk bursts do not
//! starve GPU upload and render work on weaker integrated GPUs or high-refresh displays.

pub const DEFAULT_TARGET_FRAME_MS: f64 = 1000.0 / 60.0;
const MAX_UPLOAD_BYTES: usize = 2 * 1024 * 1024;
const MIN_UPLOAD_BYTES: usize = 16 * 1024;

/// Target frame time from a display refresh rate. Unknown or invalid rates use 60 Hz.
#[inline]
pub fn target_frame_ms(refresh_hz: f64) -> f64 {
    if refresh_hz.is_finite() && refresh_hz >= 24.0 && refresh_hz <= 1000.0 {
        1000.0 / refresh_hz
    } else {
        DEFAULT_TARGET_FRAME_MS
    }
}

/// Clamps the per-frame upload budget to a profile-safe ceiling and a small floor.
#[inline]
pub fn upload_budget_bytes(profile: u32, requested: usize) -> usize {
    let ceiling = match profile {
        2 => MAX_UPLOAD_BYTES / 4, // max efficiency
        1 => MAX_UPLOAD_BYTES,     // max speed
        _ => (MAX_UPLOAD_BYTES * 3) / 4,
    };
    requested.clamp(MIN_UPLOAD_BYTES, ceiling)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn refresh_rate_and_budget_clamps_are_safe() {
        assert!((target_frame_ms(120.0) - 8.333_333).abs() < 0.01);
        assert!((target_frame_ms(0.0) - DEFAULT_TARGET_FRAME_MS).abs() < 0.001);
        assert_eq!(upload_budget_bytes(0, usize::MAX), (MAX_UPLOAD_BYTES * 3) / 4);
        assert_eq!(upload_budget_bytes(2, usize::MAX), MAX_UPLOAD_BYTES / 4);
        assert_eq!(upload_budget_bytes(1, 1), MIN_UPLOAD_BYTES);
    }
}
