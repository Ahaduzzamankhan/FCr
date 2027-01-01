package dev.fcr.worldgen;

//? if >=26.3 {
import dev.fcr.integration.mixin.RandomStateAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.CubicSpline;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.TilingMode;
import net.minecraft.world.level.levelgen.densityfunction.generator.ConstantFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.DistanceToPointFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.EndIslandFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.GradientFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.NoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.ShiftNoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.SimpleDensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BlendDensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.CacheFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.ClampFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.FindTopSurfaceFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.IntervalSelectFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.LerpFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.PowFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.RangeChoiceFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.RoundFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.SliceFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.SplineFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.UnaryFunction;
import net.minecraft.world.level.levelgen.material.condition.AbovePreliminarySurfaceCondition;
import net.minecraft.world.level.levelgen.material.condition.BiomeCondition;
import net.minecraft.world.level.levelgen.material.condition.HoleCondition;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;
import net.minecraft.world.level.levelgen.material.condition.NoiseThresholdCondition;
import net.minecraft.world.level.levelgen.material.condition.NotCondition;
import net.minecraft.world.level.levelgen.material.condition.SteepCondition;
import net.minecraft.world.level.levelgen.material.condition.StoneDepthCondition;
import net.minecraft.world.level.levelgen.material.condition.TemperatureCondition;
import net.minecraft.world.level.levelgen.material.condition.VerticalGradientCondition;
import net.minecraft.world.level.levelgen.material.condition.WaterCondition;
import net.minecraft.world.level.levelgen.material.condition.YCondition;
import net.minecraft.world.level.levelgen.material.rule.BandlandsRule;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.OreVeinRule;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;
import net.minecraft.world.level.levelgen.placement.CaveSurface;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.GradientNoise;
import net.minecraft.world.level.levelgen.synth.Noise;
import net.minecraft.world.level.levelgen.synth.NoiseStack;
import net.minecraft.world.level.levelgen.synth.SmearedPerlinNoise;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class FullTerrainPlanCompiler {
    private static final int MAX_CACHED_PLANS = 8;
    private static final Object CACHE_LOCK = new Object();
    private static final java.util.Set<PlanKey> FAILED_PLAN_KEYS = new java.util.HashSet<>();
    private static final LinkedHashMap<PlanKey, NativePlan> PLAN_CACHE =
            new LinkedHashMap<>(16, 0.75f, true);
    private static long cachedEngineGeneration = -1L;

    private static final ThreadLocal<ChunkScratch> CHUNK_SCRATCH =
            ThreadLocal.withInitial(ChunkScratch::new);

    private FullTerrainPlanCompiler() {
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
        long[] carveWords = new long[0];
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

    static final class Emitter {
        final RandomState state;
        final NoiseGeneratorSettings settings;
        final long seed;
        final boolean legacy;
        final PositionalRandomFactory randomFactory;
        final WorldgenAnchorContext anchorCtx;

        final List<List<NoiseLayerInfo>> stacks = new ArrayList<>();
        final IdentityHashMap<Noise, Integer> stackIds = new IdentityHashMap<>();
        final List<Node> nodes = new ArrayList<>();
        final IdentityHashMap<DensityFunction, Integer> nodeIds = new IdentityHashMap<>();
        final List<SplineEntry> splines = new ArrayList<>();
        boolean unsupported = false;
        String unsupportedDetail = "";

        Emitter(RandomState state, NoiseGeneratorSettings settings, long seed, WorldgenAnchorContext anchorCtx) {
            this.state = state;
            this.settings = settings;
            this.seed = seed;
            this.legacy = settings.useLegacyRandomSource();
            this.randomFactory = ((RandomStateAccessor) (Object) state).fcr$random();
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

        Noise noiseFor(Holder<net.minecraft.world.level.levelgen.synth.NormalNoise> holder) {
            ResourceKey<net.minecraft.world.level.levelgen.synth.NormalNoise> key = holder.unwrapKey().orElse(null);
            if (key == null) {
                this.unsupported = true;
                return null;
            }
            return this.state.getOrCreateNoise(key);
        }

        Noise noiseFor(ResourceKey<net.minecraft.world.level.levelgen.synth.NormalNoise> key) {
            if (key == null) {
                this.unsupported = true;
                return null;
            }
            return this.state.getOrCreateNoise(key);
        }

        int serializeStack(Noise noise) {
            Integer existing = this.stackIds.get(noise);
            if (existing != null) {
                return existing;
            }
            Object layersObj = getField(noise, "layers");
            if (!(layersObj instanceof Object[] layers) || layers.length == 0) {
                this.unsupported = true;
                return -1;
            }
            List<NoiseLayerInfo> out = new ArrayList<>(layers.length);
            for (Object layer : layers) {
                Object layerNoise = getField(layer, "noise");
                double frequency = (Double) getField(layer, "frequency");
                float amplitude = (Float) getField(layer, "amplitude");
                if (!(layerNoise instanceof GradientNoise gradient)) {
                    this.unsupported = true;
                    return -1;
                }
                byte[] perms = (byte[]) getField(gradient, "perms");
                double ox = (Double) getField(gradient, "offsetX");
                double oy = (Double) getField(gradient, "offsetY");
                double oz = (Double) getField(gradient, "offsetZ");
                boolean smeared = layerNoise instanceof SmearedPerlinNoise;
                double fudge = 0.0;
                if (smeared) {
                    fudge = (Double) getField(layerNoise, "fudgeYScale");
                }
                out.add(new NoiseLayerInfo(2, frequency, amplitude, 0.0, fudge, smeared, 0L, 0L,
                        perms, ox, oy, oz));
            }
            int id = this.addStack(out);
            this.stackIds.put(noise, id);
            return id;
        }

        RandomSource createRandom(Identifier id) {
            if (this.legacy && id.equals(BlendedNoise.NOISE_SEED)) {
                return new LegacyRandomSource(this.seed);
            }
            return this.randomFactory.fromHashOf(id);
        }

        void writeFactory(ByteBuf buf, PositionalRandomFactory factory) {
            if (factory == null) {
                buf.u8(0);
                buf.u64(0L);
                buf.u64(0L);
                return;
            }
            String name = factory.getClass().getName();
            if (name.endsWith("XoroshiroPositionalRandomFactory")) {
                buf.u8(0);
                buf.u64((Long) getField(factory, "seedLo"));
                buf.u64((Long) getField(factory, "seedHi"));
            } else if (name.endsWith("LegacyPositionalRandomFactory")) {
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

        int emit(DensityFunction fn) {
            if (fn == null) {
                this.unsupported = true;
                return -1;
            }
            Integer existing = this.nodeIds.get(fn);
            if (existing != null) {
                return existing;
            }
            int id = this.emitUncached(fn, true);
            if (id >= 0) {
                this.nodeIds.put(fn, id);
            } else if (this.unsupportedDetail.isEmpty()) {
                this.unsupportedDetail = fn.getClass().getSimpleName();
            }
            return id;
        }

        private int emitUncached(DensityFunction fn, boolean record) {
            if (fn.getClass().getSimpleName().equals("HolderHolder")) {
                try {
                    Object holder = invokeNoArg(fn, "function");
                    Object value = invokeNoArg(holder, "value");
                    int inner = this.emit((DensityFunction) value);
                    if (inner >= 0 && record) {
                        this.nodeIds.put(fn, inner);
                    }
                    return inner;
                } catch (Throwable ignored) {
                    this.unsupported = true;
                    return -1;
                }
            }
            if (fn instanceof CacheFunction c) {
                int inner = this.emit(c.input());
                if (inner >= 0 && record) {
                    this.nodeIds.put(fn, inner);
                }
                return inner;
            }
            if (fn instanceof BlendDensityFunction bd) {
                int inner = this.emit(bd.input());
                if (inner >= 0 && record) {
                    this.nodeIds.put(fn, inner);
                }
                return inner;
            }
            if (fn instanceof ConstantFunction c) {
                return this.addNode(0, c.value());
            }
            if (fn instanceof SimpleDensityFunction s) {
                return this.addNode(22, s.ordinal());
            }
            if (fn instanceof ClampFunction c) {
                int input = this.emit(c.input());
                if (input < 0) {
                    return -1;
                }
                return this.addNode(4, input, c.min(), c.max());
            }
            if (fn instanceof LerpFunction l) {
                int alpha = this.emit(l.alpha());
                int first = this.emit(l.first());
                int second = this.emit(l.second());
                if (alpha < 0 || first < 0 || second < 0) {
                    return -1;
                }
                return this.addNode(5, alpha, first, second);
            }
            if (fn instanceof BinaryFunction b) {
                int code = switch (b.type().name()) {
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
                int left = this.emit(b.left());
                int right = this.emit(b.right());
                if (left < 0 || right < 0) {
                    return -1;
                }
                return this.addNode(3, code, left, right);
            }
            if (fn instanceof UnaryFunction u) {
                int code = switch (u.type().name()) {
                    case "ABS" -> 0;
                    case "SQUARE" -> 1;
                    case "CUBE" -> 2;
                    case "HALF_NEGATIVE" -> 3;
                    case "QUARTER_NEGATIVE" -> 4;
                    case "SQUEEZE" -> 5;
                    case "RECIPROCAL" -> 6;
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
                int input = this.emit(u.input());
                if (input < 0) {
                    return -1;
                }
                return this.addNode(2, code, input);
            }
            if (fn instanceof RangeChoiceFunction r) {
                int input = this.emit(r.input());
                int inRange = this.emit(r.whenInRange());
                int outRange = this.emit(r.whenOutOfRange());
                if (input < 0 || inRange < 0 || outRange < 0) {
                    return -1;
                }
                return this.addNode(9, input, r.minInclusive(), r.maxExclusive(), inRange, outRange);
            }
            if (fn instanceof IntervalSelectFunction is) {
                int input = this.emit(is.input());
                if (input < 0) {
                    return -1;
                }
                int count = is.functions().size();
                int[] branches = new int[count];
                for (int i = 0; i < count; i++) {
                    branches[i] = this.emit(is.functions().get(i));
                    if (branches[i] < 0) {
                        return -1;
                    }
                }
                int current = branches[count - 1];
                for (int i = count - 2; i >= 0; i--) {
                    float maxEx = is.thresholds().getFloat(i);
                    float minIn = i == 0 ? Float.NEGATIVE_INFINITY : is.thresholds().getFloat(i - 1);
                    current = this.addNode(9, input, minIn, maxEx, branches[i], current);
                }
                return current;
            }
            if (fn instanceof PowFunction p) {
                int base = this.emit(p.base());
                int exp = this.emit(p.exponent());
                if (base < 0 || exp < 0) {
                    return -1;
                }
                return this.addNode(10, base, 0.0, exp);
            }
            if (fn instanceof RoundFunction r) {
                int code = r.type().ordinal();
                int input = this.emit(r.input());
                int multiple = this.emit(r.multiple());
                if (input < 0 || multiple < 0) {
                    return -1;
                }
                return this.addNode(11, code, input, multiple);
            }
            if (fn instanceof SliceFunction s) {
                int axis = switch (s.axis()) {
                    case X -> 0;
                    case Y -> 1;
                    case Z -> 2;
                };
                int input = this.emit(s.input());
                if (input < 0) {
                    return -1;
                }
                return this.addNode(12, axis, s.coordinate(), input);
            }
            if (fn instanceof DistanceToPointFunction d) {
                int metric = switch (d.metric().name()) {
                    case "EUCLIDEAN" -> 0;
                    case "EUCLIDEAN_SQUARED" -> 1;
                    case "MANHATTAN" -> 2;
                    case "CHEBYSHEV" -> 3;
                    default -> -1;
                };
                if (metric < 0) {
                    this.unsupported = true;
                    return -1;
                }
                Vec3i pt = d.point();
                return this.addNode(6, pt.getX(), pt.getY(), pt.getZ(), metric);
            }
            if (fn instanceof EndIslandFunction) {
                return this.addNode(14, Double.longBitsToDouble(this.seed));
            }
            if (fn instanceof GradientFunction g) {
                int axis = switch (g.axis()) {
                    case X -> 0;
                    case Y -> 1;
                    case Z -> 2;
                };
                int tiling = switch (g.tiling()) {
                    case CLAMP_TO_EDGE -> 0;
                    case REPEAT -> 1;
                    case MIRRORED_REPEAT -> 2;
                };
                int from = resolveGradientCoordValue(g, "fromCoordinate", this.anchorCtx);
                int to = resolveGradientCoordValue(g, "toCoordinate", this.anchorCtx);
                if (from == Integer.MIN_VALUE || to == Integer.MIN_VALUE) {
                    this.unsupported = true;
                    return -1;
                }
                return this.addNode(16, axis, tiling, from, to, g.fromValue(), g.toValue());
            }
            if (fn instanceof NoiseFunction nf) {
                Noise noise = this.noiseFor(nf.noise());
                if (noise == null) {
                    return -1;
                }
                int stack = this.serializeStack(noise);
                if (stack < 0) {
                    return -1;
                }
                DensityFunction zero = DensityFunctions.zero();
                boolean shifted = !nf.shiftX().equals(zero) || !nf.shiftY().equals(zero) || !nf.shiftZ().equals(zero);
                if (!shifted) {
                    return this.addNode(7, stack, nf.xzScale(), nf.yScale(), 1.0);
                }
                int sx = this.emit(nf.shiftX());
                int sy = this.emit(nf.shiftY());
                int sz = this.emit(nf.shiftZ());
                if (sx < 0 || sy < 0 || sz < 0) {
                    return -1;
                }
                return this.addNode(8, stack, sx, sy, sz, nf.xzScale(), nf.yScale(), 1.0);
            }
            if (fn instanceof ShiftNoiseFunction sn) {
                Noise noise = this.noiseFor(sn.offsetNoise());
                if (noise == null) {
                    return -1;
                }
                int stack = this.serializeStack(noise);
                if (stack < 0) {
                    return -1;
                }
                if (sn instanceof ShiftNoiseFunction.ShiftB) {
                    return this.addNode(15, stack, 0.25, 4.0);
                }
                if (sn instanceof ShiftNoiseFunction.ShiftA) {
                    return this.addNode(7, stack, 0.25, 0.0, 4.0);
                }
                if (sn instanceof ShiftNoiseFunction.Shift) {
                    return this.addNode(7, stack, 0.25, 0.25, 4.0);
                }
                this.unsupported = true;
                return -1;
            }
            if (fn instanceof BlendedNoise bn) {
                RandomSource rs = this.createRandom(BlendedNoise.NOISE_SEED);
                BlendedNoise.FbmSet set = bn.createFbmSet(rs);
                int minStack = this.serializeStack(set.minLimitNoise());
                int maxStack = this.serializeStack(set.maxLimitNoise());
                int mainStack = this.serializeStack(set.mainNoise());
                if (minStack < 0 || maxStack < 0 || mainStack < 0) {
                    return -1;
                }
                double xz = 684.412 * bn.xzScale();
                double y = 684.412 * bn.yScale();
                double xzMain = xz / bn.xzFactor();
                double yMain = y / bn.yFactor();
                return this.addNode(18, minStack, maxStack, mainStack, xz, y, xzMain, yMain,
                        y * bn.smearScaleMultiplier());
            }
            if (fn instanceof SplineFunction sf) {
                int root = this.emitSpline(sf.spline());
                if (root < 0) {
                    return -1;
                }
                return this.addNode(17, root);
            }
            if (fn instanceof FindTopSurfaceFunction ft) {
                int density = this.emit(ft.density());
                int upper = this.emit(ft.upperBound());
                if (density < 0 || upper < 0) {
                    return -1;
                }
                return this.addNode(20, density, upper, ft.lowerBound(), ft.cellHeight());
            }
            String simpleName = fn.getClass().getSimpleName();
            if (simpleName.equals("UpscaleFunction")) {
                try {
                    Object inputObj = invokeNoArg(fn, "input");
                    int input = this.emit((DensityFunction) inputObj);
                    if (input < 0) {
                        return -1;
                    }
                    int[] axes = new int[6];
                    String[] names = { "x", "y", "z" };
                    for (int a = 0; a < 3; a++) {
                        Object axis = invokeNoArg(fn, names[a]);
                        Object mode = invokeNoArg(axis, "mode");
                        Object cell = invokeNoArg(axis, "cellSize");
                        axes[a * 2] = ((Enum<?>) mode).ordinal();
                        axes[a * 2 + 1] = ((Number) cell).intValue();
                    }
                    return this.addNode(19, input, axes[0], axes[1], axes[2], axes[3], axes[4], axes[5]);
                } catch (Throwable ignored) {
                    this.unsupported = true;
                    return -1;
                }
            }
            if (simpleName.equals("InterpolatedFunction")) {
                try {
                    int input = this.emit((DensityFunction) invokeNoArg(fn, "input"));
                    if (input < 0) {
                        return -1;
                    }
                    int xz = ((Number) invokeNoArg(fn, "cellSizeXz")).intValue();
                    int y = ((Number) invokeNoArg(fn, "cellSizeY")).intValue();
                    return this.addNode(19, input, 1, xz, 1, y, 1, xz);
                } catch (Throwable ignored) {
                    this.unsupported = true;
                    return -1;
                }
            }
            if (simpleName.equals("DomainWarpFunction")) {
                if (!customDatapackEnabled()) {
                    this.unsupported = true;
                    return -1;
                }
                try {
                    int input = this.emit((DensityFunction) invokeNoArg(fn, "input"));
                    int offsetX = this.emit((DensityFunction) invokeNoArg(fn, "offsetX"));
                    int offsetY = this.emit((DensityFunction) invokeNoArg(fn, "offsetY"));
                    int offsetZ = this.emit((DensityFunction) invokeNoArg(fn, "offsetZ"));
                    if (input < 0 || offsetX < 0 || offsetY < 0 || offsetZ < 0) {
                        return -1;
                    }
                    return this.addNode(21, input, offsetX, offsetY, offsetZ);
                } catch (Throwable ignored) {
                    this.unsupported = true;
                    return -1;
                }
            }
            this.unsupported = true;
            return -1;
        }

        private static Object invokeNoArg(Object target, String name) throws Exception {
            Method method = target.getClass().getMethod(name);
            method.setAccessible(true);
            return method.invoke(target);
        }

        private int resolveGradientCoordValue(Object function, String methodName, WorldgenAnchorContext ctx) {
            try {
                Method method = function.getClass().getMethod(methodName);
                method.setAccessible(true);
                Object value = method.invoke(function);
                if (value instanceof Number n) {
                    return n.intValue();
                }
                if (value == null) {
                    return Integer.MIN_VALUE;
                }
                try {
                    Object coordinate = invokeNoArg(value, "coordinate");
                    if (coordinate instanceof Number n) {
                        return n.intValue();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Object anchor = invokeNoArg(value, "anchor");
                    if (anchor instanceof VerticalAnchor va) {
                        return ctx.resolveY(va);
                    }
                } catch (Throwable ignored) {
                }
            } catch (Throwable ignored) {
            }
            return Integer.MIN_VALUE;
        }

        private int emitSpline(CubicSpline<?> spline) {
            if (spline instanceof CubicSpline.Constant<?> c) {
                int id = this.splines.size();
                this.splines.add(new SplineEntry(c.value()));
                return id;
            }
            if (spline instanceof CubicSpline.Multipoint<?> m) {
                if (!(m.coordinate() instanceof SplineFunction.Coordinate coord)) {
                    this.unsupported = true;
                    return -1;
                }
                int coordNode = this.emit(coord.function());
                if (coordNode < 0) {
                    return -1;
                }
                List<?> vals = m.values();
                int[] children = new int[vals.size()];
                for (int i = 0; i < vals.size(); i++) {
                    children[i] = this.emitSpline((CubicSpline<?>) vals.get(i));
                    if (children[i] < 0) {
                        return -1;
                    }
                }
                int id = this.splines.size();
                this.splines.add(new SplineEntry(coordNode, m.locations(), m.derivatives(), children));
                return id;
            }
            this.unsupported = true;
            return -1;
        }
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

    public static int resolveGradientCoordinate(Object function, String methodName) {
        try {
            Method method = function.getClass().getMethod(methodName);
            method.setAccessible(true);
            Object value = method.invoke(function);
            if (value instanceof Number n) {
                return n.intValue();
            }
            if (value == null) {
                return Integer.MIN_VALUE;
            }
            try {
                Method coordinate = value.getClass().getMethod("coordinate");
                coordinate.setAccessible(true);
                Object resolved = coordinate.invoke(value);
                if (resolved instanceof Number n) {
                    return n.intValue();
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        return Integer.MIN_VALUE;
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

        void emitRule(MaterialRule rule) {
            if (this.unsupported || rule == null) {
                this.unsupported = true;
                return;
            }
            if (rule instanceof MaterialRule.HolderHolder hh) {
                if (hh.holder() == null || !hh.holder().isBound()) {
                    this.unsupported = true;
                    return;
                }
                this.emitRule(hh.holder().value());
                return;
            }
            if (rule instanceof BlockRule br) {
                this.out.block(this.registerBlock(br.resultState()));
                return;
            }
            if (rule instanceof SequenceRule seq) {
                for (MaterialRule child : seq.sequence()) {
                    this.emitRule(child);
                    if (this.unsupported) {
                        return;
                    }
                }
                return;
            }
            if (rule instanceof ConditionRule cr) {
                this.emitCondition(cr.ifTrue());
                if (this.unsupported) {
                    return;
                }
                int patch = this.out.pushJumpIfFalse();
                this.emitRule(cr.thenRun());
                if (this.unsupported) {
                    return;
                }
                this.out.buf.patchU32(patch, this.out.opCount);
                return;
            }
            if (rule instanceof BandlandsRule) {
                this.out.pushOp(SOP_BANDLANDS);
                return;
            }
            if (rule instanceof OreVeinRule ore) {
                int idx = this.out.pushOp(SOP_ORE_VEIN);
                int targetPatch = this.out.buf.size();
                this.out.buf.u32(idx + 1);
                int densityNode = this.emitter.emit(ore.density());
                int richnessNode = this.emitter.emit(ore.richness());
                int gapNode = this.emitter.emit(ore.fillerGap());
                if (densityNode < 0 || richnessNode < 0 || gapNode < 0 || this.emitter.unsupported) {
                    this.unsupported = true;
                    return;
                }
                this.out.buf.u32(densityNode);
                this.out.buf.u32(richnessNode);
                this.out.buf.u32(gapNode);
                this.out.buf.u32(this.registerBlock(ore.oreBlock()));
                this.out.buf.u32(this.registerBlock(ore.rawOreBlock()));
                this.out.buf.u32(this.registerBlock(ore.fillerBlock()));
                this.out.buf.f32(ore.rawOreChance());
                this.out.buf.patchU32(targetPatch, idx + 1);
                return;
            }
            this.unsupported = true;
        }

        void emitCondition(MaterialCondition condition) {
            if (this.unsupported || condition == null) {
                this.unsupported = true;
                return;
            }
            if (condition instanceof MaterialCondition.HolderHolder hh) {
                if (hh.holder() == null || !hh.holder().isBound()) {
                    this.unsupported = true;
                    return;
                }
                this.emitCondition(hh.holder().value());
                return;
            }
            if (condition instanceof YCondition y) {
                this.out.pushOp(SOP_Y);
                this.out.buf.i32(this.anchorCtx.resolveY(y.anchor()));
                this.out.buf.i32(y.surfaceDepthMultiplier());
                this.out.buf.u8(y.addStoneDepth() ? 1 : 0);
                return;
            }
            if (condition instanceof WaterCondition w) {
                this.out.pushOp(SOP_WATER);
                this.out.buf.i32(w.offset());
                this.out.buf.i32(w.surfaceDepthMultiplier());
                this.out.buf.u8(w.addStoneDepth() ? 1 : 0);
                return;
            }
            if (condition instanceof StoneDepthCondition sd) {
                this.out.pushOp(SOP_STONE_DEPTH);
                this.out.buf.i32(sd.offset());
                this.out.buf.u8(sd.addSurfaceDepth() ? 1 : 0);
                this.out.buf.i32(sd.secondaryDepthRange());
                this.out.buf.u8(sd.surfaceType() == CaveSurface.CEILING ? 1 : 0);
                return;
            }
            if (condition instanceof HoleCondition) {
                this.out.pushOp(SOP_HOLE);
                return;
            }
            if (condition instanceof SteepCondition) {
                this.out.pushOp(SOP_STEEP);
                return;
            }
            if (condition instanceof AbovePreliminarySurfaceCondition) {
                this.out.pushOp(SOP_ABOVE_PRELIM);
                return;
            }
            if (condition instanceof NoiseThresholdCondition n) {
                Noise noise = this.emitter.noiseFor(n.noise());
                if (noise == null) {
                    this.unsupported = true;
                    return;
                }
                int stack = this.emitter.serializeStack(noise);
                if (stack < 0) {
                    this.unsupported = true;
                    return;
                }
                this.out.pushOp(SOP_NOISE);
                this.out.buf.u32(stack);
                this.out.buf.f64(n.minThreshold());
                this.out.buf.f64(n.maxThreshold());
                this.out.buf.u8(n.is3d() ? 1 : 0);
                return;
            }
            if (condition instanceof VerticalGradientCondition vg) {
                this.out.pushOp(SOP_VGRAD);
                this.out.buf.i32(this.anchorCtx.resolveY(vg.trueAtAndBelow()));
                this.out.buf.i32(this.anchorCtx.resolveY(vg.falseAtAndAbove()));
                PositionalRandomFactory factory = this.state.getOrCreateRandomFactory(vg.randomName());
                this.emitter.writeFactory(this.out.buf, factory);
                return;
            }
            if (condition instanceof TemperatureCondition) {
                this.out.pushOp(SOP_TEMPERATURE);
                return;
            }
            if (condition instanceof NotCondition not) {
                this.emitCondition(not.target());
                if (this.unsupported) {
                    return;
                }
                this.out.pushOp(SOP_NOT);
                return;
            }
            if (condition instanceof BiomeCondition bc) {
                HolderSet<Biome> set = bc.biomes();
                List<Long> hashes = new ArrayList<>();
                for (Holder<Biome> holder : set) {
                    hashes.add(biomeHash(holder));
                }
                this.out.pushOp(SOP_PUSH_BIOME_SET);
                this.out.buf.u32(hashes.size());
                for (long hash : hashes) {
                    this.out.buf.u64(hash);
                }
                return;
            }
            this.unsupported = true;
        }
    }

    private static int[] generateClayBands(RandomSource random, List<BlockState> palette,
            IdentityHashMap<BlockState, Integer> paletteIndex) {
        BlockState terracotta = Blocks.TERRACOTTA.defaultBlockState();
        BlockState white = Blocks.DYED_TERRACOTTA.white().defaultBlockState();
        BlockState orange = Blocks.DYED_TERRACOTTA.orange().defaultBlockState();
        BlockState yellow = Blocks.DYED_TERRACOTTA.yellow().defaultBlockState();
        BlockState brown = Blocks.DYED_TERRACOTTA.brown().defaultBlockState();
        BlockState red = Blocks.DYED_TERRACOTTA.red().defaultBlockState();
        BlockState lightGray = Blocks.DYED_TERRACOTTA.lightGray().defaultBlockState();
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

    private static byte[] encodePlan(WorldgenBindings bindings, RandomState state,
            NoiseGeneratorSettings settings, int minY, int height, List<BlockState> outPalette) {
        long seed = state.seed();
        boolean legacy = settings.useLegacyRandomSource();
        PositionalRandomFactory randomFactory = ((RandomStateAccessor) (Object) state).fcr$random();
        WorldgenAnchorContext anchorCtx = WorldgenAnchorContext.create(minY, height, settings.seaLevel());
        Emitter emitter = new Emitter(state, settings, seed, anchorCtx);
        NoiseRouter router = settings.noiseRouter();
        int finalRoot = emitter.emit(router.finalDensity());
        int chunkSurfaceRoot = emitter.emit(router.chunkSurfaceLevel());
        Optional<Aquifer.Config> aquifersOpt = aquifersEnabled() ? settings.aquifers() : Optional.empty();
        int[] aquiferRoots = null;
        int prelimRoot = 0;
        if (aquifersOpt.isPresent()) {
            Aquifer.Config cfg = aquifersOpt.get();
            aquiferRoots = new int[6];
            aquiferRoots[0] = emitter.emit(cfg.barrierNoise());
            aquiferRoots[1] = emitter.emit(cfg.fluidLevelFloodednessNoise());
            aquiferRoots[2] = emitter.emit(cfg.fluidLevelSpreadNoise());
            aquiferRoots[3] = emitter.emit(cfg.lavaNoise());
            aquiferRoots[4] = emitter.emit(cfg.exclusion());
            aquiferRoots[5] = emitter.emit(cfg.surfaceLevel());
            prelimRoot = aquiferRoots[5];
        }
        if (finalRoot < 0 || chunkSurfaceRoot < 0 || (aquiferRoots != null && prelimRoot < 0)) {
            System.out.println("[FCR] full terrain encode unsupported at density: " + emitter.unsupportedDetail);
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
        int defaultId = registerPalette(palette, paletteIndex, Blocks.STONE.defaultBlockState());

        SurfaceBuilder surf = new SurfaceBuilder();
        MaterialCompiler mat = new MaterialCompiler(emitter, surf, state, anchorCtx, palette, paletteIndex);
        Holder<MaterialRule> ruleHolder = settings.materialRule();
        if (ruleHolder != null && ruleHolder.isBound()) {
            mat.emitRule(ruleHolder.value());
        } else {
            mat.unsupported = true;
        }
        if (mat.unsupported || emitter.unsupported) {
            System.out.println("[FCR] full terrain encode unsupported at material: " + emitter.unsupportedDetail);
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
            System.out.println("[FCR] full terrain encode unsupported at surfaceStacks: " + emitter.unsupportedDetail);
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
        PositionalRandomFactory aquiferFactory = state.getOrCreateRandomFactory(Identifier.withDefaultNamespace("aquifer"));
        PositionalRandomFactory oreFactory = state.getOrCreateRandomFactory(Identifier.withDefaultNamespace("ore"));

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
        buf.u32(chunkSurfaceRoot);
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
            if (st.is(BlockTags.UNCARVABLE)) {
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
            return null;
        }
        outPalette.clear();
        outPalette.addAll(palette);
        return buf.toArray();
    }

    static void writeDensityTables(ByteBuf buf, Emitter emitter) {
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
        long generation = dev.fcr.compatibility.nativebridge.NativeEngine.engineGeneration();
        PlanKey key = new PlanKey(settings, state.seed(), minY, height, settings.useLegacyRandomSource(), aquifersEnabled(), customDatapackEnabled());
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
            System.out.println("[FCR] full terrain plan compile threw: " + t);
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
            System.out.println("[FCR] full terrain plan native decode failed (handle=0, bytes=" + bytes.length + ")");
            synchronized (CACHE_LOCK) {
                if (cachedEngineGeneration == generation) {
                    FAILED_PLAN_KEYS.add(key);
                }
            }
            return null;
        }
        System.out.println("[FCR] full terrain plan compiled: bytes=" + bytes.length + " palette=" + palette.size());
        NativePlan plan = new NativePlan(bindings, handle, palette.toArray(new BlockState[0]), minY, height);
        synchronized (CACHE_LOCK) {
            long currentGeneration = dev.fcr.compatibility.nativebridge.NativeEngine.engineGeneration();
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

    public static boolean buildChunk(NativePlan plan, WorldgenBindings bindings, ChunkAccess chunk,
            CarvingMask carvingMask) {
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
            for (int ly = 0; ly < 16; ly++) {
                int yBase = base + (ly << 8);
                int by = ly >> 2;
                for (int lz = 0; lz < 16; lz++) {
                    int zBase = yBase + (lz << 4);
                    int bz = lz >> 2;
                    for (int lx = 0; lx < 16; lx++) {
                        Holder<Biome> holder = section.getBiomes().get(lx >> 2, by, bz);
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
                        scratch.biomeIds[zBase + lx] = sid;
                    }
                }
            }
        }
        int biomePaletteLen = scratch.biomeLookup.size();
        long[] carveWords = null;
        int carveWordsPerCol = 0;
        if (carvingMask != null && !carvingMask.isEmpty()) {
            carveWordsPerCol = (height + 63) / 64;
            int need = 256 * carveWordsPerCol;
            if (scratch.carveWords.length < need) {
                scratch.carveWords = new long[need];
            } else {
                java.util.Arrays.fill(scratch.carveWords, 0, need, 0L);
            }
            carveWords = scratch.carveWords;
            BitSet bits = (BitSet) getField(carvingMask, "mask");
            int maskMinY = carvingMask.minY();
            int maskMaxY = carvingMask.maxY();
            int maskHeight = maskMaxY - maskMinY + 1;
            if (maskHeight > 0) {
                int bit = bits.nextSetBit(0);
                while (bit >= 0) {
                    int colIndex = bit / maskHeight;
                    int y = maskMinY + (bit % maskHeight);
                    int lx = colIndex >> 4;
                    int lz = colIndex & 15;
                    int iy = y - minY;
                    if (iy >= 0 && iy < height) {
                        int col = lx + lz * 16;
                        carveWords[col * carveWordsPerCol + (iy >> 6)] |= 1L << (iy & 63);
                    }
                    bit = bits.nextSetBit(bit + 1);
                }
            }
        }
        int rc = bindings.buildChunkV2(
                plan.handle,
                chunk.getPos().getMinBlockX(),
                chunk.getPos().getMinBlockZ(),
                sections,
                carveWords,
                carveWordsPerCol,
                scratch.biomeIds,
                scratch.biomeHashes,
                scratch.biomeTemps,
                scratch.biomeMods,
                scratch.outBlocks,
                scratch.outPost);
        if (rc != WorldgenBindings.WG_OK) {
            return false;
        }
        if (!GenerationPlan.applyTerrainOutput(chunk, plan.palette, scratch.outBlocks, scratch.outPost, sections)) {
            return false;
        }
        return true;
    }
}
//?} else {
//?}
