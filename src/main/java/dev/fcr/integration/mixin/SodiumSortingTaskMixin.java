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

@Mixin(value = ChunkBuilderSortingTask.class, remap = false)
public abstract class SodiumSortingTaskMixin {
    @Inject(method = "execute", at = @At("HEAD"), require = 0)
    private void fcr$observeSortingTask(net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext context,
                                        CancellationToken cancellationToken,
                                        CallbackInfoReturnable<ChunkSortOutput> cir) {
        try {
            if (FcrRuntime.active(OptimizationModule.PROFILING)
                    && FcrRuntime.active(OptimizationModule.SODIUM_TRANSLUCENT_SORTING)
                    && NativeEngine.supportsTranslucentSort()) {
                FcrRuntime.counters().increment(Counter.TRANSLUCENT_SORT_BATCHES);
            }
        } catch (Throwable ignored) {
        }
    }
}
