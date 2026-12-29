package dev.fcr.worldgen;

//? if >=26.4 {
import dev.fcr.compatibility.nativebridge.NativeEngine;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.densityfunction.TilingMode;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DistanceMetric;
import net.minecraft.world.level.levelgen.densityfunction.generator.ConstantFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.DistanceToPointFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.EndIslandFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.GradientFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.NoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.generator.ShiftNoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BlendDensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.ClampFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.DomainWarpFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.FindTopSurfaceFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.IntervalSelectFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.PowFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.RangeChoiceFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.SplineFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.UnaryFunction;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;
import net.minecraft.world.level.levelgen.material.condition.SteepCondition;
import net.minecraft.world.level.levelgen.material.condition.StoneDepthCondition;
import net.minecraft.world.level.levelgen.material.condition.WaterCondition;
import net.minecraft.world.level.levelgen.material.condition.YCondition;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;
import net.minecraft.world.level.levelgen.placement.CaveSurface;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

public final class RegistryPlanCompiler {
    private static final int AIR_ID = 0;
    private static final int DEFAULT_SOLID_ID = 1;
    private static final int WATER_ID = 2;
    private static final int LAVA_ID = 3;

    private static final ThreadLocal<TerrainScratch> TERRAIN_SCRATCH = ThreadLocal.withInitial(TerrainScratch::new);

    private static final class TerrainScratch {
        int[] outBlocks = new int[0];
        short[] outCounters = new short[0];
        final int[] outHeightmaps = new int[1024];

        void ensure(int sectionsCount) {
            int blocksLen = sectionsCount * 4096;
            if (this.outBlocks.length != blocksLen) {
                this.outBlocks = new int[blocksLen];
            }
            int countersLen = sectionsCount * 4;
            if (this.outCounters.length != countersLen) {
                this.outCounters = new short[countersLen];
            }
        }
    }

    private RegistryPlanCompiler() {
    }

    public record CompiledPlan(
            NoiseRouterSerializer.SerializedTerrainPlan plan,
            BlockState[] palette) {
    }

    public static Optional<NoiseRouterSerializer.SerializedTerrainPlan> compile(
            NoiseGeneratorSettings settings,
            long worldSeed,
            boolean blenderEmpty) {
        return compileWithPalette(settings, worldSeed, blenderEmpty, settings == null ? 0 : settings.noiseSettings().minY(), settings == null ? 256 : settings.noiseSettings().height())
                .map(CompiledPlan::plan);
    }

    public static Optional<NoiseRouterSerializer.SerializedTerrainPlan> compile(NoiseGeneratorSettings settings) {
        return compile(settings, 0L, true);
    }

    public static Optional<CompiledPlan> compileWithPalette(
            NoiseGeneratorSettings settings,
            long worldSeed,
            boolean blenderEmpty,
            int minY,
            int height) {
        if (settings == null || height <= 0) {
            return Optional.empty();
        }
        NoiseRouterSerializer.Builder builder = new NoiseRouterSerializer.Builder();
        int root = emitDensity(settings.noiseRouter().finalDensity(), builder, worldSeed, blenderEmpty);
        if (root < 0) {
            return Optional.empty();
        }
        List<BlockState> paletteList = new ArrayList<>();
        Map<BlockState, Integer> paletteIndex = new IdentityHashMap<>();
        registerBlock(Blocks.AIR.defaultBlockState(), paletteList, paletteIndex);
        registerBlock(Blocks.STONE.defaultBlockState(), paletteList, paletteIndex);
        registerBlock(settings.defaultFluid(), paletteList, paletteIndex);
        registerBlock(Blocks.LAVA.defaultBlockState(), paletteList, paletteIndex);

        List<int[]> surfaceOps = new ArrayList<>();
        VerticalAnchor.Context anchorCtx = new VerticalAnchor.Context(minY, height, settings.seaLevel());
        Holder<MaterialRule> ruleHolder = settings.materialRule();
        if (ruleHolder != null && ruleHolder.isBound()) {
            if (!emitMaterialRule(ruleHolder.value(), builder, anchorCtx, paletteList, paletteIndex, surfaceOps)) {
                return Optional.empty();
            }
            surfaceOps.add(new int[]{NoiseRouterSerializer.SOP_RETURN_NONE, 0, 0});
        } else {
            surfaceOps.add(new int[]{NoiseRouterSerializer.SOP_BLOCK, DEFAULT_SOLID_ID, 0});
        }

        for (BlockState state : paletteList) {
            boolean isAir = state.isAir();
            boolean isFluid = !state.getFluidState().isEmpty();
            boolean isTickingBlock = state.isRandomlyTicking();
            boolean isTickingFluid = isFluid;
            boolean blocksMotion = state.is(BlockTags.BLOCKS_MOTION_IN_HEIGHTMAP);
            boolean isLeaf = state.is(BlockTags.LEAVES);
            builder.addBlockFlag(isAir, isFluid, isTickingBlock, isTickingFluid, blocksMotion, isLeaf);
        }
        for (int[] op : surfaceOps) {
            builder.addSurfaceOp(op[0], op[1], op[2]);
        }

        Optional<NoiseRouterSerializer.SerializedTerrainPlan> built = builder.build(
                root,
                settings.seaLevel(),
                -54,
                WATER_ID,
                LAVA_ID,
                true,
                DEFAULT_SOLID_ID);
        if (built.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new CompiledPlan(built.get(), paletteList.toArray(new BlockState[0])));
    }

