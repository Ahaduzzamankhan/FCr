package dev.fcr.integration.mixin;

import dev.fcr.core.optimization.OptimizationModule;

import java.util.Map;
import java.util.Set;

/** Maps each mixin class to the module that owns it. The mixin config plugin uses this table. */
public final class MixinBindings {
    private static final Map<String, OptimizationModule> BINDINGS = Map.ofEntries(
            Map.entry("SectionTaskDynamicQueueMixin", OptimizationModule.SCHEDULER_QUEUE),
            Map.entry("SectionTaskAccessMixin", OptimizationModule.SCHEDULER_QUEUE),
            Map.entry("CompileTaskSpinMixin", OptimizationModule.SPIN_BACKOFF),
            Map.entry("ResortTaskSpinMixin", OptimizationModule.SPIN_BACKOFF),
            Map.entry("SectionOcclusionGraphFrustumMixin", OptimizationModule.FRUSTUM_REUSE),
            Map.entry("LevelExtractorFrustumMixin", OptimizationModule.FRUSTUM_REUSE),
            Map.entry("FrustumVisibilityMixin", OptimizationModule.FRUSTUM_REUSE),
            Map.entry("VisGraphMixin", OptimizationModule.VISGRAPH_FAST),
            Map.entry("VisibilitySetMixin", OptimizationModule.VISGRAPH_FAST),
            Map.entry("CompiledSectionMeshMixin", OptimizationModule.MESH_FAST_LOOKUP),
            Map.entry("LevelRendererLayerArrayMixin", OptimizationModule.LAYER_ARRAY_CACHE),
            Map.entry("SectionCopySnapshotMixin", OptimizationModule.BLOCK_ENTITY_SNAPSHOT),
            Map.entry("RenderRegionCacheEpochMixin", OptimizationModule.BLOCK_ENTITY_SNAPSHOT),
            Map.entry("CompileTaskProfileMixin", OptimizationModule.PROFILING),
            Map.entry("LevelRendererFrameMixin", OptimizationModule.PROFILING));

    /** Mixins that are part of the UI and stay active for engine operation independence. */
    private static final Set<String> ALWAYS_APPLIED = Set.of("PauseScreenMixin", "FcrDebugOverlayMixin");

    /** Sodium compatibility mixins, applied only while FCR owns rendering and Sodium is bypassed. */
    private static final Set<String> SODIUM_COMPAT = Set.of("SodiumTextureAtlasCompatMixin");

    /** Sodium pacing/telemetry mixins, applied only when Sodium is loaded and owns terrain rendering. */
    private static final Set<String> SODIUM_COOP = Set.of("SodiumChunkBuilderMixin");

    /** Primary-renderer integration mixins, applied only while FCR owns the primary renderer. */
    private static final Set<String> PRIMARY_ONLY = Set.of(
            "CompileTaskPrimaryMixin", "ChunkSectionsToRenderPrimaryMixin", "SectionRenderAccessor",
            "SectionRenderDispatcherAccessor");

    private MixinBindings() {
    }

    public static boolean isAlwaysApplied(String mixinSimpleName) {
        return ALWAYS_APPLIED.contains(mixinSimpleName);
    }

    public static boolean isSodiumCompat(String mixinSimpleName) {
        return SODIUM_COMPAT.contains(mixinSimpleName);
    }

    public static boolean isSodiumCoop(String mixinSimpleName) {
        return SODIUM_COOP.contains(mixinSimpleName);
    }

    public static boolean isPrimaryOnly(String mixinSimpleName) {
        return PRIMARY_ONLY.contains(mixinSimpleName);
    }

    public static OptimizationModule moduleFor(String mixinSimpleName) {
        return BINDINGS.get(mixinSimpleName);
    }
}
