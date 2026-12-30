package dev.fcr.worldgen;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Optional;

public final class WorldgenBindings implements AutoCloseable {
    public static final int SUPPORTED_WORLDGEN_ABI = 1;
    public static final int WG_OK = 0;

    private final Arena arena;
    private final int abi;
    private final MethodHandle abiVersion;
    private final MethodHandle noiseBiomes;
    private final MethodHandle upscaleBiomes;
    private final MethodHandle carveEllipsoidBatch;
    private final MethodHandle buildTerrainPlan;
    private final MethodHandle createTerrainPlan;
    private final MethodHandle destroyTerrainPlan;
    private final MethodHandle buildChunkV2;
    private final MethodHandle createBiomePlan;
    private final MethodHandle destroyBiomePlan;
    private final MethodHandle resolveNoiseBiomesV2;
    private final MethodHandle buildChunkV3;

    private WorldgenBindings(
            Arena arena,
            int abi,
            MethodHandle abiVersion,
            MethodHandle noiseBiomes,
            MethodHandle upscaleBiomes,
            MethodHandle carveEllipsoidBatch,
            MethodHandle buildTerrainPlan,
            MethodHandle createTerrainPlan,
            MethodHandle destroyTerrainPlan,
            MethodHandle buildChunkV2,
            MethodHandle createBiomePlan,
            MethodHandle destroyBiomePlan,
            MethodHandle resolveNoiseBiomesV2,
            MethodHandle buildChunkV3) {
        this.arena = arena;
        this.abi = abi;
        this.abiVersion = abiVersion;
        this.noiseBiomes = noiseBiomes;
        this.upscaleBiomes = upscaleBiomes;
        this.carveEllipsoidBatch = carveEllipsoidBatch;
        this.buildTerrainPlan = buildTerrainPlan;
        this.createTerrainPlan = createTerrainPlan;
        this.destroyTerrainPlan = destroyTerrainPlan;
        this.buildChunkV2 = buildChunkV2;
        this.createBiomePlan = createBiomePlan;
        this.destroyBiomePlan = destroyBiomePlan;
        this.resolveNoiseBiomesV2 = resolveNoiseBiomesV2;
        this.buildChunkV3 = buildChunkV3;
    }

    public static Optional<WorldgenBindings> tryLoad(SymbolLookup lookup) {
        if (lookup == null) {
            return Optional.empty();
        }
        Linker linker = Linker.nativeLinker();
        Arena arena = Arena.ofShared();
        try {
            Optional<MemorySegment> abiSym = lookup.find("fcr_worldgen_abi_version");
            Optional<MemorySegment> noiseSym = lookup.find("fcr_chunk_gen_noise_biomes");
            Optional<MemorySegment> upscaleSym = lookup.find("fcr_worldgen_upscale_biomes");
            Optional<MemorySegment> carveSym = lookup.find("fcr_worldgen_carve_ellipsoid_batch");
            if (abiSym.isEmpty() || noiseSym.isEmpty() || upscaleSym.isEmpty() || carveSym.isEmpty()) {
                arena.close();
                return Optional.empty();
            }

            MethodHandle abiVersion = linker.downcallHandle(
                    abiSym.get(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT));
            int abi = (int) abiVersion.invokeExact();
            if (abi != SUPPORTED_WORLDGEN_ABI) {
                arena.close();
                return Optional.empty();
            }

            MethodHandle noiseBiomes = linker.downcallHandle(
                    noiseSym.get(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS));

            MethodHandle upscaleBiomes = linker.downcallHandle(
                    upscaleSym.get(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_LONG,
                            ValueLayout.ADDRESS));

            MethodHandle carveEllipsoidBatch = linker.downcallHandle(
                    carveSym.get(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS));

            MethodHandle buildTerrainPlan = lookup.find("fcr_worldgen_build_terrain_plan")
                    .map(sym -> linker.downcallHandle(
                            sym,
                            FunctionDescriptor.of(
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_BYTE,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS)))
                    .orElse(null);

            MethodHandle createTerrainPlan = lookup.find("fcr_worldgen_create_terrain_plan")
                    .map(sym -> linker.downcallHandle(
                            sym,
                            FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)))
                    .orElse(null);
            MethodHandle destroyTerrainPlan = lookup.find("fcr_worldgen_destroy_terrain_plan")
                    .map(sym -> linker.downcallHandle(
                            sym,
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG)))
                    .orElse(null);
            MethodHandle buildChunkV2 = lookup.find("fcr_worldgen_build_chunk_v2")
                    .map(sym -> linker.downcallHandle(
                            sym,
                            FunctionDescriptor.of(
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_LONG,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT)))
                    .orElse(null);

