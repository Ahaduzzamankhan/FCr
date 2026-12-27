package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Measures chunk compile duration for the profiling module. Timing uses System.nanoTime only. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$CompileTask")
public abstract class CompileTaskProfileMixin {
    @Unique
    private long fcr$compileStartNanos;

    @Inject(method = "doTask", at = @At("HEAD"))
    private void fcr$profileStart(SectionBufferBuilderPack buffers, CallbackInfoReturnable<SectionTaskResult> cir) {
        this.fcr$compileStartNanos = FcrRuntime.active(OptimizationModule.PROFILING) ? System.nanoTime() : 0L;
    }

    @Inject(method = "doTask", at = @At("RETURN"))
    private void fcr$profileEnd(SectionBufferBuilderPack buffers, CallbackInfoReturnable<SectionTaskResult> cir) {
        if (this.fcr$compileStartNanos != 0L) {
            FcrBridge.recordCompile(this.fcr$compileStartNanos);
            this.fcr$compileStartNanos = 0L;
        }
    }
}