    private static int registerBlock(
            BlockState state,
            List<BlockState> paletteList,
            Map<BlockState, Integer> paletteIndex) {
        Integer existing = paletteIndex.get(state);
        if (existing != null) {
            return existing;
        }
        int id = paletteList.size();
        paletteList.add(state);
        paletteIndex.put(state, id);
        return id;
    }

    private static boolean emitMaterialRule(
            MaterialRule rule,
            NoiseRouterSerializer.Builder builder,
            VerticalAnchor.Context anchorCtx,
            List<BlockState> paletteList,
            Map<BlockState, Integer> paletteIndex,
            List<int[]> outOps) {
        if (rule instanceof MaterialRule.HolderHolder hh) {
            return hh.holder() != null
                    && hh.holder().isBound()
                    && emitMaterialRule(hh.holder().value(), builder, anchorCtx, paletteList, paletteIndex, outOps);
        }
        if (rule instanceof BlockRule br) {
            int stateId = registerBlock(br.resultState(), paletteList, paletteIndex);
            outOps.add(new int[]{NoiseRouterSerializer.SOP_BLOCK, stateId, 0});
            return true;
        }
        if (rule instanceof SequenceRule seq) {
            for (MaterialRule child : seq.sequence()) {
                if (!emitMaterialRule(child, builder, anchorCtx, paletteList, paletteIndex, outOps)) {
                    return false;
                }
            }
            return true;
        }
        if (rule instanceof ConditionRule cr) {
            int jumpIdx = emitConditionGuard(cr.ifTrue(), builder, anchorCtx, outOps);
            if (jumpIdx < 0) {
                return false;
            }
            if (!emitMaterialRule(cr.thenRun(), builder, anchorCtx, paletteList, paletteIndex, outOps)) {
                return false;
            }
            int skipTarget = outOps.size();
            int[] guard = outOps.get(jumpIdx);
            if (guard[0] == NoiseRouterSerializer.SOP_JUMP_IF_BELOW_FLUID) {
                guard[1] = skipTarget;
            } else {
                guard[2] = skipTarget;
            }
            return true;
        }
        builder.markUnsupported();
        return false;
    }

    private static int emitConditionGuard(
            MaterialCondition condition,
            NoiseRouterSerializer.Builder builder,
            VerticalAnchor.Context anchorCtx,
            List<int[]> outOps) {
        if (condition instanceof YCondition y
                && y.surfaceDepthMultiplier() == 0
                && !y.addStoneDepth()) {
            int targetY = y.anchor().resolveY(anchorCtx);
            int idx = outOps.size();
            outOps.add(new int[]{NoiseRouterSerializer.SOP_JUMP_IF_Y_BELOW, targetY, 0});
            return idx;
        }
        if (condition instanceof StoneDepthCondition sd
                && sd.surfaceType() == CaveSurface.FLOOR
                && !sd.addSurfaceDepth()
                && sd.secondaryDepthRange() == 0) {
            int idx = outOps.size();
            outOps.add(new int[]{NoiseRouterSerializer.SOP_JUMP_IF_DEPTH_ABOVE, 1 + sd.offset(), 0});
            return idx;
        }
        if (condition instanceof WaterCondition w
                && w.offset() == 0
                && w.surfaceDepthMultiplier() == 0
                && !w.addStoneDepth()) {
            int idx = outOps.size();
            outOps.add(new int[]{NoiseRouterSerializer.SOP_JUMP_IF_BELOW_FLUID, 0, 0});
            return idx;
        }
        if (condition instanceof SteepCondition) {
            int idx = outOps.size();
            outOps.add(new int[]{NoiseRouterSerializer.SOP_JUMP_IF_STEEP_BELOW, 16, 0});
            return idx;
        }
        builder.markUnsupported();
        return -1;
    }

