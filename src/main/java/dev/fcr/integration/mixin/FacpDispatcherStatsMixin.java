package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FabricBootstrap;
import net.minecraft.server.level.ChunkTaskDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.IntSupplier;

@Mixin(value = ChunkTaskDispatcher.class, remap = false)
public abstract class FacpDispatcherStatsMixin {
    @Unique
    private static final ThreadLocal<long[]> FCR_STATS_POS = ThreadLocal.withInitial(() -> new long[1]);
    @Unique
    private static final ThreadLocal<int[]> FCR_STATS_STAGE = ThreadLocal.withInitial(() -> new int[1]);
    @Unique
    private static final ThreadLocal<int[]> FCR_STATS_LEVEL = ThreadLocal.withInitial(() -> new int[1]);

    @Inject(method = "submit", at = @At("HEAD"), require = 0)
    private void fcr$recordFacpSubmit(Runnable task, long pos, IntSupplier level, CallbackInfo ci) {
        try {
            if (!FcrRuntime.active(OptimizationModule.FACP_GENERATION)
                    || FabricBootstrap.c2meLoaded()
                    || !NativeEngine.supportsFacp()) {
                return;
            }
            int ticketLevel = level.getAsInt();
            int stage = Math.max(0, Math.min(10, 33 - ticketLevel));
            long[] positions = FCR_STATS_POS.get();
            int[] stages = FCR_STATS_STAGE.get();
            int[] levels = FCR_STATS_LEVEL.get();
            positions[0] = pos;
            stages[0] = stage;
            levels[0] = ticketLevel;
            NativeEngine.facpSubmit(positions, stages, levels);
        } catch (Throwable ignored) {
        }
    }
}