            MethodHandle buildChunkV3 = lookup.find("fcr_worldgen_build_chunk_v3")
                    .map(sym -> linker.downcallHandle(
                            sym,
                            FunctionDescriptor.of(
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_LONG,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS,
                                    ValueLayout.JAVA_INT)))
                    .orElse(null);

            MethodHandle createBiomePlan = lookup.find("fcr_worldgen_create_biome_plan")
                    .map(sym -> linker.downcallHandle(
                            sym,
                            FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)))
                    .orElse(null);
            MethodHandle destroyBiomePlan = lookup.find("fcr_worldgen_destroy_biome_plan")
                    .map(sym -> linker.downcallHandle(
                            sym,
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG)))
                    .orElse(null);
            MethodHandle resolveNoiseBiomesV2 = lookup.find("fcr_worldgen_resolve_noise_biomes_v2")
                    .map(sym -> linker.downcallHandle(
                            sym,
                            FunctionDescriptor.of(
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_LONG,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS)))
                    .orElse(null);

            return Optional.of(new WorldgenBindings(
                    arena, abi, abiVersion, noiseBiomes, upscaleBiomes, carveEllipsoidBatch, buildTerrainPlan,
                    createTerrainPlan, destroyTerrainPlan, buildChunkV2,
                    createBiomePlan, destroyBiomePlan, resolveNoiseBiomesV2, buildChunkV3));
        } catch (Throwable ignored) {
            try {
                arena.close();
            } catch (Throwable closeIgnored) {
            }
            return Optional.empty();
        }
    }

    public int abiVersion() {
        return this.abi;
    }

    public boolean supportsTerrainPlan() {
        return this.buildTerrainPlan != null;
    }

    public boolean supportsFullTerrain() {
        return this.createTerrainPlan != null && this.destroyTerrainPlan != null && this.buildChunkV2 != null;
    }

    public boolean supportsBeardierTerrain() {
        return this.buildChunkV3 != null;
    }

    public boolean supportsBiomePlan() {
        return this.createBiomePlan != null && this.destroyBiomePlan != null && this.resolveNoiseBiomesV2 != null;
    }

    public long createBiomePlan(byte[] planBytes) {
        if (this.createBiomePlan == null || planBytes == null || planBytes.length == 0) {
            return 0L;
        }
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pData = callArena.allocateFrom(ValueLayout.JAVA_BYTE, planBytes);
            return (long) this.createBiomePlan.invokeExact(pData, planBytes.length);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public int destroyBiomePlan(long handle) {
        if (this.destroyBiomePlan == null || handle == 0L) {
            return WG_OK;
        }
        try {
            return (int) this.destroyBiomePlan.invokeExact(handle);
        } catch (Throwable ignored) {
            return -3;
        }
    }

    public int resolveNoiseBiomesV2(
            long handle,
            int minQuartX,
            int minQuartY,
            int minQuartZ,
            int sizeX,
            int sizeY,
            int sizeZ,
            int[] outIds) {
        if (this.resolveNoiseBiomesV2 == null || handle == 0L || outIds == null) {
            return -2;
        }
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pOut = callArena.allocate(ValueLayout.JAVA_INT, outIds.length);
            int rc = (int) this.resolveNoiseBiomesV2.invokeExact(
                    handle,
                    minQuartX,
                    minQuartY,
                    minQuartZ,
                    sizeX,
                    sizeY,
                    sizeZ,
                    pOut);
            if (rc == WG_OK) {
                MemorySegment.copy(pOut, ValueLayout.JAVA_INT, 0, outIds, 0, outIds.length);
            }
            return rc;
        } catch (Throwable ignored) {
            return -3;
        }
    }

    public long createTerrainPlan(byte[] planBytes) {
        if (this.createTerrainPlan == null || planBytes == null || planBytes.length == 0) {
            return 0L;
        }
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pData = callArena.allocateFrom(ValueLayout.JAVA_BYTE, planBytes);
            return (long) this.createTerrainPlan.invokeExact(pData, planBytes.length);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public int destroyTerrainPlan(long handle) {
        if (this.destroyTerrainPlan == null || handle == 0L) {
            return WG_OK;
        }
        try {
            return (int) this.destroyTerrainPlan.invokeExact(handle);
        } catch (Throwable ignored) {
            return -3;
        }
    }

    public int buildChunkV2(
            long handle,
            int chunkMinX,
            int chunkMinZ,
            int sectionsCount,
            long[] carveWords,
            int carveWordsPerCol,
            short[] biomeIds,
            long[] biomeHashes,
            float[] biomeTemps,
            byte[] biomeMods,
            int[] outBlocks,
            long[] outPost) {
        if (this.buildChunkV2 == null || handle == 0L) {
            return -2;
        }
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pCarve = carveWords != null && carveWords.length > 0
                    ? callArena.allocateFrom(ValueLayout.JAVA_LONG, carveWords)
                    : MemorySegment.NULL;
            MemorySegment pIds = callArena.allocateFrom(ValueLayout.JAVA_SHORT, biomeIds);
            MemorySegment pHashes = callArena.allocateFrom(ValueLayout.JAVA_LONG, biomeHashes);
            MemorySegment pTemps = callArena.allocateFrom(ValueLayout.JAVA_FLOAT, biomeTemps);
            MemorySegment pMods = callArena.allocateFrom(ValueLayout.JAVA_BYTE, biomeMods);
            MemorySegment pOutBlocks = callArena.allocate(ValueLayout.JAVA_INT, outBlocks.length);
            MemorySegment pOutPost = callArena.allocate(ValueLayout.JAVA_LONG, outPost.length);
            int rc = (int) this.buildChunkV2.invokeExact(
                    handle,
                    chunkMinX,
                    chunkMinZ,
                    sectionsCount,
                    pCarve,
                    carveWordsPerCol,
                    pIds,
                    pHashes,
                    pTemps,
                    pMods,
                    biomeHashes.length,
                    pOutBlocks,
                    pOutPost,
                    outPost.length);
            if (rc == WG_OK) {
                MemorySegment.copy(pOutBlocks, ValueLayout.JAVA_INT, 0, outBlocks, 0, outBlocks.length);
                MemorySegment.copy(pOutPost, ValueLayout.JAVA_LONG, 0, outPost, 0, outPost.length);
            }
            return rc;
        } catch (Throwable ignored) {
            return -3;
        }
    }

    public int buildChunkV3(
            long handle,
            int chunkMinX,
            int chunkMinZ,
            int sectionsCount,
            long[] carveWords,
            int carveWordsPerCol,
            short[] biomeIds,
            long[] biomeHashes,
            float[] biomeTemps,
            byte[] biomeMods,
            int[] outBlocks,
            long[] outPost,
            int chunkMinY,
            float[] beardier) {
        if (this.buildChunkV3 == null || handle == 0L) {
            return -2;
        }
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pCarve = carveWords != null && carveWords.length > 0
                    ? callArena.allocateFrom(ValueLayout.JAVA_LONG, carveWords)
                    : MemorySegment.NULL;
            MemorySegment pIds = callArena.allocateFrom(ValueLayout.JAVA_SHORT, biomeIds);
            MemorySegment pHashes = callArena.allocateFrom(ValueLayout.JAVA_LONG, biomeHashes);
            MemorySegment pTemps = callArena.allocateFrom(ValueLayout.JAVA_FLOAT, biomeTemps);
            MemorySegment pMods = callArena.allocateFrom(ValueLayout.JAVA_BYTE, biomeMods);
            MemorySegment pOutBlocks = callArena.allocate(ValueLayout.JAVA_INT, outBlocks.length);
            MemorySegment pOutPost = callArena.allocate(ValueLayout.JAVA_LONG, outPost.length);
            MemorySegment pBeardier = beardier != null && beardier.length > 0
                    ? callArena.allocateFrom(ValueLayout.JAVA_FLOAT, beardier)
                    : MemorySegment.NULL;
            int beardierLen = beardier != null ? beardier.length : 0;
            int rc = (int) this.buildChunkV3.invokeExact(
                    handle,
                    chunkMinX,
                    chunkMinZ,
                    sectionsCount,
                    pCarve,
                    carveWordsPerCol,
                    pIds,
                    pHashes,
                    pTemps,
                    pMods,
                    biomeHashes.length,
                    pOutBlocks,
                    pOutPost,
                    outPost.length,
                    chunkMinY,
                    pBeardier,
                    beardierLen);
            if (rc == WG_OK) {
                MemorySegment.copy(pOutBlocks, ValueLayout.JAVA_INT, 0, outBlocks, 0, outBlocks.length);
                MemorySegment.copy(pOutPost, ValueLayout.JAVA_LONG, 0, outPost, 0, outPost.length);
            }
            return rc;
        } catch (Throwable ignored) {
            return -3;
        }
    }

    public int resolveNoiseBiomes(
            long[] climateParams,
            int[] climateBiomeIds,
            int entryCount,
            long[] temp,
            long[] hum,
            long[] cont,
            long[] eros,
            long[] depth,
            long[] weird,
            int sampleCount,
            int[] outBiomeIds) {
        if (sampleCount <= 0) {
            return WG_OK;
        }
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pParams = callArena.allocateFrom(ValueLayout.JAVA_LONG, climateParams);
            MemorySegment pIds = callArena.allocateFrom(ValueLayout.JAVA_INT, climateBiomeIds);
            MemorySegment pTemp = callArena.allocateFrom(ValueLayout.JAVA_LONG, temp);
            MemorySegment pHum = callArena.allocateFrom(ValueLayout.JAVA_LONG, hum);
            MemorySegment pCont = callArena.allocateFrom(ValueLayout.JAVA_LONG, cont);
            MemorySegment pEros = callArena.allocateFrom(ValueLayout.JAVA_LONG, eros);
            MemorySegment pDepth = callArena.allocateFrom(ValueLayout.JAVA_LONG, depth);
            MemorySegment pWeird = callArena.allocateFrom(ValueLayout.JAVA_LONG, weird);
            MemorySegment pOut = callArena.allocate(ValueLayout.JAVA_INT, sampleCount);
            int rc = (int) this.noiseBiomes.invokeExact(
                    pParams, pIds, entryCount, pTemp, pHum, pCont, pEros, pDepth, pWeird, sampleCount, pOut);
            if (rc == WG_OK) {
                MemorySegment.copy(pOut, ValueLayout.JAVA_INT, 0, outBiomeIds, 0, sampleCount);
            }
            return rc;
        } catch (Throwable ignored) {
            return -3;
        }
    }

    public int upscaleBiomes(
            int[] paddedNoiseBiomes,
            int sectionsCount,
            int minQuartX,
            int minQuartY,
            int minQuartZ,
            long biomeZoomSeed,
            int[] outSections) {
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pIn = callArena.allocateFrom(ValueLayout.JAVA_INT, paddedNoiseBiomes);
            MemorySegment pOut = callArena.allocate(ValueLayout.JAVA_INT, outSections.length);
            int rc = (int) this.upscaleBiomes.invokeExact(
                    pIn, sectionsCount, minQuartX, minQuartY, minQuartZ, biomeZoomSeed, pOut);
            if (rc == WG_OK) {
                MemorySegment.copy(pOut, ValueLayout.JAVA_INT, 0, outSections, 0, outSections.length);
            }
            return rc;
        } catch (Throwable ignored) {
            return -3;
        }
    }

    public int carveEllipsoidBatch(
            int minY,
            int maxY,
            int chunkMinX,
            int chunkMinZ,
            double[] ellipsoids,
            int count,
            int[] outCarvedCells) {
        if (count <= 0) {
            outCarvedCells[0] = 0;
            return WG_OK;
        }
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pEllipsoids = callArena.allocateFrom(ValueLayout.JAVA_DOUBLE, ellipsoids);
            MemorySegment pOut = callArena.allocate(ValueLayout.JAVA_INT, 1);
            int rc = (int) this.carveEllipsoidBatch.invokeExact(
                    minY, maxY, chunkMinX, chunkMinZ, pEllipsoids, count, pOut);
            if (rc == WG_OK) {
                outCarvedCells[0] = pOut.get(ValueLayout.JAVA_INT, 0);
            }
            return rc;
        } catch (Throwable ignored) {
            return -3;
        }
    }

    public int buildTerrainPlan(
            int[] stackLayerCounts,
            double[] layersF64,
            float[] programNodesF32,
            int nodeCount,
            int finalDensityRoot,
            int[] surfaceOpsI32,
            int surfaceOpCount,
            byte[] blockFlagsU8,
            int blockFlagCount,
            int seaLevel,
            int lavaLevel,
            int waterStateId,
            int lavaStateId,
            boolean fluidsEnabled,
            int defaultBlockId,
            int sectionsCount,
            int chunkMinX,
            int minY,
            int chunkMinZ,
            int[] outBlocks,
            short[] outCounters,
            int[] outHeightmaps) {
        if (this.buildTerrainPlan == null) {
            return -2;
        }
        try (Arena callArena = Arena.ofConfined()) {
            MemorySegment pStackCounts = stackLayerCounts.length > 0
                    ? callArena.allocateFrom(ValueLayout.JAVA_INT, stackLayerCounts)
                    : MemorySegment.NULL;
            MemorySegment pLayers = layersF64.length > 0
                    ? callArena.allocateFrom(ValueLayout.JAVA_DOUBLE, layersF64)
                    : MemorySegment.NULL;
            MemorySegment pNodes = callArena.allocateFrom(ValueLayout.JAVA_FLOAT, programNodesF32);
            MemorySegment pOps = surfaceOpsI32.length > 0
                    ? callArena.allocateFrom(ValueLayout.JAVA_INT, surfaceOpsI32)
                    : MemorySegment.NULL;
            MemorySegment pFlags = blockFlagsU8.length > 0
                    ? callArena.allocateFrom(ValueLayout.JAVA_BYTE, blockFlagsU8)
                    : MemorySegment.NULL;
            MemorySegment pOutBlocks = callArena.allocate(ValueLayout.JAVA_INT, outBlocks.length);
            MemorySegment pOutCounters = callArena.allocate(ValueLayout.JAVA_SHORT, outCounters.length);
            MemorySegment pOutHeightmaps = callArena.allocate(ValueLayout.JAVA_INT, outHeightmaps.length);

            int rc = (int) this.buildTerrainPlan.invokeExact(
                    pStackCounts,
                    stackLayerCounts.length,
                    pLayers,
                    layersF64.length / 5,
                    pNodes,
                    nodeCount,
                    finalDensityRoot,
                    pOps,
                    surfaceOpCount,
                    pFlags,
                    blockFlagCount,
                    seaLevel,
                    lavaLevel,
                    waterStateId,
                    lavaStateId,
                    (byte) (fluidsEnabled ? 1 : 0),
                    defaultBlockId,
                    sectionsCount,
                    chunkMinX,
                    minY,
                    chunkMinZ,
                    pOutBlocks,
                    pOutCounters,
                    pOutHeightmaps);
            if (rc == WG_OK) {
                MemorySegment.copy(pOutBlocks, ValueLayout.JAVA_INT, 0, outBlocks, 0, outBlocks.length);
                MemorySegment.copy(pOutCounters, ValueLayout.JAVA_SHORT, 0, outCounters, 0, outCounters.length);
                MemorySegment.copy(pOutHeightmaps, ValueLayout.JAVA_INT, 0, outHeightmaps, 0, outHeightmaps.length);
            }
            return rc;
        } catch (Throwable ignored) {
            return -3;
        }
    }

    @Override
    public void close() {
        try {
            this.arena.close();
        } catch (Throwable ignored) {
        }
    }
}