    private static int emitDensity(
            DensityFunction fn,
            NoiseRouterSerializer.Builder builder,
            long worldSeed,
            boolean blenderEmpty) {
        if (fn instanceof ConstantFunction c) {
            return builder.addConstant(c.value());
        }
        if (fn instanceof BlendDensityFunction bd && blenderEmpty) {
            return emitDensity(bd.input(), builder, worldSeed, true);
        }
        if (fn instanceof ClampFunction cl) {
            int input = emitDensity(cl.input(), builder, worldSeed, blenderEmpty);
            if (input < 0) {
                return -1;
            }
            return builder.addNode(NoiseRouterSerializer.OP_CLAMP, input, cl.min(), cl.max(), 0, 0, 0, 0);
        }
        if (fn instanceof PowFunction p && p.exponent() instanceof ConstantFunction exp) {
            int base = emitDensity(p.base(), builder, worldSeed, blenderEmpty);
            if (base < 0) {
                return -1;
            }
            return builder.addNode(NoiseRouterSerializer.OP_POW, base, exp.value(), 0, 0, 0, 0, 0);
        }
        if (fn instanceof DistanceToPointFunction d && d.metric() == DistanceMetric.EUCLIDEAN) {
            return builder.addNode(
                    NoiseRouterSerializer.OP_DISTANCE_TO_POINT,
                    d.point().getX(),
                    d.point().getY(),
                    d.point().getZ(),
                    0,
                    0,
                    0,
                    0);
        }
        if (fn instanceof EndIslandFunction) {
            float lo = Float.intBitsToFloat((int) worldSeed);
            float hi = Float.intBitsToFloat((int) (worldSeed >>> 32));
            return builder.addNode(NoiseRouterSerializer.OP_END_ISLAND, lo, hi, 0, 0, 0, 0, 0);
        }
        if (fn instanceof UnaryFunction u) {
            int opCode = switch (u.type()) {
                case ABS -> 0;
                case SQUARE -> 1;
                case CUBE -> 2;
                case HALF_NEGATIVE -> 3;
                case QUARTER_NEGATIVE -> 4;
                case SQUEEZE -> 5;
                case RECIPROCAL -> 6;
                default -> -1;
            };
            if (opCode < 0) {
                builder.markUnsupported();
                return -1;
            }
            int input = emitDensity(u.input(), builder, worldSeed, blenderEmpty);
            if (input < 0) {
                return -1;
            }
            return builder.addNode(NoiseRouterSerializer.OP_UNARY, opCode, input, 0, 0, 0, 0, 0);
        }
        if (fn instanceof BinaryFunction b) {
            int opCode = switch (b.type()) {
                case ADD -> 0;
                case MUL -> 1;
                case MIN -> 2;
                case MAX -> 3;
                default -> -1;
            };
            if (opCode < 0) {
                builder.markUnsupported();
                return -1;
            }
            int left = emitDensity(b.left(), builder, worldSeed, blenderEmpty);
            int right = emitDensity(b.right(), builder, worldSeed, blenderEmpty);
            if (left < 0 || right < 0) {
                return -1;
            }
            return builder.addNode(NoiseRouterSerializer.OP_BINARY, opCode, left, right, 0, 0, 0, 0);
        }
        if (fn instanceof RangeChoiceFunction r) {
            int input = emitDensity(r.input(), builder, worldSeed, blenderEmpty);
            int inRange = emitDensity(r.whenInRange(), builder, worldSeed, blenderEmpty);
            int outRange = emitDensity(r.whenOutOfRange(), builder, worldSeed, blenderEmpty);
            if (input < 0 || inRange < 0 || outRange < 0) {
                return -1;
            }
            return builder.addNode(
                    NoiseRouterSerializer.OP_RANGE_CHOICE,
                    input,
                    r.minInclusive(),
                    r.maxExclusive(),
                    inRange,
                    outRange,
                    0,
                    0);
        }
        if (fn instanceof IntervalSelectFunction is) {
            int input = emitDensity(is.input(), builder, worldSeed, blenderEmpty);
            if (input < 0) {
                return -1;
            }
            int count = is.functions().size();
            int[] branches = new int[count];
            for (int i = 0; i < count; i++) {
                branches[i] = emitDensity(is.functions().get(i), builder, worldSeed, blenderEmpty);
                if (branches[i] < 0) {
                    return -1;
                }
            }
            int current = branches[count - 1];
            for (int i = count - 2; i >= 0; i--) {
                float maxEx = is.thresholds().getFloat(i);
                float minIn = i == 0 ? Float.NEGATIVE_INFINITY : is.thresholds().getFloat(i - 1);
                current = builder.addNode(
                        NoiseRouterSerializer.OP_RANGE_CHOICE,
                        input,
                        minIn,
                        maxEx,
                        branches[i],
                        current,
                        0,
                        0);
            }
            return current;
        }
        if (fn instanceof GradientFunction g
                && g.axis() == Direction.Axis.Y
                && g.tiling() == TilingMode.CLAMP_TO_EDGE
                && g.fromCoordinate() instanceof GradientFunction.Coordinate.Absolute fromAbs
                && g.toCoordinate() instanceof GradientFunction.Coordinate.Absolute toAbs) {
            return builder.addYGradient(fromAbs.coordinate(), toAbs.coordinate(), g.fromValue(), g.toValue());
        }
        if (fn instanceof NoiseFunction
                || fn instanceof ShiftNoiseFunction
                || fn instanceof SplineFunction
                || fn instanceof DomainWarpFunction
                || fn instanceof FindTopSurfaceFunction) {
            builder.markUnsupported();
            return -1;
        }
        builder.markUnsupported();
        return -1;
    }

