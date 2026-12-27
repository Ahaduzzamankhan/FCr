package dev.fcr.core.optimization;

import java.util.List;

/**
 * Every optimization FCR can switch on. Each module maps to exactly one config flag and a small
 * set of mixins (see the mixin bindings). Modules flagged {@link #foreignRendererSafe()} only touch
 * renderer-independent code paths and stay active when another renderer owns terrain rendering.
 */
public enum OptimizationModule {
    SCHEDULER_QUEUE(
            "optimization.scheduler.queue",
            "Chunk task queue",
            Category.SCHEDULER,
            false,
            "Replaces the linear chunk task scan with a bounded binary heap.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc", "optifabric")),
    SPIN_BACKOFF(
            "optimization.scheduler.spinBackoff",
            "Upload wait backoff",
            Category.CPU,
            false,
            "Adds a bounded park to the terrain upload retry loop so worker threads do not burn CPU.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc")),
    FRUSTUM_REUSE(
            "optimization.visibility.frustumReuse",
            "Frustum scratch reuse",
            Category.VISIBILITY,
            true,
            "Reuses the offset cull frustum instead of allocating a new one every frame.",
            List.of()),
    VISGRAPH_FAST(
            "optimization.visibility.visgraphFast",
            "Fast section visibility graph",
            Category.VISIBILITY,
            false,
            "Resolves section face visibility with a primitive bitmask flood fill.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc")),
    MESH_FAST_LOOKUP(
            "optimization.chunk.meshFastLookup",
            "Array-indexed mesh layer lookup",
            Category.CHUNK_RENDERING,
            false,
            "Looks up per-layer section draws in a plain array instead of an EnumMap.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc")),
    LAYER_ARRAY_CACHE(
            "optimization.chunk.layerArrayCache",
            "Cached layer enum array",
            Category.CHUNK_RENDERING,
            false,
            "Stops cloning the ChunkSectionLayer array for every visible section, every frame.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc")),
    BLOCK_ENTITY_SNAPSHOT(
            "optimization.memory.blockEntitySnapshot",
            "Shared block entity snapshot",
            Category.MEMORY,
            false,
            "Copies a chunk's block entity map once per region build instead of once per section.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc")),
    PROFILING(
            "optimization.profiling",
            "Profiling and benchmark sampler",
            Category.PROFILING,
            true,
            "Collects frame, GC and FCR counters for /fcr stats and benchmark CSV files.",
            List.of());

    public enum Category {
        SCHEDULER,
        VISIBILITY,
        CHUNK_RENDERING,
        CPU,
        MEMORY,
        PROFILING
    }

    private final String configKey;
    private final String displayName;
    private final Category category;
    private final boolean foreignRendererSafe;
    private final String description;
    private final List<String> conflictingMods;

    OptimizationModule(String configKey, String displayName, Category category, boolean foreignRendererSafe,
                       String description, List<String> conflictingMods) {
        this.configKey = configKey;
        this.displayName = displayName;
        this.category = category;
        this.foreignRendererSafe = foreignRendererSafe;
        this.description = description;
        this.conflictingMods = conflictingMods;
    }

    public String configKey() {
        return this.configKey;
    }

    public String displayName() {
        return this.displayName;
    }

    public Category category() {
        return this.category;
    }

    public boolean foreignRendererSafe() {
        return this.foreignRendererSafe;
    }

    public String description() {
        return this.description;
    }

    public List<String> conflictingMods() {
        return this.conflictingMods;
    }
}
