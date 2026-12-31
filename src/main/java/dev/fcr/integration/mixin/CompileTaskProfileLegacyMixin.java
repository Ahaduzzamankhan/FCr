package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = {
        "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$RebuildTask",
        "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$ResortTransparencyTask"
})
public abstract class CompileTaskProfileLegacyMixin {
    @Unique
    private long fcr$compileStartNanos;

    @Inject(method = "doTask", at = @At("HEAD"), require = 0)
    private void fcr$profileStart(SectionBufferBuilderPack buffers, CallbackInfoReturnable<Object> cir) {
        this.fcr$compileStartNanos = FcrRuntime.active(OptimizationModule.PROFILING) ? System.nanoTime() : 0L;
    }

    @Inject(method = "doTask", at = @At("RETURN"), require = 0)
    private void fcr$profileEnd(SectionBufferBuilderPack buffers, CallbackInfoReturnable<Object> cir) {
        if (this.fcr$compileStartNanos != 0L) {
            FcrBridge.recordCompile(this.fcr$compileStartNanos);
            this.fcr$compileStartNanos = 0L;
        }
    }
}
