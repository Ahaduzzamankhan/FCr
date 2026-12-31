package dev.fcr.worldgen;

//? if >=26.3 {
import dev.fcr.compatibility.nativebridge.NativeEngine;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import com.mojang.datafixers.util.Pair;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public final class NativeBiomeSourceCompiler {
    private NativeBiomeSourceCompiler() {
    }

    private static final class PalettePlan {
        final long handle;
        final List<Holder<Biome>> palette;
        private final WorldgenBindings bindings;
        private int refs = 1;
        private boolean destroyed;

        PalettePlan(WorldgenBindings bindings, long handle, List<Holder<Biome>> palette) {
            this.bindings = bindings;
            this.handle = handle;
            this.palette = palette;
        }

        synchronized void retain() {
            if (!this.destroyed) {
                this.refs++;
            }
        }

        synchronized void release() {
            if (this.destroyed) {
                return;
            }
            this.refs--;
            if (this.refs <= 0) {
                this.destroyed = true;
                this.bindings.destroyBiomePlan(this.handle);
            }
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof PalettePlan other)) {
                return false;
            }
            return this.handle == other.handle && this.palette == other.palette;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(this.handle);
        }
    }

    private static final int MAX_CACHED = 8;
    private static final Map<Key, PalettePlan> CACHE = new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, PalettePlan> eldest) {
            if (this.size() > MAX_CACHED) {
                eldest.getValue().release();
                return true;
            }
            return false;
        }
    };

    private static final class Key {
        final NoiseGeneratorSettings settings;
        final long seed;
        final Climate.ParameterList<?> table;
        final boolean customDatapack;
        final int minY;
        final int height;

        Key(NoiseGeneratorSettings settings, long seed, Climate.ParameterList<?> table,
                boolean customDatapack, int minY, int height) {
            this.settings = settings;
            this.seed = seed;
            this.table = table;
            this.customDatapack = customDatapack;
            this.minY = minY;
            this.height = height;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Key k)) {
                return false;
            }
            return this.settings == k.settings && this.seed == k.seed && this.table == k.table
                    && this.customDatapack == k.customDatapack
                    && this.minY == k.minY && this.height == k.height;
        }

        @Override
        public int hashCode() {
            int h = System.identityHashCode(this.settings);
            h = 31 * h + Long.hashCode(this.seed);
            h = 31 * h + System.identityHashCode(this.table);
            h = 31 * h + (this.customDatapack ? 1 : 0);
            h = 31 * h + this.minY;
            h = 31 * h + this.height;
            return h;
        }
    }

    private static Climate.ParameterList<Holder<Biome>> tableOf(MultiNoiseBiomeSource source) {
        try {
            for (Method m : MultiNoiseBiomeSource.class.getDeclaredMethods()) {
                if (m.getName().equals("parameters") && m.getParameterCount() == 0) {
                    m.setAccessible(true);
                    Object v = m.invoke(source);
                    if (v instanceof Climate.ParameterList<?> pl) {
                        return (Climate.ParameterList<Holder<Biome>>) pl;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static byte[] compile(
            RandomState state,
            NoiseGeneratorSettings settings,
            Climate.ParameterList<Holder<Biome>> table,
            List<Holder<Biome>> palette,
            int minY,
            int height) {
        if (state == null || settings == null || table == null) {
            return null;
        }
        NoiseRouter router = settings.noiseRouter();
        if (router == null) {
            return null;
        }
        FullTerrainPlanCompiler.Emitter emitter = new FullTerrainPlanCompiler.Emitter(
                state, settings, state.seed(),
                WorldgenAnchorContext.create(minY, height, settings.seaLevel()));
        int[] roots = new int[6];
        DensityFunction[] fns = {
            router.temperature(),
            router.vegetation(),
            router.continents(),
            router.erosion(),
            router.depth(),
            router.ridges()
        };
        for (int i = 0; i < 6; i++) {
            roots[i] = emitter.emit(fns[i]);
            if (roots[i] < 0) {
                return null;
            }
        }
        IdentityHashMap<Holder<Biome>, Integer> lookup = new IdentityHashMap<>(32);
        FullTerrainPlanCompiler.ByteBuf buf = new FullTerrainPlanCompiler.ByteBuf();
        buf.bytes("FBV1".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 4);
        buf.u32(1);
        for (int r : roots) {
            buf.u32(r);
        }
        FullTerrainPlanCompiler.writeDensityTables(buf, emitter);
        if (emitter.unsupported) {
            return null;
        }
        List<Pair<Climate.ParameterPoint, Holder<Biome>>> values = table.values();
        buf.u32(values.size());
        for (Pair<Climate.ParameterPoint, Holder<Biome>> pair : values) {
            Climate.ParameterPoint p = pair.getFirst();
            Holder<Biome> holder = pair.getSecond();
            FullTerrainPlanCompiler.ByteBuf b = buf;
            b.u64(p.temperature().min());
            b.u64(p.temperature().max());
            b.u64(p.humidity().min());
            b.u64(p.humidity().max());
            b.u64(p.continentalness().min());
            b.u64(p.continentalness().max());
            b.u64(p.erosion().min());
            b.u64(p.erosion().max());
            b.u64(p.depth().min());
            b.u64(p.depth().max());
            b.u64(p.weirdness().min());
            b.u64(p.weirdness().max());
            b.u64(p.offset());
            Integer id = lookup.get(holder);
            if (id == null) {
                id = palette.size();
                lookup.put(holder, id);
                palette.add(holder);
            }
            b.u32(id);
        }
        if (palette.isEmpty()) {
            return null;
        }
        return buf.toArray();
    }

    private static PalettePlan planFor(
            WorldgenBindings bindings,
            RandomState state,
            NoiseGeneratorSettings settings,
            Climate.ParameterList<Holder<Biome>> table,
            int minY,
            int height) {
        boolean customDatapack;
        try {
            customDatapack = dev.fcr.compatibility.fallback.FcrRuntime.config()
                    .customDatapackWorldgenEnabled();
        } catch (Throwable t) {
            customDatapack = false;
        }
        Key key = new Key(settings, state.seed(), table, customDatapack, minY, height);
        PalettePlan cached = CACHE.get(key);
        if (cached != null) {
            cached.retain();
            return cached;
        }
        List<Holder<Biome>> palette = new ArrayList<>();
        byte[] bytes = compile(state, settings, table, palette, minY, height);
        if (bytes == null) {
            return null;
        }
        long handle = bindings.createBiomePlan(bytes);
        if (handle == 0L) {
            return null;
        }
        PalettePlan plan = new PalettePlan(bindings, handle, palette);
        CACHE.put(key, plan);
        plan.retain();
        return plan;
    }

    public static FcrNoiseBiomeLookup tryCreateResolver(
            ChunkGenerator generator,
            RandomState state,
            ChunkAccess chunk) {
        try {
            if (!dev.fcr.compatibility.fallback.FcrRuntime.config()
                    .getBoolean("optimization.worldgen.terrain", true)) {
                return null;
            }
        } catch (Throwable ignored) {
        }
        WorldgenBindings bindings = NativeEngine.worldgen();
        if (bindings == null || !bindings.supportsBiomePlan()) {
            return null;
        }
        if (generator == null || !(generator.getBiomeSource() instanceof MultiNoiseBiomeSource source)) {
            return null;
        }
        if (!(generator instanceof NoiseBasedChunkGenerator noiseGenerator)) {
            return null;
        }
        try {
            NoiseGeneratorSettings settings = noiseGenerator.generatorSettings().value();
            Climate.ParameterList<Holder<Biome>> table = tableOf(source);
            if (table == null) {
                return null;
            }
            PalettePlan plan;
            synchronized (CACHE) {
                plan = planFor(bindings, state, settings, table, chunk.getMinY(), chunk.getHeight());
            }
            if (plan == null) {
                return null;
            }
            try {
                int minQx = QuartPos.fromBlock(chunk.getPos().getMinBlockX());
                int minQz = QuartPos.fromBlock(chunk.getPos().getMinBlockZ());
                int minQy = QuartPos.fromBlock(chunk.getMinY());
                int qx = QuartPos.fromBlock(16);
                int qy = QuartPos.fromBlock(chunk.getHeight());
                int qz = QuartPos.fromBlock(16);
                int total = qx * qy * qz;
                int[] ids = new int[total];
                int rc = bindings.resolveNoiseBiomesV2(plan.handle, minQx, minQy, minQz, qx, qy, qz, ids);
                if (rc != WorldgenBindings.WG_OK) {
                    return null;
                }
                List<Holder<Biome>> palette = plan.palette;
                int sizeZ = qz;
                int sizeY = qy;
                return (quartX, quartY, quartZ) -> {
                    int dx = quartX - minQx;
                    int dy = quartY - minQy;
                    int dz = quartZ - minQz;
                    if (dx < 0 || dy < 0 || dz < 0 || dx >= qx || dy >= qy || dz >= qz) {
                        return palette.get(0);
                    }
                    int index = dy + (dz + dx * sizeZ) * sizeY;
                    int id = ids[index];
                    if (id < 0 || id >= palette.size()) {
                        return palette.get(0);
                    }
                    return palette.get(id);
                };
            } finally {
                plan.release();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }
}
//?} else {
//?}
