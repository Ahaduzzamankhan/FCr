package dev.fcr.integration.renderer;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.compatibility.ownership.OwnershipDecision;
import dev.fcr.nativeengine.NativeBindings;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/**
 * Thin RenderPearl executor for the Rust terrain renderer. Rust owns section meshes, GPU
 * resource IDs/lifecycle, visibility/frustum selection, draw ordering and pipeline selection.
 * This class only executes the RenderPearl calls on the Minecraft render thread and maps native
 * resource IDs to Minecraft GPU buffers.
 */
public final class FcrNativeRenderer {
    private static final int CMD_CREATE_VERTEX_BUFFER = 1;
    private static final int CMD_DESTROY_BUFFER = 2;
    private static final int MAX_COMMANDS_PER_FLUSH = 8192;

    private static final Map<Long, GpuBuffer> BUFFERS = new HashMap<>();
    private static final long[] COMMAND = new long[5];
    private static final float[] VIEW_MATRIX = new float[16];
    private static final NativeBindings.DrawData DRAW = new NativeBindings.DrawData();
    private static long[] drawResourceIds = new long[256];
    private static int[] drawIndexCounts = new int[256];
    private static boolean warned;

    private static volatile int drawsThisFrame;
    private static volatile int lastFrameDraws;
    private static ByteBuffer uploadStaging;
    private static final dev.fcr.core.scheduler.RedstoneUpdateCoalescer REDSTONE_COALESCER =
            new dev.fcr.core.scheduler.RedstoneUpdateCoalescer();
    private static final boolean[] DIAG_LAYER_LOGGED = new boolean[3];
    private static final boolean[] DIAG_DRAW_LOGGED = new boolean[3];
    private static boolean DIAG_STATE_LOGGED;
    private static final Map<Long, byte[]> DIAG_SAMPLE_BYTES = new HashMap<>();

    /** Returns true if a section rebuild should run, or false if folded into a recent redstone burst. */
    public static boolean shouldScheduleSectionRebuild(long sectionKey) {
        return REDSTONE_COALESCER.shouldSubmit(
                sectionKey,
                System.nanoTime(),
                FcrGpuProfile.current().redstoneCoalesceWindowNanos());
    }

    /** Total duplicate redstone/neighbor rebuild marks coalesced since last shutdown. */
    public static long redstoneCoalescedCount() {
        return REDSTONE_COALESCER.coalescedCount();
    }

    /** Draw calls submitted by the native pass in the previous completed frame (F3 overlay). */
    public static int lastFrameDraws() {
        return lastFrameDraws;
    }

    /** Live native GPU vertex buffers (one per non-empty section layer). */
    public static int gpuBufferCount() {
        synchronized (BUFFERS) {
            return BUFFERS.size();
        }
    }

    private FcrNativeRenderer() {
    }

    /** True when FCr owns the primary renderer and the native ABI 3 renderer is loaded. */
    public static boolean primaryActive() {
        OwnershipDecision ownership = FcrRuntime.ownership();
        return ownership != null && ownership.fcrActive() && NativeEngine.supportsRenderer();
    }

    public static void beginFrame(CameraRenderState cameraState) {
        lastFrameDraws = drawsThisFrame;
        drawsThisFrame = 0;
        if (!primaryActive()) {
            return;
        }
        try {
            if (cameraState != null && cameraState.projectionMatrix != null && cameraState.viewRotationMatrix != null
                    && cameraState.pos != null) {
                Matrix4f viewProjection = new Matrix4f(cameraState.projectionMatrix);
                viewProjection.mul(cameraState.viewRotationMatrix);
                viewProjection.get(VIEW_MATRIX);
                NativeEngine.rendererBeginFrame(VIEW_MATRIX, cameraState.pos.x, cameraState.pos.y, cameraState.pos.z);
            }
            flushGpuCommands();
        } catch (Throwable error) {
            warnOnce(error);
        }
    }

