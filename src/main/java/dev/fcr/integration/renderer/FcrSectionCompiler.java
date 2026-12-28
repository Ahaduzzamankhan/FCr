package dev.fcr.integration.renderer;

import dev.fcr.compatibility.nativebridge.NativeEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * Minecraft-side data extraction for the Rust section mesher. This class only reads Minecraft
 * state, light, tint and baked model templates into primitive native buffers. Face culling, AO,
 * smooth lighting, vertex/index packing, baked-quad deduplication and visibility resolution are
 * done by the Rust mesher. No mesh bytes are generated in Java.
 */
public final class FcrSectionCompiler {
    private static final int CELLS = 4096;
    private static final int SIDE = 18;
    private static final int SIDE_CELLS = SIDE * SIDE * SIDE;
    private static final int MODEL_META_STRIDE = 5;
    private static final Object REGISTRY_LOCK = new Object();
    private static final Map<BlockState, Integer> STATE_MODELS = new ConcurrentHashMap<>();
    private static final Map<Fluid, Integer> FLUID_MODELS = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT_MODEL = new AtomicInteger(1);
    private static final AtomicInteger NEXT_FLUID = new AtomicInteger(1);
    private static volatile Object lastModelSet;
    private static volatile Object lastFluidSet;

    private FcrSectionCompiler() {
    }

    /** Clears cached model/fluid template ids (needed after resource reloads or world changes). */
    public static void resetCaches() {
        synchronized (REGISTRY_LOCK) {
            STATE_MODELS.clear();
            FLUID_MODELS.clear();
            lastModelSet = null;
            lastFluidSet = null;
        }
    }

