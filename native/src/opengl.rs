pub const MAX_UPLOAD_BYTES: usize = 2 * 1024 * 1024;
pub const MIN_UPLOAD_BYTES: usize = 16 * 1024;

pub fn upload_budget_bytes(profile: u32, requested: usize) -> usize {
    let ceiling = match profile {
        2 => MAX_UPLOAD_BYTES / 4,
        1 => MAX_UPLOAD_BYTES,
        _ => (MAX_UPLOAD_BYTES * 3) / 4,
    };
    requested.clamp(MIN_UPLOAD_BYTES, ceiling)
}

pub fn staging_alignment() -> usize {
    16
}

pub fn prefer_persistent_mapping() -> bool {
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opengl_budget_matches_profile_ceilings() {
        assert_eq!(
            upload_budget_bytes(0, usize::MAX),
            (MAX_UPLOAD_BYTES * 3) / 4
        );
        assert_eq!(upload_budget_bytes(1, usize::MAX), MAX_UPLOAD_BYTES);
        assert_eq!(upload_budget_bytes(2, usize::MAX), MAX_UPLOAD_BYTES / 4);
        assert_eq!(upload_budget_bytes(1, 1), MIN_UPLOAD_BYTES);
    }

    #[test]
    fn opengl_staging_is_tightly_aligned() {
        assert_eq!(staging_alignment(), 16);
        assert!(prefer_persistent_mapping());
    }
}
