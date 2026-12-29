package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks the end of a rendered level frame for FPS, 1% low, pacer EWMA and benchmark sampling.
 * The {@code LevelRenderer.render} descriptor changed in 26.4 (26.3 has two extra params),
 * so the target descriptor is selected per version; the handler takes only the callback info.
 */
@Mixin(net.minecraft.client.renderer.LevelRenderer.class)
public abstract class LevelRendererFrameMixin {
    //? if >=26.4 {
    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)V",
            at = @At("RETURN"))
    //?} else {
    //@Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V",
    //        at = @At("RETURN"))
    //?}
    private void fcr$onFrameRendered(CallbackInfo ci) {
        FcrBridge.onFrameRendered();
    }
}
