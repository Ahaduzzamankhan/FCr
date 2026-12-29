package dev.fcr.worldgen;

//? if >=26.4 {
import dev.fcr.compatibility.nativebridge.NativeEngine;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.RandomState;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public final class NativeBiomeResolver implements BiomeResolver {
    private static final int QUARTS_PER_SECTION = 4;
    private static final int PADDED_XZ = 6;
    private static final int SECTION_BLOCKS = 4096;

    private final List<Holder<Biome>> palette;
    private final int[] upscaledSections;
    private final int minSectionY;
    private final int sectionsCount;

    private NativeBiomeResolver(
            List<Holder<Biome>> palette,
            int[] upscaledSections,
            int minSectionY,
            int sectionsCount) {
        this.palette = palette;
        this.upscaledSections = upscaledSections;
        this.minSectionY = minSectionY;
        this.sectionsCount = sectionsCount;
    }

    public static CompletableFuture<ChunkAccess> tryCreateBiomes(
            NoiseBiomeResolver noiseBiomeResolver,
            RandomState randomState,
            ChunkAccess chunk) {
        WorldgenBindings bindings = NativeEngine.worldgen();
        if (bindings == null) {
            return null;
        }
        int sectionsCount = chunk.getSectionsCount();
        if (sectionsCount <= 0) {
            return null;
        }
        long biomeZoomSeed = BiomeManager.obfuscateSeed(randomState.seed());
        return CompletableFuture.supplyAsync(() -> {
            NativeBiomeResolver resolver = build(bindings, chunk, noiseBiomeResolver, biomeZoomSeed);
            if (resolver == null) {
                chunk.fillBiomes(new net.minecraft.world.level.biome.CachedChunkBiomeResolver(
                        chunk, noiseBiomeResolver, biomeZoomSeed));
                return chunk;
            }
            chunk.fillBiomes(resolver);
            return chunk;
        }, Util.backgroundExecutor().forName("fcrCreateBiomes"));
    }

    private static NativeBiomeResolver build(
            WorldgenBindings bindings,
            ChunkAccess chunk,
            NoiseBiomeResolver noiseBiomeResolver,
            long biomeZoomSeed) {
        int sectionsCount = chunk.getSectionsCount();
        int minSectionY = chunk.getMinSectionY();
        int minQuartX = QuartPos.fromSection(chunk.getPos().x()) - 1;
        int minQuartY = QuartPos.fromSection(minSectionY) - 1;
        int minQuartZ = QuartPos.fromSection(chunk.getPos().z()) - 1;
        int ySize = sectionsCount * QUARTS_PER_SECTION + 2;

        int[] paddedIds = new int[PADDED_XZ * PADDED_XZ * ySize];
        List<Holder<Biome>> palette = new ArrayList<>(8);
        IdentityHashMap<Holder<Biome>, Integer> lookup = new IdentityHashMap<>(16);

        for (int x = 0; x < PADDED_XZ; ++x) {
            int qx = minQuartX + x;
            for (int z = 0; z < PADDED_XZ; ++z) {
                int qz = minQuartZ + z;
                int base = (x * PADDED_XZ + z) * ySize;
                for (int y = 0; y < ySize; ++y) {
                    Holder<Biome> holder = noiseBiomeResolver.getNoiseBiome(qx, minQuartY + y, qz);
                    Integer id = lookup.get(holder);
                    if (id == null) {
                        id = palette.size();
                        palette.add(holder);
                        lookup.put(holder, id);
                    }
                    paddedIds[base + y] = id;
                }
            }
        }

        int[] outSections = new int[sectionsCount * SECTION_BLOCKS];
        int rc = bindings.upscaleBiomes(
                paddedIds,
                sectionsCount,
                minQuartX,
                minQuartY,
                minQuartZ,
                biomeZoomSeed,
                outSections);
        if (rc != WorldgenBindings.WG_OK) {
            return null;
        }
        return new NativeBiomeResolver(palette, outSections, minSectionY, sectionsCount);
    }

    @Override
    public PalettedContainer<Holder<Biome>> fillSection(
            PalettedContainerRO<Holder<Biome>> biomes,
            int minX,
            int minY,
            int minZ) {
        int sectionIdx = (minY >> 4) - this.minSectionY;
        if (sectionIdx < 0 || sectionIdx >= this.sectionsCount) {
            return biomes.recreate(this.palette.get(0), 0);
        }
        int base = sectionIdx * SECTION_BLOCKS;
        int firstId = this.upscaledSections[base];
        boolean uniform = true;
        int maxId = firstId;
        for (int i = 1; i < SECTION_BLOCKS; ++i) {
            int id = this.upscaledSections[base + i];
            if (id != firstId) {
                uniform = false;
                if (id > maxId) {
                    maxId = id;
                }
            }
        }
        if (uniform) {
            return biomes.recreate(this.palette.get(firstId), 0);
        }
        int bits = Mth.ceillog2(maxId + 1);
        PalettedContainer<Holder<Biome>> container = biomes.recreate(this.palette.get(firstId), bits);
        for (int y = 0; y < 16; ++y) {
            int yBase = base + (y << 8);
            for (int z = 0; z < 16; ++z) {
                int zBase = yBase + (z << 4);
                for (int x = 0; x < 16; ++x) {
                    container.setUnchecked(x, y, z, this.palette.get(this.upscaledSections[zBase + x]));
                }
            }
        }
        return container;
    }

    @Override
    public Holder<Biome> getBiome(int x, int y, int z) {
        int sectionIdx = (y >> 4) - this.minSectionY;
        if (sectionIdx < 0 || sectionIdx >= this.sectionsCount) {
            return this.palette.get(0);
        }
        int lx = x & 15;
        int ly = y & 15;
        int lz = z & 15;
        return this.palette.get(this.upscaledSections[sectionIdx * SECTION_BLOCKS + (ly << 8) + (lz << 4) + lx]);
    }
}
//?} else {
//?}
