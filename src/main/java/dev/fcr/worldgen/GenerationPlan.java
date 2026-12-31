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
        boolean postOk = outPost != null && outPost.length * 64 >= sectionsCount * 4096;
        if (outPost != null && !postOk) {
            return false;
        }
        net.minecraft.world.level.chunk.LevelChunkSection[] sections = chunk.getSections();
        int limit = Math.min(sectionsCount, sections.length);
        for (int s = 0; s < limit; s++) {
            net.minecraft.world.level.chunk.LevelChunkSection section = sections[s];
            int base = s * 4096;
            boolean sectionEmpty = section.hasOnlyAir();
            boolean anyWritten = false;
            int firstId = outBlocks[base];
            boolean allAir = firstId == 0;
            if (allAir) {
                for (int i = 1; i < 4096; i++) {
                    if (outBlocks[base + i] != 0) {
                        allAir = false;
                        break;
                    }
                }
            }
            if (allAir && sectionEmpty) {
                continue;
            }
            for (int y = 0; y < 16; y++) {
                int yBase = base + (y << 8);
                for (int z = 0; z < 16; z++) {
                    int zBase = yBase + (z << 4);
                    for (int x = 0; x < 16; x++) {
                        int id = outBlocks[zBase + x];
                        if (sectionEmpty && id == 0) {
                            continue;
                        }
                        if (id >= 0 && id < palette.length) {
                            section.setBlockState(x, y, z, palette[id], false);
                            anyWritten = true;
                        }
                    }
                }
            }
            if (anyWritten) {
                section.recalcBlockCounts();
            }
        }
        if (postOk) {
            int minY = chunk.getMinY();
            int chunkMinX = chunk.getPos().getMinBlockX();
            int chunkMinZ = chunk.getPos().getMinBlockZ();
            java.lang.reflect.Method markMethod = resolveMarkPosMethod(chunk.getClass());
            for (int w = 0; w < outPost.length; w++) {
                long bits = outPost[w];
                while (bits != 0L) {
                    int b = Long.numberOfTrailingZeros(bits);
                    bits &= bits - 1;
                    int idx = (w << 6) + b;
                    if (idx >= sectionsCount * 4096) {
                        continue;
                    }
                    int section = idx >> 12;
                    int within = idx & 4095;
                    int ly = (within >> 8) & 15;
                    int lz = (within >> 4) & 15;
                    int lx = within & 15;
                    int by = minY + section * 16 + ly;
                    if (markMethod != null) {
                        try {
                            markMethod.invoke(chunk, new net.minecraft.core.BlockPos(
                                    chunkMinX + lx, by, chunkMinZ + lz));
                        } catch (Throwable ignored) {
                        }
                    }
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
        return true;
    }

    private static volatile Class<?> CACHED_MARK_POS_CLASS;
    private static volatile java.lang.reflect.Method CACHED_MARK_POS_METHOD;
    private static volatile boolean COPY_HEIGHTMAP_LOOKUP_DONE;
    private static volatile java.lang.reflect.Method CACHED_COPY_HEIGHTMAP_METHOD;

    private static java.lang.reflect.Method resolveMarkPosMethod(Class<?> chunkClass) {
        if (CACHED_MARK_POS_CLASS == chunkClass) {
            return CACHED_MARK_POS_METHOD;
        }
        java.lang.reflect.Method found = null;
        try {
            found = chunkClass.getMethod("markPosForPostProcessing", net.minecraft.core.BlockPos.class);
        } catch (Throwable ignored) {
        }
        CACHED_MARK_POS_CLASS = chunkClass;
        CACHED_MARK_POS_METHOD = found;
        return found;
    }

    private static void copyHeightmapCompat(
            net.minecraft.world.level.chunk.ChunkAccess chunk,
            net.minecraft.world.level.levelgen.Heightmap.Types dest,
            net.minecraft.world.level.levelgen.Heightmap.Types src) {
        if (!COPY_HEIGHTMAP_LOOKUP_DONE) {
            java.lang.reflect.Method found = null;
            try {
                found = net.minecraft.world.level.levelgen.Heightmap.class.getMethod(
                        "copyHeightmap",
                        net.minecraft.world.level.chunk.ChunkAccess.class,
                        net.minecraft.world.level.levelgen.Heightmap.Types.class,
                        net.minecraft.world.level.levelgen.Heightmap.Types.class);
            } catch (Throwable ignored) {
            }
            CACHED_COPY_HEIGHTMAP_METHOD = found;
            COPY_HEIGHTMAP_LOOKUP_DONE = true;
        }
        java.lang.reflect.Method method = CACHED_COPY_HEIGHTMAP_METHOD;
        if (method != null) {
            try {
                method.invoke(null, chunk, dest, src);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            long[] data = chunk.getOrCreateHeightmapUnprimed(src).getRawData();
            chunk.setHeightmap(dest, data);
        } catch (Throwable ignored) {
        }
    }
}
