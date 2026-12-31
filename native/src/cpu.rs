#[inline]
pub fn recommended_workers(available_cpus: usize, profile: u32) -> usize {
    let cores = available_cpus.max(1);
    let budget = match profile {
        2 => 1,
        1 => cores,
        _ => {
            let reserve = if cores <= 4 {
                (cores / 2).max(1)
            } else {
                (cores / 4).max(2)
            };
            cores.saturating_sub(reserve).max(1)
        }
    };
    budget.clamp(1, cores)
}

#[inline]
pub fn cap_workers(available_cpus: usize, explicit_cap: usize, profile: u32) -> usize {
    let cores = available_cpus.max(1);
    let budget = recommended_workers(cores, profile);
    if explicit_cap > 0 {
        budget.min(explicit_cap.clamp(1, cores))
    } else {
        budget
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn balanced_scales_across_cpu_sizes_and_reserves_headroom() {
        assert_eq!(recommended_workers(1, 0), 1);
        assert_eq!(recommended_workers(2, 0), 1);
        assert_eq!(recommended_workers(4, 0), 2);
        assert_eq!(recommended_workers(8, 0), 6);
        assert_eq!(recommended_workers(16, 0), 12);
        assert_eq!(recommended_workers(128, 0), 96);
    }

    #[test]
    fn profiles_and_explicit_cap_are_respected() {
        assert_eq!(recommended_workers(8, 1), 8);
        assert_eq!(recommended_workers(8, 2), 1);
        assert_eq!(cap_workers(16, 4, 0), 4);
        assert_eq!(cap_workers(16, 0, 0), 12);
        assert_eq!(cap_workers(16, 64, 2), 1);
        assert_eq!(cap_workers(8, 64, 1), 8);
        assert_eq!(cap_workers(8, 200, 1), 8);
    }
}
