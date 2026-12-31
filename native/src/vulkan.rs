pub const MAX_UPLOAD_BYTES: usize = 2 * 1024 * 1024;
pub const MIN_UPLOAD_BYTES: usize = 16 * 1024;
pub const MAX_PER_SUBMIT_BYTES: usize = 256 * 1024;

pub fn upload_budget_bytes(profile: u32, requested: usize) -> usize {
    let ceiling = match profile {
        2 => MAX_UPLOAD_BYTES / 4,
        1 => MAX_UPLOAD_BYTES,
        _ => (MAX_UPLOAD_BYTES * 3) / 4,
    };
    requested.clamp(MIN_UPLOAD_BYTES, ceiling)
}

pub fn max_submit_bytes() -> usize {
    MAX_PER_SUBMIT_BYTES
}

pub fn staging_alignment() -> usize {
    256
}

pub fn prefer_persistent_mapping() -> bool {
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vulkan_budget_keeps_frame_throughput_and_caps_submits() {
        assert_eq!(upload_budget_bytes(1, usize::MAX), MAX_UPLOAD_BYTES);
        assert_eq!(
            upload_budget_bytes(0, usize::MAX),
            (MAX_UPLOAD_BYTES * 3) / 4
        );
        assert_eq!(upload_budget_bytes(2, usize::MAX), MAX_UPLOAD_BYTES / 4);
        assert_eq!(upload_budget_bytes(1, 1), MIN_UPLOAD_BYTES);
        assert_eq!(max_submit_bytes(), MAX_PER_SUBMIT_BYTES);
    }

    #[test]
    fn vulkan_staging_uses_wide_alignment() {
        assert_eq!(staging_alignment(), 256);
        assert!(!prefer_persistent_mapping());
    }
}
