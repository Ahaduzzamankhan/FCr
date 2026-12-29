package dev.fcr.core.optimization;

import dev.fcr.compatibility.renderers.RendererCapability;

import java.util.List;
import java.util.Set;

/**
 * Every optimization FCR can switch on. Each module maps to exactly one config flag and a small
 * set of mixins (see the mixin bindings). Modules flagged {@link #foreignRendererSafe()} only touch
 * renderer-independent code paths and stay active when another renderer owns terrain rendering.
 *
 * <p>Each module lists the renderer capabilities its hooks would collide with. The capability
 * adapters decide per module, so a renderer never turns off unrelated modules.</p>
 */
public enum OptimizationModule {
    SCHEDULER_QUEUE(
            "optimization.scheduler.queue",
            "Chunk task queue",
            Category.SCHEDULER,
            false,
            "Replaces the linear chunk task scan with a bounded binary heap and drops duplicate tasks.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc", "optifabric"),
            Set.of(RendererCapability.TERRAIN_COMPILATION, RendererCapability.CHUNK_TASK_SCHEDULING)),
    SPIN_BACKOFF(
            "optimization.scheduler.spinBackoff",
            "Upload wait backoff",
            Category.CPU,
            false,
            "Adds a bounded park to the terrain upload retry loop so worker threads do not burn CPU.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc"),
            Set.of(RendererCapability.TERRAIN_COMPILATION)),
    FRUSTUM_REUSE(
            "optimization.visibility.frustumReuse",
            "Frustum scratch reuse",
            Category.VISIBILITY,
            true,
            "Reuses the offset cull frustum instead of allocating a new one every frame.",
            List.of(),
            Set.of(RendererCapability.FRUSTUM_ALLOCATION)),
    VISGRAPH_FAST(
            "optimization.visibility.visgraphFast",
            "Fast section visibility graph",
            Category.VISIBILITY,
            false,
            "Resolves section face visibility with a primitive bitmask flood fill (native Rust when loaded, Java fallback).",
            List.of("sodium", "embeddium", "vulkanmod", "bocc"),
            Set.of(RendererCapability.TERRAIN_COMPILATION, RendererCapability.VISIBILITY_COMPUTATION)),
    MESH_FAST_LOOKUP(
            "optimization.chunk.meshFastLookup",
            "Array-indexed mesh layer lookup",
            Category.CHUNK_RENDERING,
            false,
            "Looks up per-layer section draws in a plain array instead of an EnumMap.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc"),
            Set.of(RendererCapability.TERRAIN_COMPILATION)),
    LAYER_ARRAY_CACHE(
            "optimization.chunk.layerArrayCache",
            "Cached layer enum array",
            Category.CHUNK_RENDERING,
            false,
            "Stops cloning the ChunkSectionLayer array for every visible section, every frame.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc"),
            Set.of(RendererCapability.TERRAIN_COMPILATION, RendererCapability.TERRAIN_EXTRACTION)),
    BLOCK_ENTITY_SNAPSHOT(
            "optimization.memory.blockEntitySnapshot",
            "Shared block entity snapshot",
            Category.MEMORY,
            false,
            "Copies a chunk's block entity map once per region build instead of once per section.",
            List.of("sodium", "embeddium", "vulkanmod", "bocc"),
            Set.of(RendererCapability.TERRAIN_COMPILATION, RendererCapability.SECTION_COPY)),
    PROFILING(
            "optimization.profiling",
            "Profiling and benchmark sampler",
            Category.PROFILING,
            true,
            "Collects frame, GC, latency and FCR counters for /fcr stats, the GUI and benchmark CSV files.",
            List.of(),
            Set.of()),
    SODIUM_DIRECTIONAL_VISGRAPH(
            "optimization.sodium.directionalVisGraph",
            "Sodium occlusion offload",
            Category.VISIBILITY,
            true,
            "Sends Sodium's DirectionalVisGraph opaque bitset to the Rust BFS and returns the 6x6 face mask.",
            List.of(),
            Set.of()),
    SODIUM_WORKER_PACING(
            "optimization.sodium.workerPacing",
            "Sodium worker pacing",
            Category.SCHEDULER,
            true,
            "Caps Sodium's chunk-builder workers to FCR's profile budget and tracks rebuild pacing.",
            List.of(),
            Set.of()),
    SODIUM_REDSTONE_COALESCING(
            "optimization.sodium.redstoneCoalescing",
            "Sodium rebuild coalescing",
            Category.SCHEDULER,
            true,
            "Observes rapid repeated dirty-section rebuild marks from redstone bursts and counts folded duplicates (Sodium still schedules every job).",
            List.of(),
            Set.of()),
    SODIUM_TRANSLUCENT_SORTING(
            "optimization.sodium.translucentSorting",
            "Sodium translucent sorting",
            Category.CHUNK_RENDERING,
            true,
            "Counts large translucent sorting jobs beside Sodium's authoritative sorter; the Rust contiguous sorter serves flat batch callers.",
            List.of(),
            Set.of()),
    FACP_GENERATION(
            "optimization.facp.enabled",
            "FACP generation scheduling",
            Category.SCHEDULER,
            true,
            "Adaptive Rust-backed in-flight chunk-generation cap (integrated server). Vanilla generation algorithms/results are unchanged; stands down when C2ME is present.",
            List.of(),
            Set.of());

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
    private final Set<RendererCapability> conflictingCapabilities;

    OptimizationModule(String configKey, String displayName, Category category, boolean foreignRendererSafe,
                       String description, List<String> conflictingMods, Set<RendererCapability> conflictingCapabilities) {
        this.configKey = configKey;
        this.displayName = displayName;
        this.category = category;
        this.foreignRendererSafe = foreignRendererSafe;
        this.description = description;
        this.conflictingMods = conflictingMods;
        this.conflictingCapabilities = conflictingCapabilities;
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

    public Set<RendererCapability> conflictingCapabilities() {
        return this.conflictingCapabilities;
    }

}
