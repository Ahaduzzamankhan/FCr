package dev.fcr.compatibility.vanilla;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/** Cached enum arrays for hot loops. callers must not modify the returned array. */
public final class VanillaCaches {
    private static final ChunkSectionLayer[] CHUNK_SECTION_LAYERS = ChunkSectionLayer.values();

    private VanillaCaches() {
    }

    public static ChunkSectionLayer[] chunkSectionLayers() {
        return CHUNK_SECTION_LAYERS;
    }
}
