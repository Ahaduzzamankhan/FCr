package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FabricBootstrap;
import net.minecraft.server.level.ChunkTaskPriorityQueue;
import net.minecraft.server.level.ThrottlingChunkTaskDispatcher;
import net.minecraft.util.thread.TaskScheduler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.Executor;

@Mixin(ThrottlingChunkTaskDispatcher.class)
public abstract class FacpDispatcherCapMixin {
    @Shadow
    @Final
    @Mutable
    private int maxChunksInExecution;

    @Unique
    private static volatile int fcr$vanillaCap;

    @Unique
    private static volatile int fcr$effectiveCap = Integer.MAX_VALUE;

    public static void setIsolationCap(int cap) {
        fcr$effectiveCap = cap;
    }

    public static int vanillaCap() {
        return fcr$vanillaCap;
    }
    @Unique
    private static final ThreadLocal<long[]> FCR_FACP_POS = ThreadLocal.withInitial(() -> new long[16]);
    @Unique
    private static final ThreadLocal<int[]> FCR_FACP_STAGE = ThreadLocal.withInitial(() -> new int[16]);

    @Inject(method = "<init>", at = @At("TAIL"), require = 0)
    private void fcr$applyFacpCap(TaskScheduler<Runnable> executor, Executor dispatcherExecutor,
                                  int vanillaCap, CallbackInfo ci) {
        fcr$vanillaCap = vanillaCap;
        fcr$effectiveCap = vanillaCap;
        try {
            if (!FcrRuntime.active(OptimizationModule.FACP_GENERATION)
                    || FabricBootstrap.c2meLoaded()
                    || !NativeEngine.supportsFacp()) {
                return;
            }
            int cores = Runtime.getRuntime().availableProcessors();
            int capOverride = FcrRuntime.config().getInt("optimization.generation.maxInFlight", 0);
            int cap = capOverride >= 1 ? capOverride : NativeEngine.facpRecommendCap(cores,
                    FcrRuntime.config().profile().nativeCode(),
                    NativeEngine.pacer().ewmaFrameMs());
            if (cap >= 1) {
                NativeEngine.facpConfigure(cap);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "scheduleForExecution", at = @At("HEAD"), require = 0)
    private void fcr$recordFacpDispatch(ChunkTaskPriorityQueue.TasksForChunk tasksForChunk, CallbackInfo ci) {
        try {
            int effective = fcr$effectiveCap;
            if (effective >= 1 && fcr$vanillaCap >= 1) {
                this.maxChunksInExecution = Math.min(effective, fcr$vanillaCap);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (!FcrRuntime.active(OptimizationModule.FACP_GENERATION)
                    || FabricBootstrap.c2meLoaded()
                    || !NativeEngine.supportsFacp()) {
                return;
            }
            if (!FacpPendingTracker.hasPending()) {
                return;
            }
            int count = Math.min(16, tasksForChunk.tasks().size());
            if (count <= 0) {
                return;
            }
            int polled = NativeEngine.facpPoll(FCR_FACP_POS.get(), FCR_FACP_STAGE.get(), count);
            if (polled > 0) {
                FacpPendingTracker.recordPolled(polled);
            }
        } catch (Throwable ignored) {
        }
    }
}
