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

/**
 * Lightweight, non-invasive Sodium 0.9.4 hook (active only when Sodium owns terrain rendering):
 * <ul>
 *     <li>Caps Sodium's optimal chunk-builder thread count to FCR's profile/config worker budget so
 *     4-core CPUs retain headroom for the render thread and integrated server (flatter 1% lows).</li>
 *     <li>Tracks scheduled chunk rebuild jobs in FCR's live counters and pacer without replacing
 *     Sodium's renderer, FRAPI, or Iris shader support.</li>
 * </ul>
 */
@Mixin(value = ChunkBuilder.class, remap = false)
public abstract class SodiumChunkBuilderMixin {

    @Inject(method = "getOptimalThreadCount", at = @At("RETURN"), cancellable = true, require = 0)
    private static void fcr$capSodiumWorkerThreads(CallbackInfoReturnable<Integer> cir) {
        try {
            int sodiumOptimal = cir.getReturnValueI();
            int cores = Runtime.getRuntime().availableProcessors();
            int fcrBudget = FcrRuntime.config().effectiveNativeThreads(cores);
            // Only cap downward (never force more threads than Sodium decided).
            if (sodiumOptimal > fcrBudget && fcrBudget >= 1) {
                cir.setReturnValue(fcrBudget);
            }
        } catch (Throwable ignored) {
            // Never interfere with Sodium startup if config is unavailable.
        }
    }

    @Inject(method = "scheduleTask", at = @At("HEAD"), require = 0)
    private void fcr$trackScheduledTask(ChunkBuilderTask<?> task, boolean important,
                                        Consumer<?> consumer, CallbackInfoReturnable<ChunkJobTyped<?, ?>> cir) {
        try {
            FcrRuntime.counters().increment(Counter.TASKS_ADDED);
            if (!important && NativeEngine.pacer().ewmaFrameMs() >= 18.0) {
                NativeEngine.pacer().recordCoalesced();
            }
        } catch (Throwable ignored) {
            // Telemetry/pacing hook must never disrupt chunk scheduling.
        }
    }
}
