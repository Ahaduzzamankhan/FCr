package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.Counter;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkSortOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderSortingTask;
import net.caffeinemc.mods.sodium.client.util.task.CancellationToken;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Sodium 0.9.4 translucent-sort hook. Sodium's BSP/topological sorter stays authoritative for
 * correctness. Large sorting jobs are counted for the companion stats; tiny jobs never touch the
 * native path. The Rust contiguous index sorter is exposed through {@link NativeEngine} for flat
 * batch callers and exercised by the native tests.
 */
@Mixin(value = ChunkBuilderSortingTask.class, remap = false)
public abstract class SodiumSortingTaskMixin {
    @Inject(method = "execute", at = @At("HEAD"), require = 0)
    private void fcr$observeSortingTask(net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext context,
                                        CancellationToken cancellationToken,
                                        CallbackInfoReturnable<ChunkSortOutput> cir) {
        try {
            if (FcrRuntime.active(OptimizationModule.SODIUM_TRANSLUCENT_SORTING)
                    && NativeEngine.supportsTranslucentSort()) {
                FcrRuntime.counters().increment(Counter.TRANSLUCENT_SORT_BATCHES);
            }
        } catch (Throwable ignored) {
            // Companion observation must never affect Sodium sorting.
        }
    }
}
