package dev.fcr.integration.mixin;

import dev.fcr.core.optimization.OptimizationModule;

import java.util.Map;
import java.util.Set;

/** Maps each remaining mixin class to the module that owns it. */
public final class MixinBindings {
    private static final Map<String, OptimizationModule> BINDINGS = Map.ofEntries(
            Map.entry("FacpDispatcherCapMixin", OptimizationModule.FACP_GENERATION),
            Map.entry("SodiumChunkBuilderMixin", OptimizationModule.SODIUM_WORKER_PACING),
            Map.entry("SodiumChunkJobProfileMixin", OptimizationModule.PROFILING),
            Map.entry("LevelRendererFrameMixin", OptimizationModule.PROFILING),
            Map.entry("SodiumRedstoneCoalescerMixin", OptimizationModule.SODIUM_REDSTONE_COALESCING),
            Map.entry("SodiumDirectionalVisGraphMixin", OptimizationModule.SODIUM_DIRECTIONAL_VISGRAPH),
            Map.entry("SodiumSortingTaskMixin", OptimizationModule.SODIUM_TRANSLUCENT_SORTING),
            Map.entry("SectionCopySnapshotMixin", OptimizationModule.BLOCK_ENTITY_SNAPSHOT),
            Map.entry("RenderRegionCacheEpochMixin", OptimizationModule.BLOCK_ENTITY_SNAPSHOT),
            Map.entry("CompileTaskProfileMixin", OptimizationModule.PROFILING));

    /** UI mixins that stay active independently of optimization modules. */
    private static final Set<String> ALWAYS_APPLIED = Set.of("FcrDebugEntriesMixin", "FcrDebugEntryListMixin");

    /** Sodium hooks: applied only when the Sodium family is loaded and the module is active. */
    private static final Set<String> SODIUM_INTEGRATION = Set.of(
            "SodiumChunkBuilderMixin", "SodiumRedstoneCoalescerMixin",
            "SodiumDirectionalVisGraphMixin", "SodiumSortingTaskMixin");

    private MixinBindings() {
    }

    public static boolean isAlwaysApplied(String mixinSimpleName) {
        return ALWAYS_APPLIED.contains(mixinSimpleName);
    }

    public static boolean isSodiumIntegration(String mixinSimpleName) {
        return SODIUM_INTEGRATION.contains(mixinSimpleName);
    }

    public static OptimizationModule moduleFor(String mixinSimpleName) {
        return BINDINGS.get(mixinSimpleName);
    }
}
