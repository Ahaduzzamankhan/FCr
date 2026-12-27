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
            Map.entry("VisGraphMixin", OptimizationModule.VISGRAPH_FAST),
            Map.entry("VisibilitySetMixin", OptimizationModule.VISGRAPH_FAST),
            Map.entry("CompiledSectionMeshMixin", OptimizationModule.MESH_FAST_LOOKUP),
            Map.entry("LevelRendererLayerArrayMixin", OptimizationModule.LAYER_ARRAY_CACHE),
            Map.entry("SectionCopySnapshotMixin", OptimizationModule.BLOCK_ENTITY_SNAPSHOT),
            Map.entry("RenderRegionCacheEpochMixin", OptimizationModule.BLOCK_ENTITY_SNAPSHOT),
            Map.entry("CompileTaskProfileMixin", OptimizationModule.PROFILING),
            Map.entry("LevelRendererFrameMixin", OptimizationModule.PROFILING));

    /** Mixins that are part of the UI and stay active for engine operation independence. */
    private static final Set<String> ALWAYS_APPLIED = Set.of("PauseScreenMixin");

    private MixinBindings() {
    }

    public static boolean isAlwaysApplied(String mixinSimpleName) {
        return ALWAYS_APPLIED.contains(mixinSimpleName);
    }

    public static OptimizationModule moduleFor(String mixinSimpleName) {
        return BINDINGS.get(mixinSimpleName);
    }
}
