package dev.fcr.core.scheduler;

public final class Backoff {
    public static final int SPIN_BEFORE_PARK = 32;
    public static final int MAX_PARK_NANOS = 2_000_000;

    private Backoff() {
    }

    public static boolean shouldPark(int spins, boolean allowPark) {
        return allowPark && spins >= SPIN_BEFORE_PARK;
    }

    public static long parkNanos(int configuredMicros) {
        long nanos = Math.max(1, configuredMicros) * 1_000L;
        return Math.min(nanos, MAX_PARK_NANOS);
    }
}
