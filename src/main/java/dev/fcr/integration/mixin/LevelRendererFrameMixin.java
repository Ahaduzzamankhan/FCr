package dev.fcr.integration.mixin;

import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.fcr.integration.fabric.FcrBridge;
import dev.fcr.integration.renderer.FcrNativeRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Marks the end of a rendered level frame for FPS, 1% low and benchmark sampling. */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererFrameMixin {
    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)V",
            at = @At("HEAD"))
    private void fcr$onFrameRenderBegin(GraphicsResourceAllocator allocator, boolean renderOutline,
                                        CameraRenderState cameraState, GpuBufferSlice fogBuffer,
                                        boolean consistentDepthRequired, CallbackInfo ci) {
        FcrBridge.onFrameRenderBegin();
        FcrNativeRenderer.beginFrame(cameraState);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)V",
            at = @At("RETURN"))
    private void fcr$onFrameRendered(GraphicsResourceAllocator allocator, boolean renderOutline,
                                     CameraRenderState cameraState, GpuBufferSlice fogBuffer,
                                     boolean consistentDepthRequired, CallbackInfo ci) {
        FcrBridge.onFrameRendered();
    }
}