    /** Attaches a freshly compiled native mesh to the Rust renderer (called from compile workers). */
    public static void attachMesh(FcrSectionMesh mesh) {
        if (mesh == null || !mesh.isCurrentEngine()) {
            return;
        }
        try {
            NativeEngine.rendererAttach(mesh.handle(), mesh.sectionX(), mesh.sectionY(), mesh.sectionZ());
        } catch (Throwable error) {
            warnOnce(error);
        }
    }

    /**
     * Executes one RenderPearl layer pass for the Rust-selected draw list.
     *
     * @return {@code true} when the native pass ran and the caller must cancel the vanilla
     *         {@code renderLayers}; {@code false} on any failure, in which case the caller
     *         lets the vanilla terrain pass run instead of cancelling it (fail-open: a broken
     *         native pass must never leave the player staring at unrendered terrain or crash
     *         the frame - vanilla draws nothing for native meshes, so the worst case is
     *         missing sections for one frame, not a crash).
     */
    public static boolean renderLayers(ChunkSectionLayer[] layers, GpuSampler sampler, RenderPass pass,
                                       GpuTextureView atlasView, GpuTextureView lightmapView,
                                       ChunkSectionsToRender.ImprovedFogTextures improvedFog,
                                       boolean wireframe, OitStage oitStage, boolean translucentSort,
                                       GpuBufferSlice terrainTransformUBO) {
        if (!primaryActive() || pass == null || atlasView == null || lightmapView == null || sampler == null) {
            return false;
        }
        try {
            // NOTE: no flushGpuCommands() here. Creating GPU buffers inside an active
            // RenderPass (glNamedBufferStorage while the backend is recording the pass into
            // this very pass) corrupted the recorded sampler bindings in testing — terrains
            // rendered pure black despite correct vertex data (white color, sky light 13-15).
            // Buffer creates/destroys are flushed once per frame in beginFrame(), outside any
            // pass; resources created since then simply become draw-ready next frame.
            boolean fog = improvedFog != null;
            boolean clouds = fog && improvedFog.cloudsView() != null;
            GpuSampler clampNearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            GpuSampler lightmapSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);

            for (ChunkSectionLayer layer : layers) {
                if (layer == null) {
                    continue;
                }
                RenderPipeline pipeline = layer.pipeline(false, fog, clouds, wireframe, oitStage, translucentSort);
                pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
                // Bind shared uniforms AFTER setPipeline (per layer, like vanilla DrawSeparate
                // binds its per-group uniforms after setting the pipeline): sampler bindings
                // recorded before the first pipeline switch were lost on the OpenGL backend,
                // which zeroed the lightmap sample and rendered terrain black.
                pass.setUniform("TerrainUniform", terrainTransformUBO);
                pass.setUniform("Sampler0", atlasView, sampler);
                pass.setUniform("Sampler2", lightmapView, lightmapSampler);
                if (fog) {
                    pass.setUniform("SkySampler", improvedFog.skyView(), clampNearest);
                    if (clouds) {
                        pass.setUniform("CloudsSampler", improvedFog.cloudsView(), clampNearest);
                        pass.setUniform("CloudsDepthSampler", improvedFog.cloudsDepthView(), clampNearest);
                    }
                }

                int count = NativeEngine.rendererBuildLayer(layer.ordinal());
                if (count <= 0) {
                    continue;
                }
                if (drawResourceIds.length < count) {
                    int grown = Math.max(count, drawResourceIds.length * 2);
                    drawResourceIds = new long[grown];
                    drawIndexCounts = new int[grown];
                }
                // Single FFM pass over the native draw list: size index buffer, cache draw
                // metadata, and build ChunkSectionInfo[] in one loop instead of three.
                int maxIndices = 0;
                DynamicGpuData.ChunkSectionInfo[] infos = new DynamicGpuData.ChunkSectionInfo[count];
                int infoCount = 0;
                for (int i = 0; i < count; i++) {
                    if (!NativeEngine.rendererDraw(i, DRAW)) {
                        break;
                    }
                    drawResourceIds[infoCount] = DRAW.resourceId;
                    drawIndexCounts[infoCount] = DRAW.indexCount;
                    if (DRAW.indexCount > maxIndices) {
                        maxIndices = DRAW.indexCount;
                    }
                    infos[infoCount] = new DynamicGpuData.ChunkSectionInfo(
                            DRAW.sectionX, DRAW.sectionY, DRAW.sectionZ, DRAW.visibility,
                            DRAW.bufferStartOffset, DRAW.bakedBufferOffset);
                    infoCount++;
                }
                if (infoCount == 0 || maxIndices <= 0) {
                    continue;
                }
                if (infoCount < count) {
                    count = infoCount;
                    infos = java.util.Arrays.copyOf(infos, count);
                }
                var sequential = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
                GpuBuffer indexBuffer = sequential.getBuffer(maxIndices);
                IndexType indexType = sequential.type();
                pass.setIndexBuffer(indexBuffer, indexType);

                GpuBufferSlice[] slices = RenderSystem.getDynamicUniforms().writeChunkSections(infos);
                drawsThisFrame += count;
                for (int i = 0; i < count; i++) {
                    long rid = drawResourceIds[i];
                    GpuBuffer vertexBuffer = BUFFERS.get(rid);
                    if (vertexBuffer == null || vertexBuffer.isClosed()) {
                        continue;
                    }
                    int li = layer.ordinal();
                    if (li >= 0 && li < 3 && !DIAG_DRAW_LOGGED[li]) {
                        byte[] sample = DIAG_SAMPLE_BYTES.remove(rid);
                        if (sample != null) {
                            DIAG_DRAW_LOGGED[li] = true;
                            int quadCount = drawIndexCounts[i] / 6;
                            int bakedByte = quadCount * 32;
                            String bakedSummary = "oob";
                            if (bakedByte + 20 <= sample.length) {
                                ByteBuffer bb = ByteBuffer.wrap(sample).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                                float px = bb.getFloat(bakedByte);
                                float py = bb.getFloat(bakedByte + 4);
                                float pz = bb.getFloat(bakedByte + 8);
                                float u = bb.getFloat(bakedByte + 12);
                                float v = bb.getFloat(bakedByte + 16);
                                bakedSummary = String.format("pos=(%.3f,%.3f,%.3f) uv=(%.4f,%.4f)", px, py, pz, u, v);
                            }
                            dev.fcr.integration.fabric.FcrMod.LOGGER.info(
                                    "[FCR-DIAG] layer {} draw: rid={} idx={} quads={} bakedByte={}B size={}B v0={}",
                                    li, rid, drawIndexCounts[i], quadCount, bakedByte, sample.length, bakedSummary);
                        }
                    }
                    // Vanilla DrawSeparate binds the whole allocation as a GpuBufferSlice;
                    // mirror that exactly (the OpenGL backend resolves texel-buffer bindings
                    // from the slice, and the whole-buffer overload is not what vanilla uses).
                    pass.setUniform("TerrainVertexBuffer", vertexBuffer.slice());
                    pass.setUniform("ChunkSection", slices[i]);
                    pass.drawIndexed(drawIndexCounts[i], 1, 0, 0, 0);
                    if (!DIAG_STATE_LOGGED) {
                        DIAG_STATE_LOGGED = true;
                        logRenderStateDiagnostics(pipeline, atlasView, lightmapView, fog, clouds, wireframe,
                                oitStage, translucentSort, indexType, infos[i], drawIndexCounts[i]);
                    }
                }
            }
            return true;
        } catch (Throwable error) {
            warnOnce(error);
            return false;
        }
    }

    /** Executes pending GPU create/destroy commands bounded by the active GPU profile budgets. */
    public static void flushGpuCommands() {
        if (!NativeEngine.supportsRenderer()) {
            return;
        }
        FcrGpuProfile profile = FcrGpuProfile.current();
        int maxCommands = Math.min(MAX_COMMANDS_PER_FLUSH, profile.maxGpuCommandsPerFlush());
        int maxUploadBytes = profile.maxUploadBytesPerFrame();
        int processed = 0;
        int uploadedBytes = 0;
        while (processed++ < maxCommands) {
            int op;
            try {
                op = NativeEngine.rendererGpuCommand(COMMAND);
            } catch (Throwable error) {
                warnOnce(error);
                return;
            }
            if (op == 0) {
                return;
            }
            int layer = (int) COMMAND[1];
            long resourceId = COMMAND[2];
            long meshHandle = COMMAND[3];
            int size = (int) COMMAND[4];
            if (op == CMD_CREATE_VERTEX_BUFFER) {
                boolean ok = createVertexBuffer(resourceId, meshHandle, layer, size, profile);
                NativeEngine.rendererGpuReady(resourceId, ok);
                if (ok) {
                    uploadedBytes += size;
                    if (uploadedBytes >= maxUploadBytes) {
                        return;
                    }
                }
            } else if (op == CMD_DESTROY_BUFFER) {
                GpuBuffer old = BUFFERS.remove(resourceId);
                if (old != null) {
                    try {
                        old.close();
                    } catch (Throwable ignored) {
                        // already closed
                    }
                }
            }
        }
    }

    private static boolean createVertexBuffer(long resourceId, long meshHandle, int layer, int size, FcrGpuProfile profile) {
        try {
            byte[] bytes = NativeEngine.meshLayerBytes(meshHandle, layer);
            if (bytes == null || bytes.length < size || size <= 0) {
                return false;
            }
            GpuDevice device = RenderSystem.getDevice();
            // CRITICAL: the buffer handed to RenderPearl must be DIRECT. The OpenGL backend
            // forwards it to glNamedBufferStorage via LWJGL's MemoryUtil.memAddress(), which
            // returns 16 (not a real address) for heap buffers like ByteBuffer.wrap(...) —
            // the Intel driver then dereferenced address ~0xC and crashed the JVM.
            // Reuse a single direct staging buffer to eliminate per-section off-heap allocations.
            ByteBuffer data = acquireStagingBuffer(size, profile.stagingInitialBytes());
            data.clear();
            data.put(bytes, 0, size);
            data.flip();
            GpuBuffer buffer = device.createBuffer(() -> "FCr terrain section",
                    GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, data);
            if (layer >= 0 && layer < 3 && !DIAG_LAYER_LOGGED[layer]) {
                DIAG_LAYER_LOGGED[layer] = true;
                DIAG_SAMPLE_BYTES.put(resourceId, bytes.clone());
                StringBuilder hex = new StringBuilder();
                for (int i = 0; i < Math.min(32, bytes.length); i++) {
                    hex.append(String.format("%02X ", bytes[i]));
                }
                dev.fcr.integration.fabric.FcrMod.LOGGER.info(
                        "[FCR-DIAG] layer {} first GPU buffer: rid={} size={} bytes, face0={}",
                        layer, resourceId, size, hex);
            }
            GpuBuffer previous = BUFFERS.put(resourceId, buffer);
            if (previous != null) {
                try {
                    previous.close();
                } catch (Throwable ignored) {
                    // already closed
                }
            }
            return true;
        } catch (Throwable error) {
            warnOnce(error);
            return false;
        }
    }

    /**
     * Releases all native renderer resources and Java GPU buffers. Called before the native
     * engine is recreated or destroyed.
     */
    public static void shutdown() {
        if (!NativeEngine.supportsRenderer()) {
            BUFFERS.clear();
            return;
        }
        try {
            NativeEngine.rendererShutdown();
        } catch (Throwable ignored) {
            // engine may already be gone
        }
        int processed = 0;
        while (processed++ < MAX_COMMANDS_PER_FLUSH) {
            int op;
            try {
                op = NativeEngine.rendererGpuCommand(COMMAND);
            } catch (Throwable ignored) {
                break;
            }
            if (op == 0) {
                break;
            }
            if (op == CMD_DESTROY_BUFFER) {
                GpuBuffer old = BUFFERS.remove(COMMAND[2]);
                if (old != null) {
                    try {
                        old.close();
                    } catch (Throwable ignored) {
                        // already closed
                    }
                }
            }
        }
        for (GpuBuffer buffer : BUFFERS.values()) {
            try {
                buffer.close();
            } catch (Throwable ignored) {
                // already closed
            }
        }
        BUFFERS.clear();
        uploadStaging = null;
        REDSTONE_COALESCER.reset();
        FcrSectionCompiler.resetCaches();
    }

    private static ByteBuffer acquireStagingBuffer(int requiredBytes, int initialBytes) {
        ByteBuffer buf = uploadStaging;
        if (buf == null || buf.capacity() < requiredBytes) {
            int nextCap = Math.max(requiredBytes, Math.max(initialBytes, buf == null ? 0 : buf.capacity() * 2));
            buf = ByteBuffer.allocateDirect(nextCap);
            uploadStaging = buf;
        }
        return buf;
    }

    private static void logRenderStateDiagnostics(RenderPipeline pipeline,
                                                  GpuTextureView atlasView,
                                                  GpuTextureView lightmapView,
                                                  boolean fog,
                                                  boolean clouds,
                                                  boolean wireframe,
                                                  OitStage oitStage,
                                                  boolean translucentSort,
                                                  IndexType indexType,
                                                  DynamicGpuData.ChunkSectionInfo info,
                                                  int indexCount) {
        try {
            int glErr = org.lwjgl.opengl.GL33C.glGetError();
            dev.fcr.integration.fabric.FcrMod.LOGGER.info(
                    "[FCR-DIAG] state: pipeline={} fog={} clouds={} wireframe={} oit={} tSort={} indexType={} indexCount={} glErr={} " +
                            "atlas={}x{} fmt={} mip={}+{} | lightmap={}x{} fmt={} mip={}+{} | " +
                            "section=({},{},{}) vis={} startOff={} bakedOff={}",
                    pipeline.getLocation(), fog, clouds, wireframe, oitStage, translucentSort, indexType, indexCount, glErr,
                    atlasView.getWidth(0), atlasView.getHeight(0), atlasView.texture().getFormat(),
                    atlasView.baseMipLevel(), atlasView.mipLevels(),
                    lightmapView.getWidth(0), lightmapView.getHeight(0), lightmapView.texture().getFormat(),
                    lightmapView.baseMipLevel(), lightmapView.mipLevels(),
                    info.x(), info.y(), info.z(), info.visibility(), info.bufferStartOffset(), info.bakedBufferOffset());
            var rm = net.minecraft.client.Minecraft.getInstance().getResourceManager();
            for (String path : new String[]{
                    "shaders/include/sample_lightmap.glsl",
                    "shaders/include/terrainglobals.glsl",
                    "shaders/include/chunksection.glsl",
                    "shaders/include/texture_sampling.glsl"
            }) {
                var id = net.minecraft.resources.Identifier.withDefaultNamespace(path);
                var opt = rm.getResource(id);
                if (opt.isPresent()) {
                    try (var reader = opt.get().openAsReader()) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) {
                            sb.append('\n').append(line);
                        }
                        dev.fcr.integration.fabric.FcrMod.LOGGER.info("[FCR-DIAG] {} source:{}", path, sb);
                    }
                } else {
                    dev.fcr.integration.fabric.FcrMod.LOGGER.info("[FCR-DIAG] {} not found in ResourceManager", path);
                }
            }
            if (lightmapView instanceof com.mojang.renderpearl.backend.opengl.GlTextureView glLm) {
                int lmId = glLm.texture().glId();
                int prevTex = org.lwjgl.opengl.GL33C.glGetInteger(org.lwjgl.opengl.GL33C.GL_TEXTURE_BINDING_2D);
                org.lwjgl.opengl.GL33C.glBindTexture(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, lmId);
                int w = org.lwjgl.opengl.GL33C.glGetTexLevelParameteri(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL33C.GL_TEXTURE_WIDTH);
                int h = org.lwjgl.opengl.GL33C.glGetTexLevelParameteri(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL33C.GL_TEXTURE_HEIGHT);
                ByteBuffer lmBuf = ByteBuffer.allocateDirect(16 * 16 * 4);
                org.lwjgl.opengl.GL33C.glGetTexImage(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL33C.GL_RGBA, org.lwjgl.opengl.GL33C.GL_UNSIGNED_BYTE, lmBuf);
                org.lwjgl.opengl.GL33C.glBindTexture(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, prevTex);
                int p00 = ((lmBuf.get(0) & 0xFF) << 24) | ((lmBuf.get(1) & 0xFF) << 16) | ((lmBuf.get(2) & 0xFF) << 8) | (lmBuf.get(3) & 0xFF);
                int o015 = (15 * 16) * 4;
                int p015 = ((lmBuf.get(o015) & 0xFF) << 24) | ((lmBuf.get(o015 + 1) & 0xFF) << 16) | ((lmBuf.get(o015 + 2) & 0xFF) << 8) | (lmBuf.get(o015 + 3) & 0xFF);
                int o150 = 15 * 4;
                int p150 = ((lmBuf.get(o150) & 0xFF) << 24) | ((lmBuf.get(o150 + 1) & 0xFF) << 16) | ((lmBuf.get(o150 + 2) & 0xFF) << 8) | (lmBuf.get(o150 + 3) & 0xFF);
                int o1515 = (15 * 16 + 15) * 4;
                int p1515 = ((lmBuf.get(o1515) & 0xFF) << 24) | ((lmBuf.get(o1515 + 1) & 0xFF) << 16) | ((lmBuf.get(o1515 + 2) & 0xFF) << 8) | (lmBuf.get(o1515 + 3) & 0xFF);
                dev.fcr.integration.fabric.FcrMod.LOGGER.info(
                        "[FCR-DIAG] lightmap GL id={} glSize={}x{} px(0,0)={} px(15,0)={} px(0,15)={} px(15,15)={}",
                        lmId, w, h,
                        String.format("%08X", p00), String.format("%08X", p150),
                        String.format("%08X", p015), String.format("%08X", p1515));
            }
            if (atlasView instanceof com.mojang.renderpearl.backend.opengl.GlTextureView glAt) {
                int atId = glAt.texture().glId();
                int prevTex = org.lwjgl.opengl.GL33C.glGetInteger(org.lwjgl.opengl.GL33C.GL_TEXTURE_BINDING_2D);
                org.lwjgl.opengl.GL33C.glBindTexture(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, atId);
                int w = org.lwjgl.opengl.GL33C.glGetTexLevelParameteri(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL33C.GL_TEXTURE_WIDTH);
                int h = org.lwjgl.opengl.GL33C.glGetTexLevelParameteri(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL33C.GL_TEXTURE_HEIGHT);
                org.lwjgl.opengl.GL33C.glBindTexture(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, prevTex);
                dev.fcr.integration.fabric.FcrMod.LOGGER.info("[FCR-DIAG] atlas GL id={} glSize={}x{}", atId, w, h);
            }
        } catch (Throwable ignored) {
            // diagnostics must never break rendering
        }
    }

    private static void warnOnce(Throwable error) {
        if (!warned) {
            warned = true;
            dev.fcr.integration.fabric.FcrMod.LOGGER.error("[FCR] native renderer: primary pass failed; falling back to vanilla terrain rendering for this frame", error);
        }
    }
}
