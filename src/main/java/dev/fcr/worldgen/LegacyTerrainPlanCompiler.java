package dev.fcr.worldgen;

//? if <26.3 {
import dev.fcr.compatibility.nativebridge.NativeEngine;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.placement.CaveSurface;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

public final class LegacyTerrainPlanCompiler {
    private static final int MAX_CACHED_PLANS = 8;
    private static final Object CACHE_LOCK = new Object();
    private static final java.util.Set<PlanKey> FAILED_PLAN_KEYS = new java.util.HashSet<>();
    private static final LinkedHashMap<PlanKey, NativePlan> PLAN_CACHE =
            new LinkedHashMap<>(16, 0.75f, true);
    private static long cachedEngineGeneration = -1L;
    private static final Map<Object, Long> SEEDS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Boolean> NATIVE_TERRAIN =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<ChunkScratch> CHUNK_SCRATCH =
            ThreadLocal.withInitial(ChunkScratch::new);

    private LegacyTerrainPlanCompiler() {
    }

    public static void captureSeed(Object state, long seed) {
        SEEDS.put(state, seed);
    }

    public static long seedOf(RandomState state) {
        Long captured = SEEDS.get(state);
        if (captured != null) {
            return captured;
        }
        try {
            Object factory = getField(state, "random");
            String name = factory.getClass().getName();
            if (name.contains("Legacy")) {
                return (Long) getField(factory, "seed");
            }
            return (Long) getField(factory, "seedLo") ^ (Long) getField(factory, "seedHi");
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static boolean isNativeTerrain(Object chunk) {
        return Boolean.TRUE.equals(NATIVE_TERRAIN.get(chunk));
    }

    private static final class PlanKey {
        final NoiseGeneratorSettings settings;
        final long seed;
        final int minY;
        final int height;
        final boolean legacy;
        final boolean aquifers;
        final boolean customDatapack;

        PlanKey(NoiseGeneratorSettings settings, long seed, int minY, int height, boolean legacy, boolean aquifers, boolean customDatapack) {
            this.settings = settings;
            this.seed = seed;
            this.minY = minY;
            this.height = height;
            this.legacy = legacy;
            this.aquifers = aquifers;
            this.customDatapack = customDatapack;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof PlanKey k)) {
                return false;
            }
            return this.settings == k.settings
                    && this.seed == k.seed
                    && this.minY == k.minY
                    && this.height == k.height
                    && this.legacy == k.legacy
                    && this.aquifers == k.aquifers
                    && this.customDatapack == k.customDatapack;
        }

        @Override
        public int hashCode() {
            int h = System.identityHashCode(this.settings);
            h = 31 * h + Long.hashCode(this.seed);
            h = 31 * h + this.minY;
            h = 31 * h + this.height;
            h = 31 * h + (this.legacy ? 1 : 0);
            h = 31 * h + (this.aquifers ? 1 : 0);
            h = 31 * h + (this.customDatapack ? 1 : 0);
            return h;
        }
    }

    public static final class NativePlan implements AutoCloseable {
        private final WorldgenBindings bindings;
        final long handle;
        public final BlockState[] palette;
        final int minY;
        final int height;
        private int refs = 1;
        private boolean destroyed;

        NativePlan(WorldgenBindings bindings, long handle, BlockState[] palette, int minY, int height) {
            this.bindings = bindings;
            this.handle = handle;
            this.palette = palette;
            this.minY = minY;
            this.height = height;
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
                this.bindings.destroyTerrainPlan(this.handle);
            }
        }

