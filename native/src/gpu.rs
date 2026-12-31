pub const DEFAULT_TARGET_FRAME_MS: f64 = 1000.0 / 60.0;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum GraphicsBackend {
    OpenGl,
    Vulkan,
    Unknown,
}

impl GraphicsBackend {
    pub fn from_code(code: u32) -> GraphicsBackend {
        match code {
            1 => GraphicsBackend::Vulkan,
            2 => GraphicsBackend::Unknown,
            _ => GraphicsBackend::OpenGl,
        }
    }

    pub fn code(self) -> u32 {
        match self {
            GraphicsBackend::OpenGl => 0,
            GraphicsBackend::Vulkan => 1,
            GraphicsBackend::Unknown => 2,
        }
    }

    pub fn staging_alignment(self) -> usize {
        match self {
            GraphicsBackend::Vulkan => crate::vulkan::staging_alignment(),
            _ => crate::opengl::staging_alignment(),
        }
    }
}

#[inline]
pub fn target_frame_ms(refresh_hz: f64) -> f64 {
    if refresh_hz.is_finite() && refresh_hz >= 24.0 && refresh_hz <= 1000.0 {
        1000.0 / refresh_hz
    } else {
        DEFAULT_TARGET_FRAME_MS
    }
}

pub fn upload_budget_bytes_for(backend: GraphicsBackend, profile: u32, requested: usize) -> usize {
    match backend {
        GraphicsBackend::Vulkan => crate::vulkan::upload_budget_bytes(profile, requested),
        _ => crate::opengl::upload_budget_bytes(profile, requested),
    }
}

#[inline]
pub fn upload_budget_bytes(profile: u32, requested: usize) -> usize {
    upload_budget_bytes_for(GraphicsBackend::OpenGl, profile, requested)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn refresh_rate_and_budget_clamps_are_safe() {
        assert!((target_frame_ms(120.0) - 8.333_333).abs() < 0.01);
        assert!((target_frame_ms(0.0) - DEFAULT_TARGET_FRAME_MS).abs() < 0.001);
        assert_eq!(
            upload_budget_bytes(0, usize::MAX),
            (crate::opengl::MAX_UPLOAD_BYTES * 3) / 4
        );
        assert_eq!(
            upload_budget_bytes(2, usize::MAX),
            crate::opengl::MAX_UPLOAD_BYTES / 4
        );
        assert_eq!(upload_budget_bytes(1, 1), crate::opengl::MIN_UPLOAD_BYTES);
    }

    #[test]
    fn backend_codes_round_trip_and_unknown_is_safe() {
        for backend in [
            GraphicsBackend::OpenGl,
            GraphicsBackend::Vulkan,
            GraphicsBackend::Unknown,
        ] {
            assert_eq!(GraphicsBackend::from_code(backend.code()), backend);
        }
        assert_eq!(GraphicsBackend::from_code(999), GraphicsBackend::OpenGl);
        assert_eq!(
            upload_budget_bytes_for(GraphicsBackend::Unknown, 1, usize::MAX),
            crate::opengl::MAX_UPLOAD_BYTES
        );
        assert_eq!(
            upload_budget_bytes_for(GraphicsBackend::Vulkan, 1, usize::MAX),
            crate::vulkan::MAX_UPLOAD_BYTES
        );
    }
}
