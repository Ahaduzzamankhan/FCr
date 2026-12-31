package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(net.minecraft.client.renderer.LevelRenderer.class)
public abstract class LevelRendererFrameMixin {
    //? if >=26.4 {
    @Inject(method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)V",
            at = @At("RETURN"), require = 0)
    //?} else {
    //?}
    private void fcr$onFrameRendered(CallbackInfo ci) {
        FcrBridge.onFrameRendered();
    }
}
