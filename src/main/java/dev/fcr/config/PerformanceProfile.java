package dev.fcr.config;

import java.util.Locale;

public enum PerformanceProfile {
    BALANCED("balanced", "Balanced",
            "Adaptive speed and CPU efficiency. Reserves 25% of cores (at least one) for the render thread and server; the rest is the budget."),
    MAX_SPEED("maxSpeed", "Maximum Speed",
            "Prioritize chunk preparation throughput. Uses all allowed native worker threads."),
    MAX_EFFICIENCY("maxEfficiency", "Maximum Efficiency",
            "Minimize CPU overhead. Native batches stay on the calling thread with reusable buffers.");

    private final String id;
    private final String displayName;
    private final String description;

    PerformanceProfile(String id, String displayName, String description) {
        this.id = id;
        this.displayName = displayName;
        this.description = description;
    }

    public String id() {
        return this.id;
    }

    public String displayName() {
        return this.displayName;
    }

    public String description() {
        return this.description;
    }

    public int nativeCode() {
        return this.ordinal();
    }

    public static PerformanceProfile fromString(String raw) {
        if (raw == null) {
            return BALANCED;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "").replace(" ", "");
        for (PerformanceProfile profile : values()) {
            if (profile.id.toLowerCase(Locale.ROOT).equals(normalized)
                    || profile.name().toLowerCase(Locale.ROOT).replace("_", "").equals(normalized)) {
                return profile;
            }
        }
        return BALANCED;
    }
}
