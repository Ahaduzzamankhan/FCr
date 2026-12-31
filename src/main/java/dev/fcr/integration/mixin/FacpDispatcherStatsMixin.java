package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FabricBootstrap;
import dev.fcr.worldgen.FacpSubmitBuffer;
import net.minecraft.server.level.ChunkTaskDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.IntSupplier;

@Mixin(ChunkTaskDispatcher.class)
public abstract class FacpDispatcherStatsMixin {
    @Unique
    private static final java.util.concurrent.atomic.AtomicBoolean FCR_FACP_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean();

    @Inject(method = "submit", at = @At("HEAD"), require = 0)
    private void fcr$recordFacpSubmit(Runnable task, long pos, IntSupplier level, CallbackInfo ci) {
        try {
            if (FCR_FACP_LOGGED.compareAndSet(false, true)) {
                System.out.println("[FCR] FACP submit hook active (moduleActive="
                        + FcrRuntime.active(OptimizationModule.FACP_GENERATION)
                        + ", c2me=" + FabricBootstrap.c2meLoaded()
                        + ", supportsFacp=" + NativeEngine.supportsFacp() + ")");
            }
            if (!FcrRuntime.active(OptimizationModule.FACP_GENERATION)
                    || FabricBootstrap.c2meLoaded()
                    || !NativeEngine.supportsFacp()) {
                return;
            }
            int ticketLevel;
            try {
                ticketLevel = level.getAsInt();
            } catch (Throwable ignoredLevel) {
                ticketLevel = 33;
            }
            int stage = Math.max(0, Math.min(10, 33 - ticketLevel));
            FacpSubmitBuffer.record(pos, stage, ticketLevel);
        } catch (Throwable ignored) {
        }
    }
}
