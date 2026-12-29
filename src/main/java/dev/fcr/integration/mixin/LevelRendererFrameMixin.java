package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Marks the end of a rendered level frame for FPS, 1% low, pacer EWMA and benchmark sampling. */
@Mixin(net.minecraft.client.renderer.LevelRenderer.class)
public abstract class LevelRendererFrameMixin {
    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)V",
            at = @At("RETURN"))
    private void fcr$onFrameRendered(com.mojang.blaze3d.resource.GraphicsResourceAllocator allocator,
                                     boolean renderOutline,
                                     net.minecraft.client.renderer.state.level.CameraRenderState cameraState,
                                     com.mojang.renderpearl.api.buffers.GpuBufferSlice fogBuffer,
                                     boolean consistentDepthRequired, CallbackInfo ci) {
        FcrBridge.onFrameRendered();
    }
}
