package dev.fcr.worldgen;

import java.util.concurrent.atomic.AtomicReference;

public final class GenerationPlan {
    public static final int CLIMATE_ENTRY_STRIDE_LONGS = 13;

    private static final AtomicReference<GenerationPlan> ACTIVE_PLAN = new AtomicReference<>();

    private final WorldgenBindings bindings;
    private final long[] climateParams;
    private final int[] climateBiomeIds;
    private final int entryCount;
    private final boolean supported;

    public GenerationPlan(
            WorldgenBindings bindings,
            long[] climateParams,
            int[] climateBiomeIds,
            int entryCount,
            boolean supported) {
        this.bindings = bindings;
        this.climateParams = climateParams;
        this.climateBiomeIds = climateBiomeIds;
        this.entryCount = entryCount;
        this.supported = supported
                && bindings != null
                && entryCount > 0
                && climateParams != null
                && climateBiomeIds != null
                && climateParams.length == entryCount * CLIMATE_ENTRY_STRIDE_LONGS
                && climateBiomeIds.length == entryCount;
    }

    public static void install(GenerationPlan plan) {
        ACTIVE_PLAN.set(plan);
    }

    public static void clear() {
        ACTIVE_PLAN.set(null);
    }

    public static GenerationPlan current() {
        return ACTIVE_PLAN.get();
    }

    public boolean isSupported() {
        return this.supported;
    }

    public WorldgenBindings bindings() {
        return this.bindings;
    }

    public int resolveNoiseBiomes(
            long[] temp,
            long[] hum,
            long[] cont,
            long[] eros,
            long[] depth,
            long[] weird,
            int sampleCount,
            int[] outBiomeIds) {
        if (!this.supported) {
            return -2;
        }
        return this.bindings.resolveNoiseBiomes(
                this.climateParams,
                this.climateBiomeIds,
                this.entryCount,
                temp,
                hum,
                cont,
                eros,
                depth,
                weird,
                sampleCount,
                outBiomeIds);
    }

    public int upscaleBiomes(
            int[] paddedNoiseBiomes,
            int sectionsCount,
            int minQuartX,
            int minQuartY,
            int minQuartZ,
            long biomeZoomSeed,
            int[] outSections) {
        if (!this.supported) {
            return -2;
        }
        return this.bindings.upscaleBiomes(
                paddedNoiseBiomes,
                sectionsCount,
                minQuartX,
                minQuartY,
                minQuartZ,
                biomeZoomSeed,
                outSections);
    }

    public static boolean canAccelerate(boolean blenderEmpty) {
        if (!blenderEmpty) {
            return false;
        }
        GenerationPlan plan = ACTIVE_PLAN.get();
        return plan != null && plan.isSupported();
    }

    public static boolean tryNoiseBiomes(boolean blenderEmpty) {
        return canAccelerate(blenderEmpty) && false;
    }

    public static boolean tryBiomes() {
        GenerationPlan plan = ACTIVE_PLAN.get();
        return plan != null && plan.isSupported() && false;
    }

    public static boolean tryBuildTerrain(boolean blenderEmpty) {
        return canAccelerate(blenderEmpty) && false;
    }
}
