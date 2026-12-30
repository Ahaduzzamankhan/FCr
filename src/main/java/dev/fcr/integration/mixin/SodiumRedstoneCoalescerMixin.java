package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.scheduler.RedstoneUpdateCoalescer;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobTyped;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderTask;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Consumer;

@Mixin(value = ChunkBuilder.class, remap = false)
public abstract class SodiumRedstoneCoalescerMixin {
    @Unique
    private static final RedstoneUpdateCoalescer FCR_COALESCER = new RedstoneUpdateCoalescer();

    @Unique
    private static volatile Method fcr$renderGetter;

    @Unique
    private static volatile Field fcr$renderField;

    @Unique
    private static volatile boolean fcr$renderResolved;

    @Unique
    private static RenderSection fcr$renderSection(ChunkBuilderTask<?> task) {
        try {
            if (!fcr$renderResolved) {
                synchronized (SodiumRedstoneCoalescerMixin.class) {
                    if (!fcr$renderResolved) {
                        try {
                            Method getter = ChunkBuilderTask.class.getMethod("getRenderSection");
                            fcr$renderGetter = getter;
                        } catch (Throwable ignored) {
                        }
                        if (fcr$renderGetter == null) {
                            for (String name : new String[] { "render", "section" }) {
                                try {
                                    Field field = ChunkBuilderTask.class.getDeclaredField(name);
                                    field.setAccessible(true);
                                    fcr$renderField = field;
                                    break;
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                        fcr$renderResolved = true;
                    }
                }
            }
            Object value;
            Method getter = fcr$renderGetter;
            if (getter != null) {
                value = getter.invoke(task);
            } else {
                Field field = fcr$renderField;
                if (field == null) {
                    return null;
                }
                value = field.get(task);
            }
            return value instanceof RenderSection section ? section : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Inject(method = "scheduleTask", at = @At("HEAD"), require = 0)
    private void fcr$observeRebuildBurst(ChunkBuilderTask<?> task, boolean important,
                                         Consumer<?> consumer, CallbackInfoReturnable<ChunkJobTyped<?, ?>> cir) {
        try {
            if (!FcrRuntime.active(OptimizationModule.SODIUM_REDSTONE_COALESCING) || task == null) {
                return;
            }
            RenderSection section = fcr$renderSection(task);
            if (section == null) {
                return;
            }
            long key = (((long) section.getChunkX() & 0x1FFFFFL) << 42)
                    | (((long) section.getChunkY() & 0x1FFFFFL) << 21)
                    | ((long) section.getChunkZ() & 0x1FFFFFL);
            double windowMs = Math.max(16.0, NativeEngine.pacer().ewmaFrameMs() * 0.75);
            long now = System.nanoTime();
            long window = (long) (windowMs * 1_000_000.0);
            int nativeResult = NativeEngine.redstoneObserve(key, now, window);
            if (nativeResult == 0) {
                FcrRuntime.counters().increment(Counter.REDSTONE_COALESCED);
            } else if (nativeResult < 0 && !FCR_COALESCER.shouldSubmit(key, now, window)) {
                FcrRuntime.counters().increment(Counter.REDSTONE_COALESCED);
            }
        } catch (Throwable ignored) {
        }
    }
}
