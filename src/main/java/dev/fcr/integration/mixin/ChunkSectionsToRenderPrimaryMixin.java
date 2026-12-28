package dev.fcr.integration.mixin;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.fcr.integration.renderer.FcrNativeRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces vanilla terrain draw submission in primary-renderer mode. Vanilla prepares no draws
 * for FcrSectionMesh (the mesh is not in the vanilla uber buffers), and this hook cancels the
 * vanilla layer loop and executes the Rust renderer's draw list instead. No duplicate terrain
 * rendering path remains in primary mode.
 */
@Mixin(ChunkSectionsToRender.class)
public abstract class ChunkSectionsToRenderPrimaryMixin {
    @Shadow
    @Final
    private GpuBufferSlice terrainTransformUBO;

    @Inject(method = "renderLayers", at = @At("HEAD"), cancellable = true)
    private void fcr$nativeRenderLayers(ChunkSectionLayer[] layers, GpuSampler sampler, RenderPass pass,
                                        GpuTextureView atlasView, GpuTextureView lightmapView,
                                        ChunkSectionsToRender.ImprovedFogTextures improvedFog,
                                        boolean wireframe, OitStage oitStage, boolean translucentSort,
                                        CallbackInfo ci) {
        if (!FcrNativeRenderer.primaryActive()) {
            return;
        }
        // Only cancel the vanilla pass when the native pass actually ran. Fail-open: on any
        // native/RenderPearl error the vanilla code below executes instead of the frame
        // crashing or losing the terrain entirely.
        if (FcrNativeRenderer.renderLayers(layers, sampler, pass, atlasView, lightmapView, improvedFog,
                wireframe, oitStage, translucentSort, this.terrainTransformUBO)) {
            ci.cancel();
        }
    }
}
