package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The terrain extraction loop called {@code ChunkSectionLayer.values()} once per visible section
 * per frame. Every call clones a new array. Redirect it to a shared constant array.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererLayerArrayMixin {
    @Redirect(method = "extractSectionDrawGroups", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;values()[Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"))
    private ChunkSectionLayer[] fcr$cachedLayers() {
        return FcrBridge.chunkLayers();
    }
}