        @Override
        public void close() {
            this.release();
        }
    }

    private static final class ChunkScratch {
        short[] biomeIds = new short[0];
        int[] outBlocks = new int[0];
        long[] outPost = new long[0];
        float[] beardier = new float[0];
        double[] beardierCorners = new double[0];
        final MutableContext beardierCtx = new MutableContext();
        long[] biomeHashes = new long[8];
        float[] biomeTemps = new float[8];
        byte[] biomeMods = new byte[8];
        final IdentityHashMap<Holder<Biome>, Integer> biomeLookup = new IdentityHashMap<>(16);

        void ensureBlocks(int sections) {
            int len = sections * 4096;
            if (this.biomeIds.length != len) {
                this.biomeIds = new short[len];
                this.outBlocks = new int[len];
            }
            int postWords = (len + 63) / 64;
            if (this.outPost.length != postWords) {
                this.outPost = new long[postWords];
            }
        }

        void resetBiomeProps() {
            this.biomeLookup.clear();
        }

        int addBiome(Holder<Biome> holder) {
            Integer existing = this.biomeLookup.get(holder);
            if (existing != null) {
                return existing;
            }
            int id = this.biomeLookup.size();
            this.biomeLookup.put(holder, id);
            if (id >= this.biomeHashes.length) {
                int newLen = Math.max(id + 1, this.biomeHashes.length * 2);
                long[] nh = new long[newLen];
                float[] nt = new float[newLen];
                byte[] nm = new byte[newLen];
                System.arraycopy(this.biomeHashes, 0, nh, 0, this.biomeHashes.length);
                System.arraycopy(this.biomeTemps, 0, nt, 0, this.biomeTemps.length);
                System.arraycopy(this.biomeMods, 0, nm, 0, this.biomeMods.length);
                this.biomeHashes = nh;
                this.biomeTemps = nt;
                this.biomeMods = nm;
            }
            this.biomeHashes[id] = biomeHash(holder);
            Biome biome = holder.value();
            this.biomeTemps[id] = biome.getBaseTemperature();
            this.biomeMods[id] = (byte) biomeTemperatureModifier(biome);
            return id;
        }
    }

    public static final class ByteBuf {
        private byte[] data = new byte[1024];
        private int size = 0;

        private void ensure(int n) {
            while (this.size + n > this.data.length) {
                byte[] next = new byte[this.data.length * 2];
                System.arraycopy(this.data, 0, next, 0, this.size);
                this.data = next;
            }
        }

        public int size() {
            return this.size;
        }

        public void u8(int v) {
            this.ensure(1);
            this.data[this.size++] = (byte) v;
        }

        public void u16(int v) {
            this.ensure(2);
            this.data[this.size++] = (byte) v;
            this.data[this.size++] = (byte) (v >>> 8);
        }

        public void u32(int v) {
            this.ensure(4);
            this.data[this.size++] = (byte) v;
            this.data[this.size++] = (byte) (v >>> 8);
            this.data[this.size++] = (byte) (v >>> 16);
            this.data[this.size++] = (byte) (v >>> 24);
        }

        public void i32(int v) {
            this.u32(v);
        }

        public void u64(long v) {
            this.ensure(8);
            for (int i = 0; i < 8; i++) {
                this.data[this.size++] = (byte) (v >>> (i * 8));
            }
        }

        public void f32(float v) {
            this.u32(Float.floatToRawIntBits(v));
        }

        public void f64(double v) {
            this.u64(Double.doubleToRawLongBits(v));
        }

        public void bytes(byte[] b, int len) {
            this.ensure(len);
            System.arraycopy(b, 0, this.data, this.size, len);
            this.size += len;
        }

        public void patchU32(int pos, int v) {
            this.data[pos] = (byte) v;
            this.data[pos + 1] = (byte) (v >>> 8);
            this.data[pos + 2] = (byte) (v >>> 16);
            this.data[pos + 3] = (byte) (v >>> 24);
        }

        public byte[] toArray() {
            byte[] out = new byte[this.size];
            System.arraycopy(this.data, 0, out, 0, this.size);
            return out;
        }
    }

    private static final class NoiseLayerInfo {
        final int kind;
        final double frequency;
        final float amplitude;
        final double offsetScale;
        final double fudge;
        final boolean hasFudge;
        final long lo;
        final long hi;
        final byte[] perms;
        final double ox;
        final double oy;
        final double oz;

        NoiseLayerInfo(int kind, double frequency, float amplitude, double offsetScale,
                double fudge, boolean hasFudge, long lo, long hi,
                byte[] perms, double ox, double oy, double oz) {
            this.kind = kind;
            this.frequency = frequency;
            this.amplitude = amplitude;
            this.offsetScale = offsetScale;
            this.fudge = fudge;
            this.hasFudge = hasFudge;
            this.lo = lo;
            this.hi = hi;
            this.perms = perms;
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
        }
    }

    private static final class Node {
        final int op;
        final double[] args = new double[8];

        Node(int op) {
            this.op = op;
        }
    }

    private static final class SplineEntry {
        final boolean isConstant;
        final float constant;
        final int coordinate;
        final float[] locations;
        final float[] derivatives;
        final int[] values;

        SplineEntry(float constant) {
            this.isConstant = true;
            this.constant = constant;
            this.coordinate = 0;
            this.locations = null;
            this.derivatives = null;
            this.values = null;
        }

        SplineEntry(int coordinate, float[] locations, float[] derivatives, int[] values) {
            this.isConstant = false;
            this.constant = 0.0f;
            this.coordinate = coordinate;
            this.locations = locations;
            this.derivatives = derivatives;
            this.values = values;
        }
    }

    public static final class Emitter {
        final RandomState state;
        final NoiseGeneratorSettings settings;
        final long seed;
        final boolean legacy;
        final PositionalRandomFactory randomFactory;
        final WorldgenAnchorContext anchorCtx;

        final List<List<NoiseLayerInfo>> stacks = new ArrayList<>();
        final IdentityHashMap<Object, Integer> stackIds = new IdentityHashMap<>();
        final List<Node> nodes = new ArrayList<>();
        final IdentityHashMap<Object, Integer> nodeIds = new IdentityHashMap<>();
        final List<SplineEntry> splines = new ArrayList<>();
        boolean unsupported = false;
        String unsupportedDetail = "";

        Emitter(RandomState state, NoiseGeneratorSettings settings, long seed, WorldgenAnchorContext anchorCtx) {
            this.state = state;
            this.settings = settings;
            this.seed = seed;
            this.legacy = settings.useLegacyRandomSource();
            this.randomFactory = (PositionalRandomFactory) getField(state, "random");
            this.anchorCtx = anchorCtx;
        }

        int addStack(List<NoiseLayerInfo> layers) {
            int id = this.stacks.size();
            this.stacks.add(layers);
            return id;
        }

        int addNode(int op, double... args) {
            Node n = new Node(op);
            System.arraycopy(args, 0, n.args, 0, Math.min(args.length, 8));
            int id = this.nodes.size();
            this.nodes.add(n);
            return id;
        }

        int serializeStack(Object noise) {
            Integer existing = this.stackIds.get(noise);
            if (existing != null) {
                return existing;
            }
            try {
                double valueFactor = (Double) getField(noise, "valueFactor");
                List<NoiseLayerInfo> out = new ArrayList<>();
                appendPerlinLayers(out, getField(noise, "first"), 1.0, valueFactor);
                appendPerlinLayers(out, getField(noise, "second"), 1.0181268882175227, valueFactor);
                if (out.isEmpty()) {
                    this.unsupported = true;
                    return -1;
                }
                int id = this.addStack(out);
                this.stackIds.put(noise, id);
                return id;
            } catch (Throwable t) {
                this.unsupported = true;
                return -1;
            }
        }

        int serializePerlinStack(Object perlin) {
            Integer existing = this.stackIds.get(perlin);
            if (existing != null) {
                return existing;
            }
            try {
                List<NoiseLayerInfo> out = new ArrayList<>();
                appendPerlinLayers(out, perlin, 1.0, 1.0);
                if (out.isEmpty()) {
                    this.unsupported = true;
                    return -1;
                }
                int id = this.addStack(out);
                this.stackIds.put(perlin, id);
                return id;
            } catch (Throwable t) {
                this.unsupported = true;
                return -1;
            }
        }

        private void appendPerlinLayers(List<NoiseLayerInfo> out, Object perlin,
                double coordScale, double valueScale) throws Exception {
            Object[] levels = (Object[]) getField(perlin, "noiseLevels");
            Object amplitudes = getField(perlin, "amplitudes");
            double lowestIn = (Double) getField(perlin, "lowestFreqInputFactor");
            double lowestVal = (Double) getField(perlin, "lowestFreqValueFactor");
            Method getDouble = amplitudes.getClass().getMethod("getDouble", int.class);
            for (int i = 0; i < levels.length; i++) {
                Object improved = levels[i];
                if (improved == null) {
                    continue;
                }
                double amp = ((Number) getDouble.invoke(amplitudes, i)).doubleValue();
                double freq = lowestIn * Math.pow(2.0, i) * coordScale;
                double valueFactor = amp * lowestVal / Math.pow(2.0, i) * valueScale;
                byte[] perms = (byte[]) getField(improved, "p");
                double ox = (Double) getField(improved, "xo");
                double oy = (Double) getField(improved, "yo");
                double oz = (Double) getField(improved, "zo");
                out.add(new NoiseLayerInfo(2, freq, (float) valueFactor, 0.0, 0.0, false,
                        0L, 0L, perms, ox, oy, oz));
            }
        }

        void writeFactory(ByteBuf buf, PositionalRandomFactory factory) {
            if (factory == null) {
                buf.u8(0);
                buf.u64(0L);
                buf.u64(0L);
                return;
            }
            String name = factory.getClass().getName();
            if (name.contains("XoroshiroPositionalRandomFactory")) {
                buf.u8(0);
                buf.u64((Long) getField(factory, "seedLo"));
                buf.u64((Long) getField(factory, "seedHi"));
            } else if (name.contains("LegacyPositionalRandomFactory")) {
                buf.u8(1);
                buf.u64((Long) getField(factory, "seed"));
                buf.u64(0L);
            } else {
                this.unsupported = true;
                buf.u8(0);
                buf.u64(0L);
                buf.u64(0L);
            }
        }

        public int emit(Object fn) {
            if (fn == null) {
                this.unsupported = true;
                return -1;
            }
            Integer existing = this.nodeIds.get(fn);
            if (existing != null) {
                return existing;
            }
            int id = this.emitUncached(fn);
            if (id >= 0) {
                this.nodeIds.put(fn, id);
            }
            return id;
        }

        private int emitUncached(Object fn) {
            try {
                String name = fn.getClass().getSimpleName();
                switch (name) {
                    case "HolderHolder": {
                        Object holder = invokeNoArg(fn, "function");
                        return this.emit(invokeNoArg(holder, "value"));
                    }
                    case "Constant": {
                        return this.addNode(0, num(invokeNoArg(fn, "value")));
                    }
                    case "YClampedGradient": {
                        int fromY = ((Number) invokeNoArg(fn, "fromY")).intValue();
                        int toY = ((Number) invokeNoArg(fn, "toY")).intValue();
                        double fromValue = num(invokeNoArg(fn, "fromValue"));
                        double toValue = num(invokeNoArg(fn, "toValue"));
                        return this.addNode(16, 1.0, 0.0, fromY, toY, fromValue, toValue);
                    }
                    case "Clamp": {
                        int input = this.emit(invokeNoArg(fn, "input"));
                        if (input < 0) {
                            return -1;
                        }
                        return this.addNode(4, input,
                                num(invokeNoArg(fn, "minValue")), num(invokeNoArg(fn, "maxValue")));
                    }
                    case "Mapped": {
                        String type = ((Enum<?>) invokeNoArg(fn, "type")).name();
                        int code = switch (type) {
                            case "ABS" -> 0;
                            case "SQUARE" -> 1;
                            case "CUBE" -> 2;
                            case "HALF_NEGATIVE" -> 3;
                            case "QUARTER_NEGATIVE" -> 4;
                            case "SQUEEZE" -> 5;
                            case "INVERT", "RECIPROCAL" -> 6;
                            case "SQRT" -> 7;
                            case "NEGATE" -> 8;
                            case "LOG" -> 9;
                            case "SIGN" -> 10;
                            default -> -1;
                        };
                        if (code < 0) {
                            this.unsupported = true;
                            return -1;
                        }
                        int input = this.emit(invokeNoArg(fn, "input"));
                        if (input < 0) {
                            return -1;
                        }
                        return this.addNode(2, code, input);
                    }
                    case "MulOrAdd": {
                        String type = ((Enum<?>) invokeNoArg(fn, "specificType")).name();
                        int code = switch (type) {
                            case "ADD" -> 0;
                            case "MUL" -> 1;
                            default -> -1;
                        };
                        if (code < 0) {
                            this.unsupported = true;
                            return -1;
                        }
                        int input = this.emit(invokeNoArg(fn, "input"));
                        if (input < 0) {
                            return -1;
                        }
                        int constant = this.addNode(0, num(invokeNoArg(fn, "argument")));
                        return this.addNode(3, code, input, constant);
                    }
                    case "Ap2": {
                        String type = ((Enum<?>) invokeNoArg(fn, "type")).name();
                        int code = switch (type) {
                            case "ADD" -> 0;
                            case "MUL" -> 1;
                            case "MIN" -> 2;
                            case "MAX" -> 3;
                            case "SUB" -> 4;
                            case "DIV" -> 5;
                            default -> -1;
                        };
                        if (code < 0) {
                            this.unsupported = true;
                            return -1;
                        }
                        int left = this.emit(invokeNoArg(fn, "argument1"));
                        int right = this.emit(invokeNoArg(fn, "argument2"));
                        if (left < 0 || right < 0) {
                            return -1;
                        }
                        return this.addNode(3, code, left, right);
                    }
                    case "RangeChoice": {
                        int input = this.emit(invokeNoArg(fn, "input"));
                        int inRange = this.emit(invokeNoArg(fn, "whenInRange"));
                        int outRange = this.emit(invokeNoArg(fn, "whenOutOfRange"));
                        if (input < 0 || inRange < 0 || outRange < 0) {
                            return -1;
                        }
                        return this.addNode(9, input,
                                num(invokeNoArg(fn, "minInclusive")),
                                num(invokeNoArg(fn, "maxExclusive")), inRange, outRange);
                    }
                    case "IntervalSelect": {
                        return this.emitIntervalSelect(fn);
                    }
                    case "Spline": {
                        int root = this.emitSpline(invokeNoArg(fn, "spline"));
                        if (root < 0) {
                            return -1;
                        }
                        return this.addNode(17, root);
                    }
                    case "FindTopSurface": {
                        int density = this.emit(invokeNoArg(fn, "density"));
                        int upper = this.emit(invokeNoArg(fn, "upperBound"));
                        if (density < 0 || upper < 0) {
                            return -1;
                        }
                        int lower = ((Number) invokeNoArg(fn, "lowerBound")).intValue();
                        int cellHeight = ((Number) invokeNoArg(fn, "cellHeight")).intValue();
                        return this.addNode(20, density, upper, lower, cellHeight);
                    }
                    case "EndIslandDensityFunction": {
                        return this.addNode(14, Double.longBitsToDouble(this.seed));
                    }
                    case "Noise": {
                        Object noise = invokeNoArg(invokeNoArg(fn, "noise"), "noise");
                        int stack = this.serializeStack(noise);
                        if (stack < 0) {
                            return -1;
                        }
                        return this.addNode(7, stack,
                                num(invokeNoArg(fn, "xzScale")), num(invokeNoArg(fn, "yScale")), 1.0);
                    }
                    case "ShiftedNoise": {
                        Object noise = invokeNoArg(invokeNoArg(fn, "noise"), "noise");
                        int stack = this.serializeStack(noise);
                        if (stack < 0) {
                            return -1;
                        }
                        int sx = this.emit(invokeNoArg(fn, "shiftX"));
                        int sy = this.emit(invokeNoArg(fn, "shiftY"));
                        int sz = this.emit(invokeNoArg(fn, "shiftZ"));
                        if (sx < 0 || sy < 0 || sz < 0) {
                            return -1;
                        }
                        return this.addNode(8, stack, sx, sy, sz,
                                num(invokeNoArg(fn, "xzScale")), num(invokeNoArg(fn, "yScale")), 1.0);
                    }
                    case "Shift": {
                        Object noise = invokeNoArg(invokeNoArg(fn, "offsetNoise"), "noise");
                        int stack = this.serializeStack(noise);
                        if (stack < 0) {
                            return -1;
                        }
                        return this.addNode(7, stack, 0.25, 0.25, 4.0);
                    }
                    case "ShiftA": {
                        Object noise = invokeNoArg(invokeNoArg(fn, "offsetNoise"), "noise");
                        int stack = this.serializeStack(noise);
                        if (stack < 0) {
                            return -1;
                        }
                        return this.addNode(7, stack, 0.25, 0.0, 4.0);
                    }
                    case "ShiftB": {
                        Object noise = invokeNoArg(invokeNoArg(fn, "offsetNoise"), "noise");
                        int stack = this.serializeStack(noise);
                        if (stack < 0) {
                            return -1;
                        }
                        return this.addNode(15, stack, 0.25, 4.0);
                    }
                    case "BlendedNoise": {
                        int minStack = this.serializePerlinStack(getField(fn, "minLimitNoise"));
                        int maxStack = this.serializePerlinStack(getField(fn, "maxLimitNoise"));
                        int mainStack = this.serializePerlinStack(getField(fn, "mainNoise"));
                        if (minStack < 0 || maxStack < 0 || mainStack < 0) {
                            return -1;
                        }
                        double xzScale = (Double) getField(fn, "xzScale");
                        double yScale = (Double) getField(fn, "yScale");
                        double xzFactor = (Double) getField(fn, "xzFactor");
                        double yFactor = (Double) getField(fn, "yFactor");
                        double xz = 684.412 * xzScale;
                        double y = 684.412 * yScale;
                        double smear = (Double) getField(fn, "smearScaleMultiplier");
                        return this.addNode(18, minStack, maxStack, mainStack,
                                xz, y, xz / xzFactor, y / yFactor, y * smear);
                    }
                    case "BlendDensity": {
                        return this.emit(invokeNoArg(fn, "input"));
                    }
                    case "BlendAlpha": {
                        return this.addNode(0, 1.0);
                    }
                    case "BlendOffset": {
                        return this.addNode(0, 0.0);
                    }
                    case "Marker": {
                        return this.emit(invokeNoArg(fn, "wrapped"));
                    }
                    case "BeardifierMarker": {
                        return this.addNode(24);
                    }
                    case "WeirdScaledSampler": {
                        int input = this.emit(invokeNoArg(fn, "input"));
                        Object noise = invokeNoArg(invokeNoArg(fn, "noise"), "noise");
                        int stack = this.serializeStack(noise);
                        if (input < 0 || stack < 0) {
                            return -1;
                        }
                        String rarity = ((Enum<?>) invokeNoArg(fn, "rarityValueMapper")).name();
                        int kind = rarity.equals("TYPE2") ? 1 : 0;
                        return this.addNode(23, input, stack, kind);
                    }
                    case "DomainWarp", "DomainWarpFunction": {
                        if (!customDatapackEnabled()) {
                            this.unsupported = true;
                            return -1;
                        }
                        int input = this.emit(invokeNoArg(fn, "input"));
                        int ox = this.emit(invokeNoArg(fn, "offsetX"));
                        int oy = this.emit(invokeNoArg(fn, "offsetY"));
                        int oz = this.emit(invokeNoArg(fn, "offsetZ"));
                        if (input < 0 || ox < 0 || oy < 0 || oz < 0) {
                            return -1;
                        }
                        return this.addNode(21, input, ox, oy, oz);
                    }
                    default: {
                        this.unsupportedDetail = name;
                        this.unsupported = true;
                        return -1;
                    }
                }
            } catch (Throwable t) {
                this.unsupportedDetail = fn.getClass().getSimpleName() + ":" + t.getClass().getSimpleName();
                this.unsupported = true;
                return -1;
            }
        }

        private int emitIntervalSelect(Object fn) throws Exception {
            int input = this.emit(invokeNoArg(fn, "input"));
            if (input < 0) {
                return -1;
            }
            List<?> functions = (List<?>) invokeNoArg(fn, "functions");
            Object thresholds = invokeNoArg(fn, "thresholds");
            int count = functions.size();
            int[] branches = new int[count];
            for (int i = 0; i < count; i++) {
                branches[i] = this.emit(functions.get(i));
                if (branches[i] < 0) {
                    return -1;
                }
            }
            int current = branches[count - 1];
            for (int i = count - 2; i >= 0; i--) {
                float maxEx = thresholdAt(thresholds, i);
                float minIn = i == 0 ? Float.NEGATIVE_INFINITY : thresholdAt(thresholds, i - 1);
                current = this.addNode(9, input, minIn, maxEx, branches[i], current);
            }
            return current;
        }

        private static float thresholdAt(Object thresholds, int index) throws Exception {
            if (thresholds instanceof float[] arr) {
                return arr[index];
            }
            if (thresholds instanceof double[] arr) {
                return (float) arr[index];
            }
            if (thresholds instanceof List<?> list) {
                return ((Number) list.get(index)).floatValue();
            }
            try {
                Method m = thresholds.getClass().getMethod("getFloat", int.class);
                return ((Number) m.invoke(thresholds, index)).floatValue();
            } catch (NoSuchMethodException ignored) {
            }
            Method m = thresholds.getClass().getMethod("getDouble", int.class);
            return ((Number) m.invoke(thresholds, index)).floatValue();
        }

        private int emitSpline(Object spline) throws Exception {
            String name = spline.getClass().getSimpleName();
            if (name.equals("Constant")) {
                float value = ((Number) invokeNoArg(spline, "value")).floatValue();
                int id = this.splines.size();
                this.splines.add(new SplineEntry(value));
                return id;
            }
            if (name.equals("Multipoint")) {
                Object coordinate = invokeNoArg(spline, "coordinate");
                Object functionHolder = invokeNoArg(coordinate, "function");
                Object function;
                if (functionHolder instanceof net.minecraft.world.level.levelgen.DensityFunction densityFunction) {
                    function = densityFunction;
                } else if (functionHolder instanceof Holder<?> holder) {
                    function = holder.value();
                } else {
                    function = invokeNoArg(functionHolder, "value");
                }
                int coordNode = this.emit(function);
                if (coordNode < 0) {
                    return -1;
                }
                List<?> vals = (List<?>) invokeNoArg(spline, "values");
                int[] children = new int[vals.size()];
                for (int i = 0; i < vals.size(); i++) {
                    children[i] = this.emitSpline(vals.get(i));
                    if (children[i] < 0) {
                        return -1;
                    }
                }
                float[] locations = (float[]) invokeNoArg(spline, "locations");
                float[] derivatives = (float[]) invokeNoArg(spline, "derivatives");
                int id = this.splines.size();
                this.splines.add(new SplineEntry(coordNode, locations, derivatives, children));
                return id;
            }
            this.unsupported = true;
            return -1;
        }
    }

    private static Object invokeNoArg(Object target, String name) throws Exception {
        Method method = target.getClass().getMethod(name);
        method.setAccessible(true);
        return method.invoke(target);
    }

    private static double num(Object value) {
        return ((Number) value).doubleValue();
    }

    private static Object getField(Object obj, String name) {
        Class<?> cls = obj.getClass();
        while (cls != null) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException e) {
                cls = cls.getSuperclass();
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }
        throw new IllegalStateException("Missing field " + name);
    }

    private static int biomeTemperatureModifier(Biome biome) {
        try {
            Object climate = getField(biome, "climateSettings");
            Object modifier = getField(climate, "temperatureModifier");
            if (modifier instanceof Enum<?> e && e.name().equals("FROZEN")) {
                return 1;
            }
            return 0;
        } catch (Throwable t) {
            return -1;
        }
    }

    public static long fnv1a64(String text) {
        long hash = 0xcbf29ce484222325L;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) {
            hash ^= (b & 0xffL);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    public static long biomeHash(Holder<Biome> holder) {
        String key = holder.unwrapKey().map(k -> k.identifier().toString()).orElse("");
        return fnv1a64(key);
    }

    private static final class SurfaceBuilder {
        final ByteBuf buf = new ByteBuf();
        int opCount = 0;

        int pushOp(int op) {
            int idx = this.opCount++;
            this.buf.u8(op);
            return idx;
        }

        void block(int id) {
            this.pushOp(0);
            this.buf.u32(id);
        }

        void returnNone() {
            this.pushOp(1);
        }

        void jump(int target) {
            this.pushOp(2);
            this.buf.u32(target);
        }

        int pushJumpIfFalse() {
            this.pushOp(3);
            int pos = this.buf.size();
            this.buf.u32(0);
            return pos;
        }
    }

    private static final int SOP_PUSH_BIOME_SET = 4;
    private static final int SOP_Y = 5;
    private static final int SOP_WATER = 6;
    private static final int SOP_STONE_DEPTH = 7;
    private static final int SOP_HOLE = 8;
    private static final int SOP_STEEP = 9;
    private static final int SOP_ABOVE_PRELIM = 10;
    private static final int SOP_NOISE = 11;
    private static final int SOP_VGRAD = 12;
    private static final int SOP_TEMPERATURE = 13;
    private static final int SOP_NOT = 14;
    private static final int SOP_BANDLANDS = 15;
    private static final int SOP_ORE_VEIN = 16;

    private static final class MaterialCompiler {
        final Emitter emitter;
        final SurfaceBuilder out;
        final RandomState state;
        final WorldgenAnchorContext anchorCtx;
        final List<BlockState> palette;
        final IdentityHashMap<BlockState, Integer> paletteIndex;
        boolean unsupported = false;

        MaterialCompiler(Emitter emitter, SurfaceBuilder out, RandomState state,
                WorldgenAnchorContext anchorCtx, List<BlockState> palette,
                IdentityHashMap<BlockState, Integer> paletteIndex) {
            this.emitter = emitter;
            this.out = out;
            this.state = state;
            this.anchorCtx = anchorCtx;
            this.palette = palette;
            this.paletteIndex = paletteIndex;
        }

        int registerBlock(BlockState st) {
            Integer existing = this.paletteIndex.get(st);
            if (existing != null) {
                return existing;
            }
            int id = this.palette.size();
            this.palette.add(st);
            this.paletteIndex.put(st, id);
            return id;
        }

        void emitRule(Object rule) {
            if (this.unsupported || rule == null) {
                this.unsupported = true;
                return;
            }
            try {
                String name = rule.getClass().getSimpleName();
                switch (name) {
                    case "BlockRuleSource": {
                        this.out.block(this.registerBlock((BlockState) invokeNoArg(rule, "resultState")));
                        return;
                    }
                    case "SequenceRuleSource": {
                        for (Object child : (List<?>) invokeNoArg(rule, "sequence")) {
                            this.emitRule(child);
                            if (this.unsupported) {
                                return;
                            }
                        }
                        return;
                    }
                    case "TestRuleSource": {
                        this.emitCondition(invokeNoArg(rule, "ifTrue"));
                        if (this.unsupported) {
                            return;
                        }
                        int patch = this.out.pushJumpIfFalse();
                        this.emitRule(invokeNoArg(rule, "thenRun"));
                        if (this.unsupported) {
                            return;
                        }
                        this.out.buf.patchU32(patch, this.out.opCount);
                        return;
                    }
                    case "Bandlands": {
                        this.out.pushOp(SOP_BANDLANDS);
                        return;
                    }
                    default: {
                        this.emitter.unsupportedDetail = "rule:" + name;
                        this.unsupported = true;
                    }
                }
            } catch (Throwable t) {
                this.emitter.unsupportedDetail = "rule:" + t.getClass().getSimpleName();
                this.unsupported = true;
            }
        }

        void emitCondition(Object condition) {
            if (this.unsupported || condition == null) {
                this.unsupported = true;
                return;
            }
            try {
                String name = condition.getClass().getSimpleName();
                switch (name) {
                    case "YConditionSource": {
                        VerticalAnchor anchor = (VerticalAnchor) invokeNoArg(condition, "anchor");
                        this.out.pushOp(SOP_Y);
                        this.out.buf.i32(this.anchorCtx.resolveY(anchor));
                        this.out.buf.i32(((Number) invokeNoArg(condition, "surfaceDepthMultiplier")).intValue());
                        this.out.buf.u8((Boolean) invokeNoArg(condition, "addStoneDepth") ? 1 : 0);
                        return;
                    }
                    case "WaterConditionSource": {
                        this.out.pushOp(SOP_WATER);
                        this.out.buf.i32(((Number) invokeNoArg(condition, "offset")).intValue());
                        this.out.buf.i32(((Number) invokeNoArg(condition, "surfaceDepthMultiplier")).intValue());
                        this.out.buf.u8((Boolean) invokeNoArg(condition, "addStoneDepth") ? 1 : 0);
                        return;
                    }
                    case "StoneDepthCheck": {
                        this.out.pushOp(SOP_STONE_DEPTH);
                        this.out.buf.i32(((Number) invokeNoArg(condition, "offset")).intValue());
                        this.out.buf.u8((Boolean) invokeNoArg(condition, "addSurfaceDepth") ? 1 : 0);
                        this.out.buf.i32(((Number) invokeNoArg(condition, "secondaryDepthRange")).intValue());
                        Object surfaceType = invokeNoArg(condition, "surfaceType");
                        this.out.buf.u8(surfaceType == CaveSurface.CEILING ? 1 : 0);
                        return;
                    }
                    case "Hole": {
                        this.out.pushOp(SOP_HOLE);
                        return;
                    }
                    case "Steep": {
                        this.out.pushOp(SOP_STEEP);
                        return;
                    }
                    case "AbovePreliminarySurface": {
                        this.out.pushOp(SOP_ABOVE_PRELIM);
                        return;
                    }
                    case "NoiseThresholdConditionSource": {
                        emitNoiseThreshold(condition);
                        return;
                    }
                    case "VerticalGradientConditionSource": {
                        VerticalAnchor below = (VerticalAnchor) invokeNoArg(condition, "trueAtAndBelow");
                        VerticalAnchor above = (VerticalAnchor) invokeNoArg(condition, "falseAtAndAbove");
                        Identifier randomName = (Identifier) invokeNoArg(condition, "randomName");
                        this.out.pushOp(SOP_VGRAD);
                        this.out.buf.i32(this.anchorCtx.resolveY(below));
                        this.out.buf.i32(this.anchorCtx.resolveY(above));
                        PositionalRandomFactory factory = this.state.getOrCreateRandomFactory(randomName);
                        this.emitter.writeFactory(this.out.buf, factory);
                        return;
                    }
                    case "Temperature": {
                        this.out.pushOp(SOP_TEMPERATURE);
                        return;
                    }
                    case "NotConditionSource": {
                        this.emitCondition(invokeNoArg(condition, "target"));
                        if (this.unsupported) {
                            return;
                        }
                        this.out.pushOp(SOP_NOT);
                        return;
                    }
                    case "BiomeConditionSource": {
                        emitBiomeCondition(condition);
                        return;
                    }
                    default: {
                        this.emitter.unsupportedDetail = "condition:" + name;
                        this.unsupported = true;
                    }
                }
            } catch (Throwable t) {
                this.emitter.unsupportedDetail = "condition:" + t.getClass().getSimpleName();
                this.unsupported = true;
            }
        }

        @SuppressWarnings("unchecked")
        private void emitNoiseThreshold(Object condition) throws Exception {
            Object keyObj = invokeNoArg(condition, "noise");
            var key = (net.minecraft.resources.ResourceKey<net.minecraft.world.level.levelgen.synth.NormalNoise.NoiseParameters>) keyObj;
            Object noise = this.state.getOrCreateNoise(key);
            int stack = this.emitter.serializeStack(noise);
            if (stack < 0) {
                this.unsupported = true;
                return;
            }
            this.out.pushOp(SOP_NOISE);
            this.out.buf.u32(stack);
            this.out.buf.f64(num(invokeNoArg(condition, "minThreshold")));
            this.out.buf.f64(num(invokeNoArg(condition, "maxThreshold")));
            boolean is3d = false;
            try {
                is3d = (Boolean) invokeNoArg(condition, "is3d");
            } catch (Throwable ignored) {
            }
            this.out.buf.u8(is3d ? 1 : 0);
        }

        @SuppressWarnings("unchecked")
        private void emitBiomeCondition(Object condition) throws Exception {
            Object biomesObj = getField(condition, "biomes");
            List<Long> hashes = new ArrayList<>();
            if (biomesObj instanceof List<?> list) {
                for (Object entry : list) {
                    var key = (net.minecraft.resources.ResourceKey<Biome>) entry;
                    hashes.add(fnv1a64(key.identifier().toString()));
                }
            } else if (biomesObj instanceof Iterable<?> iterable) {
                for (Object entry : iterable) {
                    Object keyObj = invokeNoArg(entry, "unwrapKey");
                    if (keyObj instanceof java.util.Optional<?> optional && optional.isPresent()) {
                        Object identifier = invokeNoArg(optional.get(), "identifier");
                        hashes.add(fnv1a64(identifier.toString()));
                    }
                }
            }
            if (hashes.isEmpty()) {
                this.emitter.unsupportedDetail = "condition:BiomeConditionSource empty";
                this.unsupported = true;
                return;
            }
            this.out.pushOp(SOP_PUSH_BIOME_SET);
            this.out.buf.u32(hashes.size());
            for (long hash : hashes) {
                this.out.buf.u64(hash);
            }
        }
    }

    private static int[] generateClayBands(RandomSource random, List<BlockState> palette,
            IdentityHashMap<BlockState, Integer> paletteIndex) {
        BlockState terracotta = Blocks.TERRACOTTA.defaultBlockState();
        BlockState white = terracottaByColor("white", "WHITE_TERRACOTTA");
        BlockState orange = terracottaByColor("orange", "ORANGE_TERRACOTTA");
        BlockState yellow = terracottaByColor("yellow", "YELLOW_TERRACOTTA");
        BlockState brown = terracottaByColor("brown", "BROWN_TERRACOTTA");
        BlockState red = terracottaByColor("red", "RED_TERRACOTTA");
        BlockState lightGray = terracottaByColor("lightGray", "LIGHT_GRAY_TERRACOTTA");
        int[] bandIds = new int[192];
        int terracottaId = registerPalette(palette, paletteIndex, terracotta);
        int orangeId = registerPalette(palette, paletteIndex, orange);
        int yellowId = registerPalette(palette, paletteIndex, yellow);
        int brownId = registerPalette(palette, paletteIndex, brown);
        int redId = registerPalette(palette, paletteIndex, red);
        int whiteId = registerPalette(palette, paletteIndex, white);
        int lightGrayId = registerPalette(palette, paletteIndex, lightGray);
        for (int i = 0; i < 192; i++) {
            bandIds[i] = terracottaId;
        }
        for (int i = 0; i < 192; i++) {
            i += random.nextInt(5) + 1;
            if (i < 192) {
                bandIds[i] = orangeId;
            }
        }
        makeBands(random, bandIds, 1, yellowId);
        makeBands(random, bandIds, 2, brownId);
        makeBands(random, bandIds, 1, redId);
        int whiteBandCount = random.nextIntBetweenInclusive(9, 15);
        int placed = 0;
        for (int start = 0; placed < whiteBandCount && start < 192; placed++, start += random.nextInt(16) + 4) {
            bandIds[start] = whiteId;
            if (start - 1 > 0 && random.nextBoolean()) {
                bandIds[start - 1] = lightGrayId;
            }
            if (start + 1 < 192 && random.nextBoolean()) {
                bandIds[start + 1] = lightGrayId;
            }
        }
        return bandIds;
    }

    private static BlockState terracottaByColor(String method, String fieldName) {
        try {
            Field collectionField = Blocks.class.getField("DYED_TERRACOTTA");
            Object collection = collectionField.get(null);
            Object block = collection.getClass().getMethod(method).invoke(collection);
            return ((net.minecraft.world.level.block.Block) block).defaultBlockState();
        } catch (Throwable ignored) {
        }
        try {
            Field f = Blocks.class.getField(fieldName);
            return ((net.minecraft.world.level.block.Block) f.get(null)).defaultBlockState();
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static void makeBands(RandomSource random, int[] bands, int baseWidth, int id) {
        int bandCount = random.nextIntBetweenInclusive(6, 15);
        for (int i = 0; i < bandCount; i++) {
            int width = baseWidth + random.nextInt(3);
            int start = random.nextInt(192);
            for (int p = 0; p < width && start + p < 192; p++) {
                bands[start + p] = id;
            }
        }
    }

    private static int registerPalette(List<BlockState> palette,
            IdentityHashMap<BlockState, Integer> paletteIndex, BlockState state) {
        Integer existing = paletteIndex.get(state);
        if (existing != null) {
            return existing;
        }
        int id = palette.size();
        palette.add(state);
        paletteIndex.put(state, id);
        return id;
    }

    private static final java.util.Set<Integer> LOGGED_PLAN_FAILURES = new java.util.HashSet<>();
    private static final java.util.Set<Integer> LOGGED_PLAN_SUCCESSES = new java.util.HashSet<>();

    private static void logPlanFailure(NoiseGeneratorSettings settings, Emitter emitter, String stage) {
        int key = System.identityHashCode(settings);
        synchronized (LOGGED_PLAN_FAILURES) {
            if (!LOGGED_PLAN_FAILURES.add(key)) {
                return;
            }
        }
        System.out.println("[FCR] legacy terrain plan unsupported at " + stage + ": "
                + emitter.unsupportedDetail + " - falling back to vanilla generation for this dimension");
    }

    private static void logPlanSuccess(NoiseGeneratorSettings settings, Emitter emitter) {
        int key = System.identityHashCode(settings);
        synchronized (LOGGED_PLAN_SUCCESSES) {
            if (!LOGGED_PLAN_SUCCESSES.add(key)) {
                return;
            }
        }
        System.out.println("[FCR] legacy terrain plan compiled: nodes=" + emitter.nodes.size()
                + " stacks=" + emitter.stacks.size() + " splines=" + emitter.splines.size());
    }

    private static boolean emitterNeedsNewOps(Emitter emitter) {
        for (Node n : emitter.nodes) {
            if (n.op >= 23) {
                return true;
            }
        }
        return false;
    }

    private static void emitLegacyOreVein(SurfaceBuilder surf, MaterialCompiler mat,
            Emitter emitter, NoiseRouter router) {
        try {
            int toggleNode = emitter.emit(router.veinToggle());
            int ridgedNode = emitter.emit(router.veinRidged());
            int gapNode = emitter.emit(router.veinGap());
            if (toggleNode < 0 || ridgedNode < 0 || gapNode < 0) {
                mat.unsupported = true;
                return;
            }
            int oreIdx = surf.pushOp(17);
            surf.buf.u32(oreIdx + 1);
            surf.buf.u32(toggleNode);
            surf.buf.u32(ridgedNode);
            surf.buf.u32(gapNode);
            surf.buf.u32(mat.registerBlock(Blocks.COPPER_ORE.defaultBlockState()));
            surf.buf.u32(mat.registerBlock(Blocks.RAW_COPPER_BLOCK.defaultBlockState()));
            surf.buf.u32(mat.registerBlock(Blocks.GRANITE.defaultBlockState()));
            surf.buf.u32(mat.registerBlock(Blocks.DEEPSLATE_IRON_ORE.defaultBlockState()));
            surf.buf.u32(mat.registerBlock(Blocks.RAW_IRON_BLOCK.defaultBlockState()));
            surf.buf.u32(mat.registerBlock(Blocks.TUFF.defaultBlockState()));
            int[] copperY = veinTypeRange("COPPER");
            int[] ironY = veinTypeRange("IRON");
            surf.buf.i32(copperY[0]);
            surf.buf.i32(copperY[1]);
            surf.buf.i32(ironY[0]);
            surf.buf.i32(ironY[1]);
        } catch (Throwable t) {
            mat.unsupported = true;
        }
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static int[] veinTypeRange(String name) {
        try {
            Class<?> type = Class.forName("net.minecraft.world.level.levelgen.OreVeinifier$VeinType");
            Object value = Enum.valueOf((Class) type, name);
            return new int[] { (Integer) getField(value, "minY"), (Integer) getField(value, "maxY") };
        } catch (Throwable t) {
            return name.equals("COPPER") ? new int[] { 0, 50 } : new int[] { -60, -8 };
        }
    }

    private static byte[] encodePlan(WorldgenBindings bindings, RandomState state,
            NoiseGeneratorSettings settings, int minY, int height, List<BlockState> outPalette) {
        long seed = seedOf(state);
        PositionalRandomFactory randomFactory = (PositionalRandomFactory) getField(state, "random");
        WorldgenAnchorContext anchorCtx = WorldgenAnchorContext.create(minY, height, settings.seaLevel());
        Emitter emitter = new Emitter(state, settings, seed, anchorCtx);
        NoiseRouter router = state.router();
        int finalRoot = emitter.emit(router.finalDensity());
        int prelimRoot = emitter.emit(router.preliminarySurfaceLevel());
        int[] aquiferRoots = null;
        if (settings.aquifersEnabled() && aquifersEnabled()) {
            aquiferRoots = new int[6];
            aquiferRoots[0] = emitter.emit(router.barrierNoise());
            aquiferRoots[1] = emitter.emit(router.fluidLevelFloodednessNoise());
            aquiferRoots[2] = emitter.emit(router.fluidLevelSpreadNoise());
            aquiferRoots[3] = emitter.emit(router.lavaNoise());
            aquiferRoots[4] = emitter.addNode(0, 0.0);
            aquiferRoots[5] = prelimRoot;
        }
        if (finalRoot < 0 || prelimRoot < 0 || (aquiferRoots != null && aquiferRoots[5] < 0)) {
            logPlanFailure(settings, emitter, "density");
            return null;
        }
        for (int r : aquiferRoots == null ? new int[0] : aquiferRoots) {
            if (r < 0) {
                return null;
            }
        }

        List<BlockState> palette = new ArrayList<>();
        IdentityHashMap<BlockState, Integer> paletteIndex = new IdentityHashMap<>();
        registerPalette(palette, paletteIndex, Blocks.AIR.defaultBlockState());
        registerPalette(palette, paletteIndex, Blocks.STONE.defaultBlockState());
        int waterId = registerPalette(palette, paletteIndex, settings.defaultFluid());
        int lavaId = registerPalette(palette, paletteIndex, Blocks.LAVA.defaultBlockState());
        int packedIceId = registerPalette(palette, paletteIndex, Blocks.PACKED_ICE.defaultBlockState());
        int snowBlockId = registerPalette(palette, paletteIndex, Blocks.SNOW_BLOCK.defaultBlockState());
        int defaultId = registerPalette(palette, paletteIndex, settings.defaultBlock());

        SurfaceBuilder surf = new SurfaceBuilder();
        MaterialCompiler mat = new MaterialCompiler(emitter, surf, state, anchorCtx, palette, paletteIndex);
        if (settings.oreVeinsEnabled()) {
            emitLegacyOreVein(surf, mat, emitter, router);
            if (mat.unsupported || emitter.unsupported) {
                logPlanFailure(settings, emitter, "oreVeins");
                return null;
            }
        }
        Object surfaceRule = settings.surfaceRule();
        if (surfaceRule != null) {
            mat.emitRule(surfaceRule);
        } else {
            mat.unsupported = true;
        }
        if (mat.unsupported || emitter.unsupported) {
            logPlanFailure(settings, emitter, "material");
            return null;
        }
        surf.returnNone();

        int surfaceNoise = emitter.serializeStack(state.getOrCreateNoise(Noises.SURFACE));
        int surfaceSecondary = emitter.serializeStack(state.getOrCreateNoise(Noises.SURFACE_SECONDARY));
        int clayOffset = emitter.serializeStack(state.getOrCreateNoise(Noises.CLAY_BANDS_OFFSET));
        int[] ext = new int[6];
        ext[0] = emitter.serializeStack(state.getOrCreateNoise(Noises.BADLANDS_PILLAR));
        ext[1] = emitter.serializeStack(state.getOrCreateNoise(Noises.BADLANDS_PILLAR_ROOF));
        ext[2] = emitter.serializeStack(state.getOrCreateNoise(Noises.BADLANDS_SURFACE));
        ext[3] = emitter.serializeStack(state.getOrCreateNoise(Noises.ICEBERG_PILLAR));
        ext[4] = emitter.serializeStack(state.getOrCreateNoise(Noises.ICEBERG_PILLAR_ROOF));
        ext[5] = emitter.serializeStack(state.getOrCreateNoise(Noises.ICEBERG_SURFACE));
        if (surfaceNoise < 0 || surfaceSecondary < 0 || clayOffset < 0 || emitter.unsupported) {
            logPlanFailure(settings, emitter, "surfaceStacks");
            return null;
        }
        for (int e : ext) {
            if (e < 0) {
                return null;
            }
        }
        RandomSource bandRandom = randomFactory.fromHashOf(Identifier.withDefaultNamespace("clay_bands"));
        int[] clayBands = generateClayBands(bandRandom, palette, paletteIndex);
        PositionalRandomFactory surfaceFactory = randomFactory;
        PositionalRandomFactory aquiferFactory = state.aquiferRandom();
        PositionalRandomFactory oreFactory = state.oreRandom();

        ByteBuf buf = new ByteBuf();
        buf.bytes("FCV2".getBytes(StandardCharsets.US_ASCII), 4);
        buf.u32(1);
        buf.u8(1);
        buf.i32(settings.seaLevel());
        buf.i32(-54);
        buf.i32(minY);
        buf.i32(height);
        buf.u32(waterId);
        buf.u32(lavaId);
        buf.u32(finalRoot);
        buf.u32(prelimRoot);
        buf.u32(prelimRoot);
        if (aquiferRoots != null) {
            buf.u8(1);
            for (int r : aquiferRoots) {
                buf.u32(r);
            }
        } else {
            buf.u8(0);
        }
        emitter.writeFactory(buf, aquiferFactory);
        buf.u32(surfaceNoise);
        buf.u32(surfaceSecondary);
        buf.u32(clayOffset);
        for (int e : ext) {
            buf.u32(e);
        }
        emitter.writeFactory(buf, surfaceFactory);
        emitter.writeFactory(buf, oreFactory);
        for (int b : clayBands) {
            buf.u32(b);
        }
        buf.u64(fnv1a64(Identifier.withDefaultNamespace("eroded_badlands").toString()));
        buf.u64(fnv1a64(Identifier.withDefaultNamespace("frozen_ocean").toString()));
        buf.u64(fnv1a64(Identifier.withDefaultNamespace("deep_frozen_ocean").toString()));
        buf.u32(packedIceId);
        buf.u32(snowBlockId);
        buf.u32(defaultId);
        buf.u32(palette.size());
        for (BlockState st : palette) {
            int flags = 0;
            if (!st.getFluidState().isEmpty()) {
                flags |= 1;
            }
            if (st.is(Blocks.BEDROCK)) {
                flags |= 2;
            }
            if (st.is(Blocks.DIRT)) {
                flags |= 4;
            }
            buf.u8(flags);
        }
        writeDensityTables(buf, emitter);
        buf.u32(surf.opCount);
        byte[] surfBytes = surf.buf.toArray();
        buf.bytes(surfBytes, surfBytes.length);
        if (emitter.unsupported) {
            logPlanFailure(settings, emitter, "final");
            return null;
        }
        if (!bindings.supportsBeardierTerrain() && emitterNeedsNewOps(emitter)) {
            return null;
        }
        outPalette.clear();
        outPalette.addAll(palette);
        logPlanSuccess(settings, emitter);
        return buf.toArray();
    }

    public static void writeDensityTables(ByteBuf buf, Emitter emitter) {
        buf.u32(emitter.stacks.size());
        for (List<NoiseLayerInfo> stack : emitter.stacks) {
            buf.u32(stack.size());
            for (NoiseLayerInfo l : stack) {
                buf.u8(l.kind);
                buf.f64(l.frequency);
                buf.f32(l.amplitude);
                buf.f64(l.offsetScale);
                buf.u8(l.hasFudge ? 1 : 0);
                if (l.hasFudge) {
                    buf.f64(l.fudge);
                }
                if (l.kind == 2) {
                    buf.bytes(l.perms, 256);
                    buf.f64(l.ox);
                    buf.f64(l.oy);
                    buf.f64(l.oz);
                } else {
                    buf.u64(l.lo);
                    buf.u64(l.hi);
                }
            }
        }
        buf.u32(emitter.nodes.size());
        for (Node n : emitter.nodes) {
            buf.u8(n.op);
            for (int i = 0; i < 8; i++) {
                buf.f64(n.args[i]);
            }
        }
        buf.u32(emitter.splines.size());
        for (SplineEntry sp : emitter.splines) {
            if (sp.isConstant) {
                buf.u8(0);
                buf.f32(sp.constant);
            } else {
                buf.u8(1);
                buf.u32(sp.coordinate);
                buf.u32(sp.locations.length);
                for (float v : sp.locations) {
                    buf.f32(v);
                }
                for (float v : sp.derivatives) {
                    buf.f32(v);
                }
                for (int v : sp.values) {
                    buf.u32(v);
                }
            }
        }
    }

    private static void syncCacheGenerationLocked(long generation) {
        if (cachedEngineGeneration == generation) {
            return;
        }
        for (NativePlan stale : PLAN_CACHE.values()) {
            try {
                stale.release();
            } catch (Throwable ignored) {
            }
        }
        PLAN_CACHE.clear();
        FAILED_PLAN_KEYS.clear();
        cachedEngineGeneration = generation;
    }

    public static NativePlan getOrCompile(WorldgenBindings bindings, NoiseGeneratorSettings settings,
            RandomState state, int minY, int height) {
        if (bindings == null || !bindings.supportsFullTerrain() || settings == null || state == null) {
            return null;
        }
        long generation = NativeEngine.engineGeneration();
        PlanKey key = new PlanKey(settings, seedOf(state), minY, height, settings.useLegacyRandomSource(), aquifersEnabled(), customDatapackEnabled());
        synchronized (CACHE_LOCK) {
            syncCacheGenerationLocked(generation);
            NativePlan cached = PLAN_CACHE.get(key);
            if (cached != null) {
                cached.retain();
                return cached;
            }
            if (FAILED_PLAN_KEYS.contains(key)) {
                return null;
            }
        }
        List<BlockState> palette = new ArrayList<>();
        byte[] bytes;
        try {
            bytes = encodePlan(bindings, state, settings, minY, height, palette);
        } catch (Throwable t) {
            synchronized (CACHE_LOCK) {
                if (cachedEngineGeneration == generation) {
                    FAILED_PLAN_KEYS.add(key);
                }
            }
            return null;
        }
        if (bytes == null) {
            synchronized (CACHE_LOCK) {
                if (cachedEngineGeneration == generation) {
                    FAILED_PLAN_KEYS.add(key);
                }
            }
            return null;
        }
        long handle = bindings.createTerrainPlan(bytes);
        if (handle == 0L) {
            synchronized (CACHE_LOCK) {
                if (cachedEngineGeneration == generation) {
                    FAILED_PLAN_KEYS.add(key);
                }
            }
            return null;
        }
        NativePlan plan = new NativePlan(bindings, handle, palette.toArray(new BlockState[0]), minY, height);
        synchronized (CACHE_LOCK) {
            long currentGeneration = NativeEngine.engineGeneration();
            syncCacheGenerationLocked(currentGeneration);
            if (currentGeneration != generation) {
                try {
                    plan.release();
                } catch (Throwable ignored) {
                }
                return null;
            }
            NativePlan existing = PLAN_CACHE.get(key);
            if (existing != null) {
                plan.release();
                existing.retain();
                return existing;
            }
            PLAN_CACHE.put(key, plan);
            plan.retain();
            if (PLAN_CACHE.size() > MAX_CACHED_PLANS) {
                var it = PLAN_CACHE.values().iterator();
                if (it.hasNext()) {
                    NativePlan evicted = it.next();
                    it.remove();
                    evicted.release();
                }
            }
        }
        return plan;
    }

    private static final class MutableContext implements DensityFunction.FunctionContext {
        int x;
        int y;
        int z;

        @Override
        public int blockX() {
            return this.x;
        }

        @Override
        public int blockY() {
            return this.y;
        }

        @Override
        public int blockZ() {
            return this.z;
        }
    }

    private static float[] computeBeardierGrid(ChunkScratch scratch, ChunkAccess chunk,
            StructureManager structureManager, int height) {
        if (structureManager == null) {
            return null;
        }
        try {
            Beardifier beardier = Beardifier.forStructuresInChunk(structureManager, chunk.getPos());
            Object piecesObj = getField(beardier, "pieces");
            Object junctionsObj = getField(beardier, "junctions");
            boolean hasPieces = piecesObj instanceof List<?> list && !list.isEmpty();
            boolean hasJunctions = junctionsObj instanceof List<?> list && !list.isEmpty();
            if (!hasPieces && !hasJunctions) {
                return null;
            }
            int need = 16 * height * 16;
            if (scratch.beardier.length != need) {
                scratch.beardier = new float[need];
            } else {
                java.util.Arrays.fill(scratch.beardier, 0.0f);
            }
            int minX = chunk.getPos().getMinBlockX();
            int minZ = chunk.getPos().getMinBlockZ();
            int minY = chunk.getMinY();
            MutableContext ctx = scratch.beardierCtx;
            int cellsY = height / 4;
            int cornersY = cellsY + 1;
            if (scratch.beardierCorners.length != 5 * cornersY * 5) {
                scratch.beardierCorners = new double[5 * cornersY * 5];
            }
            double[] corners = scratch.beardierCorners;
            for (int cx = 0; cx < 5; cx++) {
                ctx.x = minX + cx * 4;
                for (int cz = 0; cz < 5; cz++) {
                    int base = (cx * 5 + cz) * cornersY;
                    ctx.z = minZ + cz * 4;
                    for (int cy = 0; cy < cornersY; cy++) {
                        ctx.y = minY + cy * 4;
                        corners[base + cy] = beardier.compute(ctx);
                    }
                }
            }
            for (int ix = 0; ix < 16; ix++) {
                int gx = Math.min(ix / 4, 3);
                double fx = (ix % 4) / 4.0;
                for (int iz = 0; iz < 16; iz++) {
                    int gz = Math.min(iz / 4, 3);
                    double fz = (iz % 4) / 4.0;
                    int base = (ix * 16 + iz) * height;
                    for (int iy = 0; iy < height; iy++) {
                        int gy = Math.min(iy / 4, cellsY - 1);
                        double fy = (iy % 4) / 4.0;
                        double c000 = corners[(gx * 5 + gz) * cornersY + gy];
                        double c100 = corners[((gx + 1) * 5 + gz) * cornersY + gy];
                        double c010 = corners[(gx * 5 + gz) * cornersY + gy + 1];
                        double c110 = corners[((gx + 1) * 5 + gz) * cornersY + gy + 1];
                        double c001 = corners[(gx * 5 + gz + 1) * cornersY + gy];
                        double c101 = corners[((gx + 1) * 5 + gz + 1) * cornersY + gy];
                        double c011 = corners[(gx * 5 + gz + 1) * cornersY + gy + 1];
                        double c111 = corners[((gx + 1) * 5 + gz + 1) * cornersY + gy + 1];
                        double x00 = c000 + fx * (c100 - c000);
                        double x10 = c010 + fx * (c110 - c010);
                        double x01 = c001 + fx * (c101 - c001);
                        double x11 = c011 + fx * (c111 - c011);
                        double y0 = x00 + fy * (x10 - x00);
                        double y1 = x01 + fy * (x11 - x01);
                        scratch.beardier[base + iy] = (float) (y0 + fz * (y1 - y0));
                    }
                }
            }
            return scratch.beardier;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean buildChunk(NativePlan plan, WorldgenBindings bindings, ChunkAccess chunk,
            StructureManager structureManager) {
        if (plan == null || bindings == null || chunk == null) {
            return false;
        }
        int sections = chunk.getSectionsCount();
        int height = sections * 16;
        int minY = chunk.getMinY();
        if (plan.height != height || plan.minY != minY) {
            return false;
        }
        ChunkScratch scratch = CHUNK_SCRATCH.get();
        scratch.ensureBlocks(sections);
        scratch.resetBiomeProps();
        LevelChunkSection[] sectionsArr = chunk.getSections();
        int sectionBase = chunk.getMinSectionY();
        Holder<Biome> lastHolder = null;
        short lastSid = 0;
        for (int s = 0; s < sections; s++) {
            int sectionIndex = (minY >> 4) + s - sectionBase;
            if (sectionIndex < 0 || sectionIndex >= sectionsArr.length) {
                return false;
            }
            LevelChunkSection section = sectionsArr[sectionIndex];
            int base = s * 4096;
            for (int qy = 0; qy < 4; qy++) {
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        Holder<Biome> holder = section.getBiomes().get(qx, qy, qz);
                        short sid;
                        if (holder == lastHolder) {
                            sid = lastSid;
                        } else {
                            int id = scratch.addBiome(holder);
                            if (scratch.biomeMods[id] < 0) {
                                return false;
                            }
                            sid = (short) id;
                            lastHolder = holder;
                            lastSid = sid;
                        }
                        int qxBase = qx << 2;
                        int qzBase = qz << 2;
                        for (int ly = qy << 2; ly < (qy << 2) + 4; ly++) {
                            int yBase = base + (ly << 8);
                            for (int lz = qzBase; lz < qzBase + 4; lz++) {
                                int zBase = yBase + (lz << 4) + qxBase;
                                scratch.biomeIds[zBase] = sid;
                                scratch.biomeIds[zBase + 1] = sid;
                                scratch.biomeIds[zBase + 2] = sid;
                                scratch.biomeIds[zBase + 3] = sid;
                            }
                        }
                    }
                }
            }
        }
        float[] beardier = bindings.supportsBeardierTerrain()
                ? computeBeardierGrid(scratch, chunk, structureManager, height)
                : null;
        int rc;
        if (beardier != null) {
            rc = bindings.buildChunkV3(
                    plan.handle,
                    chunk.getPos().getMinBlockX(),
                    chunk.getPos().getMinBlockZ(),
                    sections,
                    null,
                    0,
                    scratch.biomeIds,
                    scratch.biomeHashes,
                    scratch.biomeTemps,
                    scratch.biomeMods,
                    scratch.outBlocks,
                    scratch.outPost,
                    minY,
                    beardier);
        } else {
            rc = bindings.buildChunkV2(
                    plan.handle,
                    chunk.getPos().getMinBlockX(),
                    chunk.getPos().getMinBlockZ(),
                    sections,
                    null,
                    0,
                    scratch.biomeIds,
                    scratch.biomeHashes,
                    scratch.biomeTemps,
                    scratch.biomeMods,
                    scratch.outBlocks,
                    scratch.outPost);
        }
        if (rc != WorldgenBindings.WG_OK) {
            return false;
        }
        if (!GenerationPlan.applyTerrainOutput(chunk, plan.palette, scratch.outBlocks, scratch.outPost, sections)) {
            return false;
        }
        return true;
    }

    public static CompletableFuture<ChunkAccess> tryBuildTerrain(
            Holder<NoiseGeneratorSettings> settingsHolder,
            ChunkAccess chunk,
            RandomState randomState,
            boolean blenderEmpty) {
        return tryBuildTerrain(settingsHolder, chunk, randomState, blenderEmpty, null);
    }

    private static boolean aquifersEnabled() {
        try {
            return dev.fcr.compatibility.fallback.FcrRuntime.config()
                    .getBoolean("optimization.generation.aquifers", true);
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean customDatapackEnabled() {
        try {
            return dev.fcr.compatibility.fallback.FcrRuntime.config()
                    .customDatapackWorldgenEnabled();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean worldgenTerrainEnabled() {
        try {
            return dev.fcr.compatibility.fallback.FcrRuntime.config()
                    .getBoolean("optimization.worldgen.terrain", true);
        } catch (Throwable t) {
            return true;
        }
    }

    public static CompletableFuture<ChunkAccess> tryBuildTerrain(
            Holder<NoiseGeneratorSettings> settingsHolder,
            ChunkAccess chunk,
            RandomState randomState,
            boolean blenderEmpty,
            StructureManager structureManager) {
        if (!worldgenTerrainEnabled()
                || randomState == null || settingsHolder == null || chunk == null || !blenderEmpty) {
            return null;
        }
        WorldgenBindings bindings = NativeEngine.worldgen();
        if (bindings == null || !bindings.supportsFullTerrain()) {
            return null;
        }
        NoiseGeneratorSettings settings = settingsHolder.value();
        var noiseSettings = settings.noiseSettings()
                .clampToHeightAccessor(chunk.getHeightAccessorForGeneration());
        if (noiseSettings.height() <= 0) {
            return null;
        }
        NativePlan plan = getOrCompile(bindings, settings, randomState, noiseSettings.minY(), noiseSettings.height());
        if (plan == null) {
            return null;
        }
        try {
            if (!buildChunk(plan, bindings, chunk, structureManager)) {
                return null;
            }
        } finally {
            plan.release();
        }
        NATIVE_TERRAIN.put(chunk, Boolean.TRUE);
        return CompletableFuture.completedFuture(chunk);
    }

    private static final class BiomePalettePlan {
        final long handle;
        final List<Holder<Biome>> palette;
        private final WorldgenBindings bindings;
        private int refs = 1;
        private boolean destroyed;

        BiomePalettePlan(WorldgenBindings bindings, long handle, List<Holder<Biome>> palette) {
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
            if (!(o instanceof BiomePalettePlan other)) {
                return false;
            }
            return this.handle == other.handle && this.palette == other.palette;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(this.handle);
        }
    }

    private static final int MAX_CACHED_BIOME_PLANS = 8;
    private static long cachedBiomeEngineGeneration = -1L;
    private static final Map<BiomeKey, BiomePalettePlan> BIOME_CACHE =
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<BiomeKey, BiomePalettePlan> eldest) {
                    if (this.size() > MAX_CACHED_BIOME_PLANS) {
                        eldest.getValue().release();
                        return true;
                    }
                    return false;
                }
            };

    private static final class BiomeKey {
        final NoiseGeneratorSettings settings;
        final long seed;
        final Climate.ParameterList<?> table;
        final boolean customDatapack;
        final int minY;
        final int height;

        BiomeKey(NoiseGeneratorSettings settings, long seed, Climate.ParameterList<?> table,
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
            if (!(o instanceof BiomeKey k)) {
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

    private static Climate.ParameterList<Holder<Biome>> biomeTableOf(MultiNoiseBiomeSource source) {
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

    private static byte[] compileBiomePlan(
            RandomState state,
            NoiseGeneratorSettings settings,
            Climate.ParameterList<Holder<Biome>> table,
            List<Holder<Biome>> palette,
            int minY,
            int height) {
        if (state == null || settings == null || table == null) {
            return null;
        }
        NoiseRouter router = state.router();
        if (router == null) {
            return null;
        }
        Emitter emitter = new Emitter(
                state, settings, seedOf(state),
                WorldgenAnchorContext.create(minY, height, settings.seaLevel()));
        int[] roots = new int[6];
        Object[] fns = {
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
        ByteBuf buf = new ByteBuf();
        buf.bytes("FBV1".getBytes(StandardCharsets.US_ASCII), 4);
        buf.u32(1);
        for (int r : roots) {
            buf.u32(r);
        }
        writeDensityTables(buf, emitter);
        if (emitter.unsupported) {
            return null;
        }
        WorldgenBindings biomeBindings = NativeEngine.worldgen();
        if (biomeBindings != null && !biomeBindings.supportsBeardierTerrain() && emitterNeedsNewOps(emitter)) {
            return null;
        }
        List<Pair<Climate.ParameterPoint, Holder<Biome>>> values = table.values();
        buf.u32(values.size());
        for (Pair<Climate.ParameterPoint, Holder<Biome>> pair : values) {
            Climate.ParameterPoint p = pair.getFirst();
            Holder<Biome> holder = pair.getSecond();
            buf.u64(p.temperature().min());
            buf.u64(p.temperature().max());
            buf.u64(p.humidity().min());
            buf.u64(p.humidity().max());
            buf.u64(p.continentalness().min());
            buf.u64(p.continentalness().max());
            buf.u64(p.erosion().min());
            buf.u64(p.erosion().max());
            buf.u64(p.depth().min());
            buf.u64(p.depth().max());
            buf.u64(p.weirdness().min());
            buf.u64(p.weirdness().max());
            buf.u64(p.offset());
            Integer id = lookup.get(holder);
            if (id == null) {
                id = palette.size();
                lookup.put(holder, id);
                palette.add(holder);
            }
            buf.u32(id);
        }
        if (palette.isEmpty()) {
            return null;
        }
        return buf.toArray();
    }

    private static BiomePalettePlan biomePlanFor(
            WorldgenBindings bindings,
            RandomState state,
            NoiseGeneratorSettings settings,
            Climate.ParameterList<Holder<Biome>> table,
            int minY,
            int height) {
        long generation = NativeEngine.engineGeneration();
        if (cachedBiomeEngineGeneration != generation) {
            for (BiomePalettePlan stale : BIOME_CACHE.values()) {
                try {
                    stale.release();
                } catch (Throwable ignored) {
                }
            }
            BIOME_CACHE.clear();
            cachedBiomeEngineGeneration = generation;
        }
        BiomeKey key = new BiomeKey(settings, seedOf(state), table, customDatapackEnabled(), minY, height);
        BiomePalettePlan cached = BIOME_CACHE.get(key);
        if (cached != null) {
            cached.retain();
            return cached;
        }
        List<Holder<Biome>> palette = new ArrayList<>();
        byte[] bytes = compileBiomePlan(state, settings, table, palette, minY, height);
        if (bytes == null) {
            return null;
        }
        long handle = bindings.createBiomePlan(bytes);
        if (handle == 0L) {
            return null;
        }
        BiomePalettePlan plan = new BiomePalettePlan(bindings, handle, palette);
        long currentGeneration = NativeEngine.engineGeneration();
        if (currentGeneration != generation) {
            try {
                plan.release();
            } catch (Throwable ignored) {
            }
            return null;
        }
        BIOME_CACHE.put(key, plan);
        plan.retain();
        return plan;
    }

    public static FcrNoiseBiomeLookup tryCreateBiomeResolver(
            ChunkGenerator generator,
            RandomState state,
            ChunkAccess chunk) {
        if (!worldgenTerrainEnabled()) {
            return null;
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
            Climate.ParameterList<Holder<Biome>> table = biomeTableOf(source);
            if (table == null) {
                return null;
            }
            BiomePalettePlan plan;
            synchronized (BIOME_CACHE) {
                plan = biomePlanFor(bindings, state, settings, table, chunk.getMinY(), chunk.getHeight());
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
//?}
