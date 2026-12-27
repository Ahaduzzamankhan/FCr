package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Bounded backoff while a compile task waits for the render thread to upload terrain buffers. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$CompileTask")
public abstract class CompileTaskSpinMixin {
    @Redirect(method = "doTask", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;onSpinWait()V"))
    private void fcr$spinBackoff() {
        FcrBridge.spinBackoff();
    }
}
