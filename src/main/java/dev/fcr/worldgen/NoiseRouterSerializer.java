package dev.fcr.worldgen;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class NoiseRouterSerializer {
    public static final int NOISE_LAYER_STRIDE_DOUBLES = 5;
    public static final int NODE_STRIDE_FLOATS = 8;
    public static final int SURFACE_OP_STRIDE_INTS = 3;
    public static final int BLOCK_FLAG_STRIDE_BYTES = 6;

    public static final int OP_CONSTANT = 0;
    public static final int OP_Y_GRADIENT = 1;
    public static final int OP_UNARY = 2;
    public static final int OP_BINARY = 3;
    public static final int OP_CLAMP = 4;
    public static final int OP_LERP = 5;
    public static final int OP_DISTANCE_TO_POINT = 6;
    public static final int OP_NOISE = 7;
    public static final int OP_SHIFT_NOISE = 8;
    public static final int OP_RANGE_CHOICE = 9;
    public static final int OP_POW = 10;
    public static final int OP_ROUND = 11;
    public static final int OP_SLICE = 12;
    public static final int OP_BLEND_DENSITY = 13;
    public static final int OP_END_ISLAND = 14;
    public static final int OP_NOISE_TRANSPOSED = 15;

    public static final int SOP_BLOCK = 0;
    public static final int SOP_JUMP_IF_BIOME_NOT = 1;
    public static final int SOP_JUMP_IF_Y_BELOW = 2;
    public static final int SOP_JUMP_IF_Y_ABOVE = 3;
    public static final int SOP_JUMP_IF_DEPTH_ABOVE = 4;
    public static final int SOP_JUMP_IF_BELOW_FLUID = 5;
    public static final int SOP_JUMP_IF_STEEP_BELOW = 6;
    public static final int SOP_JUMP = 7;
    public static final int SOP_RETURN_NONE = 8;

    public record SerializedTerrainPlan(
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
            int defaultBlockId) {
    }

    public static final class Builder {
        private final List<Integer> stackLayerCounts = new ArrayList<>();
        private final List<Double> layers = new ArrayList<>();
        private final List<Float> nodes = new ArrayList<>();
        private final List<Integer> surfaceOps = new ArrayList<>();
        private final List<Byte> blockFlags = new ArrayList<>();
        private boolean supported = true;

        public int addNoiseStack(long[] seedLo, long[] seedHi, double[] frequencies, double[] amplitudes, double[] offsetScales) {
            int n = frequencies.length;
            if (seedLo.length != n || seedHi.length != n || amplitudes.length != n || offsetScales.length != n) {
                this.supported = false;
                return -1;
            }
            int idx = this.stackLayerCounts.size();
            this.stackLayerCounts.add(n);
            for (int i = 0; i < n; i++) {
                this.layers.add(Double.longBitsToDouble(seedLo[i]));
                this.layers.add(Double.longBitsToDouble(seedHi[i]));
                this.layers.add(frequencies[i]);
                this.layers.add(amplitudes[i]);
                this.layers.add(offsetScales[i]);
            }
            return idx;
        }

        public int addNode(int op, float a, float b, float c, float d, float e, float f, float g) {
            int idx = this.nodes.size() / NODE_STRIDE_FLOATS;
            this.nodes.add((float) op);
            this.nodes.add(a);
            this.nodes.add(b);
            this.nodes.add(c);
            this.nodes.add(d);
            this.nodes.add(e);
            this.nodes.add(f);
            this.nodes.add(g);
            return idx;
        }

        public int addConstant(float value) {
            return addNode(OP_CONSTANT, value, 0, 0, 0, 0, 0, 0);
        }

        public int addYGradient(int fromY, int toY, float fromValue, float toValue) {
            return addNode(OP_Y_GRADIENT, fromY, toY, fromValue, toValue, 0, 0, 0);
        }

        public int addNoiseNode(int stackIndex, float xzScale, float yScale, float amplitude) {
            if (stackIndex < 0) {
                this.supported = false;
                return -1;
            }
            return addNode(OP_NOISE, stackIndex, xzScale, yScale, amplitude, 0, 0, 0);
        }

        public void addSurfaceOp(int opcode, int arg1, int arg2) {
            this.surfaceOps.add(opcode);
            this.surfaceOps.add(arg1);
            this.surfaceOps.add(arg2);
        }

        public void addBlockFlag(boolean isAir, boolean isFluid, boolean isTickingBlock, boolean isTickingFluid, boolean blocksMotion, boolean isLeaf) {
            this.blockFlags.add((byte) (isAir ? 1 : 0));
            this.blockFlags.add((byte) (isFluid ? 1 : 0));
            this.blockFlags.add((byte) (isTickingBlock ? 1 : 0));
            this.blockFlags.add((byte) (isTickingFluid ? 1 : 0));
            this.blockFlags.add((byte) (blocksMotion ? 1 : 0));
            this.blockFlags.add((byte) (isLeaf ? 1 : 0));
        }

        public void markUnsupported() {
            this.supported = false;
        }

        public Optional<SerializedTerrainPlan> build(
                int finalDensityRoot,
                int seaLevel,
                int lavaLevel,
                int waterStateId,
                int lavaStateId,
                boolean fluidsEnabled,
                int defaultBlockId) {
            int nodeCount = this.nodes.size() / NODE_STRIDE_FLOATS;
            if (!this.supported || nodeCount == 0 || finalDensityRoot < 0 || finalDensityRoot >= nodeCount) {
                return Optional.empty();
            }
            int[] sc = new int[this.stackLayerCounts.size()];
            for (int i = 0; i < sc.length; i++) sc[i] = this.stackLayerCounts.get(i);
            double[] lf = new double[this.layers.size()];
            for (int i = 0; i < lf.length; i++) lf[i] = this.layers.get(i);
            float[] nf = new float[this.nodes.size()];
            for (int i = 0; i < nf.length; i++) nf[i] = this.nodes.get(i);
            int[] so = new int[this.surfaceOps.size()];
            for (int i = 0; i < so.length; i++) so[i] = this.surfaceOps.get(i);
            byte[] bf = new byte[this.blockFlags.size()];
            for (int i = 0; i < bf.length; i++) bf[i] = this.blockFlags.get(i);
            return Optional.of(new SerializedTerrainPlan(
                    sc,
                    lf,
                    nf,
                    nodeCount,
                    finalDensityRoot,
                    so,
                    so.length / SURFACE_OP_STRIDE_INTS,
                    bf,
                    bf.length / BLOCK_FLAG_STRIDE_BYTES,
                    seaLevel,
                    lavaLevel,
                    waterStateId,
                    lavaStateId,
                    fluidsEnabled,
                    defaultBlockId));
        }
    }

    private NoiseRouterSerializer() {
    }
}
