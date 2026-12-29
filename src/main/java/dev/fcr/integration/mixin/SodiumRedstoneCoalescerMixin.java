package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.scheduler.RedstoneUpdateCoalescer;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobTyped;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderTask;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Consumer;

/**
 * Observes Sodium rebuild submissions and records redstone/neighbour burst coalescing metrics.
 * It does not drop Sodium jobs, so the final state of every rebuild is always preserved.
 */
@Mixin(value = ChunkBuilder.class, remap = false)
public abstract class SodiumRedstoneCoalescerMixin {
    @Unique
    private static final RedstoneUpdateCoalescer FCR_COALESCER = new RedstoneUpdateCoalescer();

    @Inject(method = "scheduleTask", at = @At("HEAD"), require = 0)
    private void fcr$observeRebuildBurst(ChunkBuilderTask<?> task, boolean important,
                                         Consumer<?> consumer, CallbackInfoReturnable<ChunkJobTyped<?, ?>> cir) {
        try {
            if (!FcrRuntime.active(OptimizationModule.SODIUM_REDSTONE_COALESCING) || task == null
                    || task.getRenderSection() == null) {
                return;
            }
            long key = (((long) task.getRenderSection().getChunkX() & 0x1FFFFFL) << 42)
                    | (((long) task.getRenderSection().getChunkY() & 0x1FFFFFL) << 21)
                    | ((long) task.getRenderSection().getChunkZ() & 0x1FFFFFL);
            double windowMs = Math.max(16.0, NativeEngine.pacer().ewmaFrameMs() * 0.75);
            long now = System.nanoTime();
            long window = (long) (windowMs * 1_000_000.0);
            // Observation only: Sodium still schedules every job (the burst's final state is
            // never dropped). Marks folded by the window are counted so /fcr stats shows how
            // much burst redundancy exists. The Rust burst table mirrors this off hot path.
            if (!FCR_COALESCER.shouldSubmit(key, now, window)) {
                FcrRuntime.counters().increment(Counter.REDSTONE_COALESCED);
            }
        } catch (Throwable ignored) {
            // Telemetry must never disrupt Sodium scheduling.
        }
    }
}