    public static CompletableFuture<ChunkAccess> tryBuildTerrain(
            Holder<NoiseGeneratorSettings> settingsHolder,
            ChunkAccess chunk,
            long worldSeed,
            boolean blenderEmpty) {
        if (!blenderEmpty || settingsHolder == null || chunk == null) {
            return null;
        }
        WorldgenBindings bindings = NativeEngine.worldgen();
        if (bindings == null || !bindings.supportsTerrainPlan()) {
            return null;
        }
        NoiseGeneratorSettings settings = settingsHolder.value();
        NoiseSettings noiseSettings = settings.noiseSettings().clampToHeightAccessor(chunk.getHeightAccessorForGeneration());
        int sectionsCount = noiseSettings.height() / 16;
        if (sectionsCount <= 0) {
            return null;
        }
        Optional<CompiledPlan> compiled = compileWithPalette(
                settings, worldSeed, true, noiseSettings.minY(), noiseSettings.height());
        if (compiled.isEmpty()) {
            return null;
        }
        NoiseRouterSerializer.SerializedTerrainPlan plan = compiled.get().plan();
        BlockState[] palette = compiled.get().palette();
        TerrainScratch scratch = TERRAIN_SCRATCH.get();
        scratch.ensure(sectionsCount);
        int[] outBlocks = scratch.outBlocks;
        short[] outCounters = scratch.outCounters;
        int[] outHeightmaps = scratch.outHeightmaps;
        int rc = bindings.buildTerrainPlan(
                plan.stackLayerCounts(),
                plan.layersF64(),
                plan.programNodesF32(),
                plan.nodeCount(),
                plan.finalDensityRoot(),
                plan.surfaceOpsI32(),
                plan.surfaceOpCount(),
                plan.blockFlagsU8(),
                plan.blockFlagCount(),
                plan.seaLevel(),
                plan.lavaLevel(),
                plan.waterStateId(),
                plan.lavaStateId(),
                plan.fluidsEnabled(),
                plan.defaultBlockId(),
                sectionsCount,
                chunk.getPos().getMinBlockX(),
                noiseSettings.minY(),
                chunk.getPos().getMinBlockZ(),
                outBlocks,
                outCounters,
                outHeightmaps);
        if (rc != WorldgenBindings.WG_OK) {
            return null;
        }
        if (!GenerationPlan.applyTerrainOutput(chunk, palette, outBlocks, sectionsCount)) {
            return null;
        }
        return CompletableFuture.completedFuture(chunk);
    }

    public static CompletableFuture<ChunkAccess> tryBuildTerrain(
            Holder<NoiseGeneratorSettings> settingsHolder,
            ChunkAccess chunk,
            boolean blenderEmpty) {
        return tryBuildTerrain(settingsHolder, chunk, 0L, blenderEmpty);
    }
}
//?} else {
//?}
