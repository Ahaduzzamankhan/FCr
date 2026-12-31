package dev.fcr.config;

public enum GenerationLoadingMode {
    CLASSIC("classic", "Classic (old)"),
    VIEW_AHEAD("viewAhead", "View-Ahead"),
    SURROUNDED("surrounded", "Surrounded");

    private final String id;
    private final String displayName;

    GenerationLoadingMode(String id, String displayName) {
        this.id = id;
        this.displayName = displayName;
    }

    public String id() {
        return this.id;
    }

    public String displayName() {
        return this.displayName;
    }

    public int code() {
        return switch (this) {
            case CLASSIC -> 0;
            case VIEW_AHEAD -> 1;
            case SURROUNDED -> 2;
        };
    }

    public static GenerationLoadingMode fromId(String raw) {
        if (raw != null) {
            for (GenerationLoadingMode mode : values()) {
                if (mode.id.equalsIgnoreCase(raw.trim())) {
                    return mode;
                }
            }
        }
        return VIEW_AHEAD;
    }
}