    /**
     * Compiles a section through the native mesher. Returns null when cancelled, when the native
     * renderer is unavailable, or when compilation failed. Called from vanilla compile workers.
     */
    public static FcrSectionMesh compile(SectionPos pos, RenderSectionRegion region, BooleanSupplier cancelled) {
        if (!NativeEngine.supportsRenderer() || cancelled.getAsBoolean()) {
            return null;
        }
        Minecraft minecraft = Minecraft.getInstance();
        BlockStateModelSet modelSet = minecraft.getModelManager().getBlockStateModelSet();
        FluidStateModelSet fluidSet = minecraft.getModelManager().getFluidStateModelSet();
        if (modelSet != lastModelSet || fluidSet != lastFluidSet) {
            synchronized (REGISTRY_LOCK) {
                if (modelSet != lastModelSet || fluidSet != lastFluidSet) {
                    // Resource reload replaced the baked model sets: drop stale template ids.
                    STATE_MODELS.clear();
                    FLUID_MODELS.clear();
                    lastModelSet = modelSet;
                    lastFluidSet = fluidSet;
                }
            }
        }
        BlockColors blockColors = minecraft.getBlockColors();

        int[] modelIds = new int[CELLS];
        int[] fluidIds = new int[CELLS];
        int[] fluidColors = new int[CELLS];
        byte[] heights = new byte[CELLS];
        int[] tints = new int[CELLS * 3];
        byte[] solid = new byte[SIDE_CELLS];
        short[] light = new short[SIDE_CELLS];
        List<BlockEntity> blockEntities = new ArrayList<>();

        int originX = pos.minBlockX();
        int originY = pos.minBlockY();
        int originZ = pos.minBlockZ();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        // 18^3 border-inclusive solidity and light field for Rust face culling, AO and lighting.
        for (int dy = -1; dy <= 16; dy++) {
            for (int dz = -1; dz <= 16; dz++) {
                for (int dx = -1; dx <= 16; dx++) {
                    cursor.set(originX + dx, originY + dy, originZ + dz);
                    BlockState state = region.getBlockState(cursor);
                    int idx = sideIndex(dx, dy, dz);
                    solid[idx] = (byte) (state.isSolidRender() ? 1 : 0);
                    int sky = region.getBrightness(LightLayer.SKY, cursor) & 0xF;
                    int block = region.getBrightness(LightLayer.BLOCK, cursor) & 0xF;
                    light[idx] = (short) (sky | (block << 8));
                }
            }
        }
        if (cancelled.getAsBoolean()) {
            return null;
        }

        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int cell = cellIndex(x, y, z);
                    cursor.set(originX + x, originY + y, originZ + z);
                    BlockState state = region.getBlockState(cursor);

                    if (!state.isAir() && state.getRenderShape() == RenderShape.MODEL) {
                        modelIds[cell] = modelId(modelSet, state);
                    }

                    FluidState fluid = region.getFluidState(cursor);
                    if (!fluid.isEmpty()) {
                        int fid = fluidModelId(fluidSet, fluid);
                        if (fid != 0) {
                            fluidIds[cell] = fid;
                            float ownHeight = fluid.getOwnHeight();
                            heights[cell] = (byte) Math.max(1, Math.min(16, Math.round(ownHeight * 16.0f)));
                            fluidColors[cell] = fluidTint(fluidSet, fluid, region, cursor);
                        }
                    }

                    // Tint lookup is per-cell work with three source resolutions; cells without
                    // any geometry emit no faces, so skip it for air/empty cells entirely.
                    if (modelIds[cell] != 0 || fluidIds[cell] != 0) {
                        int base = cell * 3;
                        tints[base] = tintColor(blockColors, state, 0, region, cursor);
                        tints[base + 1] = tintColor(blockColors, state, 1, region, cursor);
                        tints[base + 2] = tintColor(blockColors, state, 2, region, cursor);
                    }

                    if (state.hasBlockEntity()) {
                        BlockEntity blockEntity = region.getBlockEntity(cursor);
                        if (blockEntity != null) {
                            blockEntities.add(blockEntity);
                        }
                    }
                }
            }
        }
        if (cancelled.getAsBoolean()) {
            return null;
        }

        long handle;
        try {
            handle = NativeEngine.compileSection(originX >> 4, originY >> 4, originZ >> 4,
                    modelIds, fluidIds, fluidColors, heights, solid, light, tints);
        } catch (Throwable error) {
            System.err.println("[FCR] native section compile failed: " + error);
            return null;
        }
        if (handle == 0L) {
            return null;
        }
        if (cancelled.getAsBoolean()) {
            NativeEngine.meshDestroy(handle);
            return null;
        }
        int[] quadCounts = new int[3];
        for (int layer = 0; layer < 3; layer++) {
            quadCounts[layer] = NativeEngine.meshQuadCount(handle, layer);
        }
        long visibility = NativeEngine.meshVisibility(handle);
        return new FcrSectionMesh(handle, visibility, quadCounts, originX >> 4, originY >> 4, originZ >> 4, blockEntities);
    }

    private static int sideIndex(int x, int y, int z) {
        return (y + 1) * 324 + (z + 1) * 18 + (x + 1);
    }

    private static int cellIndex(int x, int y, int z) {
        return y * 256 + z * 16 + x;
    }

    private static int modelId(BlockStateModelSet modelSet, BlockState state) {
        Integer existing = STATE_MODELS.get(state);
        if (existing != null) {
            return existing;
        }
        synchronized (REGISTRY_LOCK) {
            existing = STATE_MODELS.get(state);
            if (existing != null) {
                return existing;
            }
            int id = NEXT_MODEL.getAndIncrement();
            if (id <= 0) {
                return 0;
            }
            int registered = registerModel(modelSet, state, id);
            if (registered <= 0) {
                return 0;
            }
            STATE_MODELS.put(state, id);
            return id;
        }
    }

    private static int registerModel(BlockStateModelSet modelSet, BlockState state, int modelId) {
        try {
            BlockStateModel model = modelSet.get(state);
            List<BlockStateModelPart> parts = new ArrayList<>();
            model.collectParts(RandomSource.create(0L), parts);
            Direction[] directions = Direction.values();
            int quadCount = 0;
            for (BlockStateModelPart part : parts) {
                for (Direction direction : directions) {
                    quadCount += part.getQuads(direction).size();
                }
            }
            if (quadCount == 0) {
                return 0;
            }
            float[] positions = new float[quadCount * 12];
            long[] uvs = new long[quadCount * 4];
            int[] meta = new int[quadCount * MODEL_META_STRIDE];
            int q = 0;
            for (BlockStateModelPart part : parts) {
                int aoFlag = part.useAmbientOcclusion() ? 1 : 0;
                for (Direction direction : directions) {
                    List<BakedQuad> quads = part.getQuads(direction);
                    for (BakedQuad quad : quads) {
                        for (int corner = 0; corner < 4; corner++) {
                            var p = quad.position(corner);
                            int base = q * 12 + corner * 3;
                            positions[base] = p.x();
                            positions[base + 1] = p.y();
                            positions[base + 2] = p.z();
                            uvs[q * 4 + corner] = quad.packedUV(corner);
                        }
                        var info = quad.materialInfo();
                        Direction quadDir = quad.direction();
                        int dir = (quadDir == null ? direction : quadDir).ordinal();
                        int layer = info.layer().ordinal();
                        int m = q * MODEL_META_STRIDE;
                        meta[m] = dir;
                        meta[m + 1] = layer;
                        meta[m + 2] = info.tintIndex();
                        meta[m + 3] = info.lightEmission();
                        meta[m + 4] = aoFlag;
                        q++;
                    }
                }
            }
            return NativeEngine.modelRegister(modelId, positions, uvs, meta) > 0 ? 1 : 0;
        } catch (Throwable error) {
            System.err.println("[FCR] model extraction failed for " + state + ": " + error);
            return 0;
        }
    }

    private static int fluidModelId(FluidStateModelSet fluidSet, FluidState fluidState) {
        Fluid fluid = fluidState.getType();
        Integer existing = FLUID_MODELS.get(fluid);
        if (existing != null) {
            return existing;
        }
        synchronized (REGISTRY_LOCK) {
            existing = FLUID_MODELS.get(fluid);
            if (existing != null) {
                return existing;
            }
            int id = NEXT_FLUID.getAndIncrement();
            try {
                FluidModel model = fluidSet.get(fluidState);
                if (model == null || model.stillMaterial() == null) {
                    return 0;
                }
                TextureAtlasSprite sprite = model.stillMaterial().sprite();
                if (sprite == null) {
                    return 0;
                }
                float u0 = sprite.getU0();
                float u1 = sprite.getU1();
                float v0 = sprite.getV0();
                float v1 = sprite.getV1();
                float[] uvs = {u0, v0, u1, v1, u0, v0, u1, v1};
                int color = 0xFFFFFFFF;
                try {
                    BlockTintSource tint = model.tintSource();
                    if (tint != null) {
                        color = tint.color(fluidState.createLegacyBlock());
                    }
                } catch (Throwable ignored) {
                    // keep white fallback; per-cell fluid tint is extracted separately
                }
                int layer = model.layer() == null ? ChunkSectionLayer.TRANSLUCENT.ordinal() : model.layer().ordinal();
                if (NativeEngine.fluidRegister(id, layer, color, uvs) <= 0) {
                    return 0;
                }
                FLUID_MODELS.put(fluid, id);
                return id;
            } catch (Throwable error) {
                System.err.println("[FCR] fluid extraction failed for " + fluid + ": " + error);
                return 0;
            }
        }
    }

    private static int fluidTint(FluidStateModelSet fluidSet, FluidState fluidState,
                                 RenderSectionRegion region, BlockPos pos) {
        try {
            FluidModel model = fluidSet.get(fluidState);
            if (model == null) {
                return 0;
            }
            BlockTintSource tint = model.tintSource();
            if (tint == null) {
                return 0xFFFFFFFF;
            }
            int color = tint.colorInWorld(fluidState.createLegacyBlock(), region, pos);
            return color == 0 ? 0xFFFFFFFF : color;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int tintColor(BlockColors blockColors, BlockState state, int tintIndex,
                                 RenderSectionRegion region, BlockPos pos) {
        try {
            BlockTintSource source = blockColors.getTintSource(state, tintIndex);
            if (source == null) {
                return 0xFFFFFFFF;
            }
            int color = source.colorInWorld(state, region, pos);
            return color == 0 ? 0xFFFFFFFF : color;
        } catch (Throwable ignored) {
            return 0xFFFFFFFF;
        }
    }
}
