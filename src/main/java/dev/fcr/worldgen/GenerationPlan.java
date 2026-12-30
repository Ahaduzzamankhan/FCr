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

    public static boolean tryFullTerrain(boolean blenderEmpty) {
        return canAccelerate(blenderEmpty);
    }

    public static boolean tryBiomes() {
        GenerationPlan plan = ACTIVE_PLAN.get();
        return plan != null && plan.isSupported() && false;
    }

    public static boolean tryBuildTerrain(boolean blenderEmpty) {
        return canAccelerate(blenderEmpty) && false;
    }

    public static boolean applyTerrainOutput(
            net.minecraft.world.level.chunk.ChunkAccess chunk,
            net.minecraft.world.level.block.state.BlockState[] palette,
            int[] outBlocks,
            int sectionsCount) {
        return applyTerrainOutput(chunk, palette, outBlocks, null, sectionsCount);
    }

    public static boolean applyTerrainOutput(
            net.minecraft.world.level.chunk.ChunkAccess chunk,
            net.minecraft.world.level.block.state.BlockState[] palette,
            int[] outBlocks,
            long[] outPost,
            int sectionsCount) {
        if (chunk == null || palette == null || outBlocks == null || sectionsCount <= 0) {
            return false;
        }
        if (outBlocks.length < sectionsCount * 4096) {
            return false;
        }
        int minSectionY = chunk.getMinSectionY();
        boolean postOk = outPost != null && outPost.length * 64 >= sectionsCount * 4096;
        for (int s = 0; s < sectionsCount; s++) {
            int sectionIndex = minSectionY == 0 ? s : s;
            net.minecraft.world.level.chunk.LevelChunkSection section = chunk.getSections()[sectionIndex];
            int base = s * 4096;
            for (int y = 0; y < 16; y++) {
                int yBase = base + (y << 8);
                for (int z = 0; z < 16; z++) {
                    int zBase = yBase + (z << 4);
                    for (int x = 0; x < 16; x++) {
                        int id = outBlocks[zBase + x];
                        if (id >= 0 && id < palette.length) {
                            section.setBlockState(x, y, z, palette[id], false);
                        }
                    }
                }
            }
            section.recalcBlockCounts();
        }
        if (postOk) {
            int minY = chunk.getMinY();
            int chunkMinX = chunk.getPos().getMinBlockX();
            int chunkMinZ = chunk.getPos().getMinBlockZ();
            for (int w = 0; w < outPost.length; w++) {
                long bits = outPost[w];
                while (bits != 0L) {
                    int b = Long.numberOfTrailingZeros(bits);
                    bits &= bits - 1;
                    int idx = (w << 6) + b;
                    int section = idx >> 12;
                    int within = idx & 4095;
                    int ly = (within >> 8) & 15;
                    int lz = (within >> 4) & 15;
                    int lx = within & 15;
                    int by = minY + section * 16 + ly;
                    markPosCompat(chunk, new net.minecraft.core.BlockPos(
                            chunkMinX + lx, by, chunkMinZ + lz));
                }
            }
        }
        net.minecraft.world.level.levelgen.Heightmap.primeHeightmaps(
                chunk,
                net.minecraft.world.level.chunk.status.ChunkStatus.FINAL_HEIGHTMAPS);
        copyHeightmapCompat(
                chunk,
                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG);
        copyHeightmapCompat(
                chunk,
                net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR,
                net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG);
        return postOk || outPost == null;
    }

    private static void markPosCompat(
            net.minecraft.world.level.chunk.ChunkAccess chunk,
            net.minecraft.core.BlockPos pos) {
        try {
            chunk.getClass().getMethod("markPosForPostProcessing", net.minecraft.core.BlockPos.class)
                    .invoke(chunk, pos);
            return;
        } catch (Throwable ignored) {
        }
        try {
            chunk.getClass().getMethod("markPosForPostprocessing", net.minecraft.core.BlockPos.class)
                    .invoke(chunk, pos);
        } catch (Throwable ignored) {
        }
    }

    private static void copyHeightmapCompat(
            net.minecraft.world.level.chunk.ChunkAccess chunk,
            net.minecraft.world.level.levelgen.Heightmap.Types dest,
            net.minecraft.world.level.levelgen.Heightmap.Types src) {
        try {
            java.lang.reflect.Method method = net.minecraft.world.level.levelgen.Heightmap.class.getMethod(
                    "copyHeightmap",
                    net.minecraft.world.level.chunk.ChunkAccess.class,
                    net.minecraft.world.level.levelgen.Heightmap.Types.class,
                    net.minecraft.world.level.levelgen.Heightmap.Types.class);
            method.invoke(null, chunk, dest, src);
            return;
        } catch (Throwable ignored) {
        }
        try {
            long[] data = chunk.getOrCreateHeightmapUnprimed(dest).getRawData();
            chunk.setHeightmap(src, data);
        } catch (Throwable ignored) {
        }
    }
}
