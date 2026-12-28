package dev.fcr.integration.renderer;

import dev.fcr.compatibility.nativebridge.NativeEngine;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native section mesh handle. Geometry, face visibility and GPU buffer resource IDs are owned by
 * the Rust engine; this class is the thin Minecraft {@link SectionMesh} adapter used by the chunk
 * section dispatcher for visibility queries and block-entity lookup.
 */
public final class FcrSectionMesh implements SectionMesh {
    private final long handle;
    private final long visibilityMask;
    private final int[] quadCounts;
    private final int sectionX;
    private final int sectionY;
    private final int sectionZ;
    private final List<BlockEntity> blockEntities;
    private final long engineGeneration;
    private final AtomicBoolean closed = new AtomicBoolean();

    public FcrSectionMesh(long handle, long visibilityMask, int[] quadCounts,
                          int sectionX, int sectionY, int sectionZ, List<BlockEntity> blockEntities) {
        this.handle = handle;
        this.visibilityMask = visibilityMask;
        this.quadCounts = quadCounts;
        this.sectionX = sectionX;
        this.sectionY = sectionY;
        this.sectionZ = sectionZ;
        this.blockEntities = blockEntities == null ? List.of() : blockEntities;
        this.engineGeneration = NativeEngine.engineGeneration();
    }

    /** True while the native engine that compiled this mesh is still alive. */
    public boolean isCurrentEngine() {
        return this.engineGeneration == NativeEngine.engineGeneration();
    }

    public long handle() {
        return this.handle;
    }

    public int sectionX() {
        return this.sectionX;
    }

    public int sectionY() {
        return this.sectionY;
    }

    public int sectionZ() {
        return this.sectionZ;
    }

    @Override
    public boolean facesCanSeeEachother(Direction from, Direction to) {
        int a = from.ordinal();
        int b = to.ordinal();
        return (this.visibilityMask & (1L << (a + b * 6))) != 0L;
    }

    @Override
    public boolean hasRenderableLayers() {
        for (int count : this.quadCounts) {
            if (count > 0) {
                return true;
            }
        }
        return !this.blockEntities.isEmpty();
    }

    @Override
    public boolean hasTranslucentGeometry() {
        return this.quadCounts[ChunkSectionLayer.TRANSLUCENT.ordinal()] > 0;
    }

    @Override
    public boolean isEmpty(ChunkSectionLayer layer) {
        return this.quadCounts[layer.ordinal()] <= 0;
    }

    @Override
    public List<BlockEntity> getRenderableBlockEntities() {
        return this.blockEntities;
    }

    @Override
    public void close() {
        if (!this.closed.compareAndSet(false, true)) {
            return;
        }
        if (!isCurrentEngine()) {
            return;
        }
        try {
            NativeEngine.rendererDetach(this.handle);
        } catch (Throwable ignored) {
            // native renderer already shut down
        }
        try {
            NativeEngine.meshDestroy(this.handle);
        } catch (Throwable ignored) {
            // native engine already destroyed
        }
    }
}
