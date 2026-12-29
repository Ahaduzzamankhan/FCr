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

    //? if >=26.4 {
    public static boolean applyTerrainOutput(
            net.minecraft.world.level.chunk.ChunkAccess chunk,
            net.minecraft.world.level.block.state.BlockState[] palette,
            int[] outBlocks,
            int sectionsCount) {
        if (chunk == null || palette == null || outBlocks == null || sectionsCount <= 0) {
            return false;
        }
        if (outBlocks.length < sectionsCount * 4096) {
            return false;
        }
        net.minecraft.world.level.chunk.LevelChunkSection[] sections = chunk.getSections();
        if (sections.length < sectionsCount) {
            return false;
        }
        for (int s = 0; s < sectionsCount; s++) {
            net.minecraft.world.level.chunk.LevelChunkSection section = sections[s];
            int base = s * 4096;
            boolean allAir = true;
            for (int i = 0; i < 4096; i++) {
                if (outBlocks[base + i] != 0) {
                    allAir = false;
                    break;
                }
            }
            if (allAir) {
                continue;
            }
            for (int y = 0; y < 16; y++) {
                int yBase = base + (y << 8);
                for (int z = 0; z < 16; z++) {
                    int zBase = yBase + (z << 4);
                    for (int x = 0; x < 16; x++) {
                        int id = outBlocks[zBase + x];
                        if (id > 0 && id < palette.length) {
                            section.setBlockState(x, y, z, palette[id], false);
                        }
                    }
                }
            }
            section.recalcBlockCounts();
        }
        net.minecraft.world.level.levelgen.Heightmap.primeHeightmaps(
                chunk,
                java.util.EnumSet.of(
                        net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG,
                        net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG,
                        net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                        net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES));
        return true;
    }
    //?}
}
