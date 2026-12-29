package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.profiling.Counter;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobTyped;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderTask;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Consumer;

@Mixin(value = ChunkBuilder.class, remap = false)
public abstract class SodiumChunkBuilderMixin {

    @Inject(method = "getOptimalThreadCount", at = @At("RETURN"), cancellable = true, require = 0)
    private static void fcr$capSodiumWorkerThreads(CallbackInfoReturnable<Integer> cir) {
        try {
            int sodiumOptimal = cir.getReturnValueI();
            int cores = Runtime.getRuntime().availableProcessors();
            int fcrBudget = fcrWorkerBudget(cores);
            if (sodiumOptimal > fcrBudget && fcrBudget >= 1) {
                cir.setReturnValue(fcrBudget);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "getThreadCount", at = @At("RETURN"), cancellable = true, require = 0)
    private static void fcr$capSodiumThreads(CallbackInfoReturnable<Integer> cir) {
        try {
            int sodiumThreads = cir.getReturnValueI();
            int cores = Runtime.getRuntime().availableProcessors();
            int fcrBudget = fcrWorkerBudget(cores);
            if (sodiumThreads > fcrBudget && fcrBudget >= 1) {
                cir.setReturnValue(fcrBudget);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int fcrWorkerBudget(int cores) {
        int budget = FcrRuntime.config().effectiveNativeThreads(cores);
        if (NativeEngine.loaded() && budget > 1) {
            budget -= 1;
        }
        return Math.max(1, budget);
    }

    @Inject(method = "scheduleTask", at = @At("HEAD"), require = 0)
    private void fcr$trackScheduledTask(ChunkBuilderTask<?> task, boolean important,
                                        Consumer<?> consumer, CallbackInfoReturnable<ChunkJobTyped<?, ?>> cir) {
        try {
            FcrRuntime.counters().increment(Counter.TASKS_ADDED);
        } catch (Throwable ignored) {
        }
    }
}
