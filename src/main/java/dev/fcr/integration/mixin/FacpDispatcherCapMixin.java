package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FabricBootstrap;
import net.minecraft.server.level.ThrottlingChunkTaskDispatcher;
import net.minecraft.util.thread.TaskScheduler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.Executor;

/**
 * FACP's first production hook (integrated server): replaces the dispatcher's static
 * in-flight chunk cap with the Rust policy recommendation for this machine/profile/frame
 * pressure. Only the concurrency bound changes — generation stages, futures, and results
 * stay 100% vanilla. Gated in the mixin plugin: never applied when C2ME is installed,
 * and only when the FACP module + ABI 6 native scheduler are available.
 */
@Mixin(value = ThrottlingChunkTaskDispatcher.class, remap = false)
public abstract class FacpDispatcherCapMixin {
    @Shadow
    @Final
    @Mutable
    private int maxChunksInExecution;

    @Inject(method = "<init>", at = @At("TAIL"), require = 0)
    private void fcr$applyFacpCap(TaskScheduler<Runnable> executor, Executor dispatcherExecutor,
                                  int vanillaCap, CallbackInfo ci) {
        try {
            if (!FcrRuntime.active(OptimizationModule.FACP_GENERATION)
                    || FabricBootstrap.c2meLoaded()
                    || !NativeEngine.supportsFacp()) {
                return;
            }
            int cores = Runtime.getRuntime().availableProcessors();
            int cap = NativeEngine.facpRecommendCap(cores,
                    FcrRuntime.config().profile().nativeCode(),
                    NativeEngine.pacer().ewmaFrameMs());
            if (cap >= 1) {
                this.maxChunksInExecution = cap;
                NativeEngine.facpConfigure(cap);
            }
        } catch (Throwable ignored) {
            // Vanilla cap stays in effect on any failure.
        }
    }
}
