package dev.fcr.integration.fabric;

import com.google.common.collect.ImmutableMap;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.compatibility.vanilla.VanillaCaches;
import dev.fcr.compatibility.vanilla.VanillaFrustumCache;
import dev.fcr.core.memory.FrameSnapshotCache;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.BenchmarkRecorder;
import dev.fcr.core.profiling.BenchmarkRecorder.SampleExtras;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.visibility.VisibilityMaskFlood;
import dev.fcr.core.scheduler.Backoff;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;

/** Thin bridge between mixin hooks and the Fabric-free core. Every hook falls back to vanilla on error. */
public final class FcrBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("FCR");
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC);
    private static final long AUTO_STOP_UNSET = Long.MIN_VALUE;
    private static final ThreadLocal<int[]> SPIN_COUNTER = ThreadLocal.withInitial(() -> new int[1]);

    private static volatile FrameSnapshotCache<Map<BlockPos, BlockEntity>, ImmutableMap<BlockPos, BlockEntity>> snapshotCache;
    private static long lastFrameNanos;
    private static long autoStopAtNanos = AUTO_STOP_UNSET;
    private static boolean autoStarted;

    private FcrBridge() {
    }

    /** Bounded backoff used by the terrain upload retry loops. */
    public static void spinBackoff() {
        if (!FcrRuntime.active(OptimizationModule.SPIN_BACKOFF)) {
            Thread.onSpinWait();
            return;
        }
        try {
            int[] counter = SPIN_COUNTER.get();
            int spins = counter[0]++;
            boolean allowPark = !RenderSystem.isOnRenderThread();
            if (Backoff.shouldPark(spins, allowPark)) {
                LockSupport.parkNanos(Backoff.parkNanos(FcrRuntime.config().effectiveSpinParkMicros()));
                counter[0] = 0;
                FcrRuntime.counters().increment(Counter.SPIN_PARKS);
            } else {
                Thread.onSpinWait();
            }
        } catch (Throwable error) {
            FcrRuntime.onError(OptimizationModule.SPIN_BACKOFF, error);
            Thread.onSpinWait();
        }
    }

    /** Vanilla: {@code new Frustum(frustum).offsetToFullyIncludeCameraCube(8)}. */
    public static Frustum occlusionFrustum(Frustum source) {
        if (!FcrRuntime.active(OptimizationModule.FRUSTUM_REUSE)) {
            return new Frustum(source).offsetToFullyIncludeCameraCube(8);
        }
        try {
            Frustum reused = VanillaFrustumCache.occlusionOffset(source);
            FcrRuntime.counters().increment(Counter.FRUSTUM_REUSED);
            return reused;
        } catch (Throwable error) {
            FcrRuntime.onError(OptimizationModule.FRUSTUM_REUSE, error);
            return new Frustum(source).offsetToFullyIncludeCameraCube(8);
        }
    }

    /** Vanilla: {@code new Frustum(frustum).offset(-3.0f)} for the particle pass. */
    public static Frustum particleFrustum(Frustum source) {
        if (!FcrRuntime.active(OptimizationModule.FRUSTUM_REUSE)) {
            return new Frustum(source).offset(-3.0f);
        }
        try {
            Frustum reused = VanillaFrustumCache.offsetCopy(source, -3.0f);
            FcrRuntime.counters().increment(Counter.FRUSTUM_REUSED);
            return reused;
        } catch (Throwable error) {
            FcrRuntime.onError(OptimizationModule.FRUSTUM_REUSE, error);
            return new Frustum(source).offset(-3.0f);
        }
    }

    /** Vanilla: {@code ImmutableMap.copyOf(chunk.getBlockEntities())}, shared per chunk and frame. */
    public static ImmutableMap<BlockPos, BlockEntity> sharedBlockEntities(Map<BlockPos, BlockEntity> source) {
        if (!FcrRuntime.active(OptimizationModule.BLOCK_ENTITY_SNAPSHOT)) {
            return ImmutableMap.copyOf(source);
        }
        try {
            FrameSnapshotCache<Map<BlockPos, BlockEntity>, ImmutableMap<BlockPos, BlockEntity>> cache = snapshots();
            ImmutableMap<BlockPos, BlockEntity> existing = cache.get(source);
            if (existing != null) {
                FcrRuntime.counters().increment(Counter.SNAPSHOT_REUSED);
                return existing;
            }
            ImmutableMap<BlockPos, BlockEntity> copy = ImmutableMap.copyOf(source);
            cache.put(source, copy);
            FcrRuntime.counters().increment(Counter.SNAPSHOT_COPIES);
            return copy;
        } catch (Throwable error) {
            FcrRuntime.onError(OptimizationModule.BLOCK_ENTITY_SNAPSHOT, error);
            return ImmutableMap.copyOf(source);
        }
    }

    /** Called when the renderer creates its per-frame region cache: old snapshots are dropped. */
    public static void beginRegionEpoch() {
        snapshots().beginEpoch(FcrRuntime.nextEpoch());
    }

    public static ChunkSectionLayer[] chunkLayers() {
        return VanillaCaches.chunkSectionLayers();
    }

    /**
     * Resolves one section visibility mask. Uses the native Rust engine when it is loaded and
     * falls back to the Java bitmask flood fill on any native failure. Both paths return the same
     * 36-bit pair mask.
     */
    public static long visibilityMask(long[] opaqueWords, int openCells, VisibilityMaskFlood.Scratch javaScratch) {
        if (NativeEngine.loaded()) {
            long nativeMask = NativeEngine.resolveNativeOnly(opaqueWords, openCells);
            if (nativeMask >= 0L) {
                FcrRuntime.counters().increment(Counter.NATIVE_VISIBILITY);
                return nativeMask;
            }
            FcrRuntime.counters().increment(Counter.NATIVE_FALLBACKS);
        }
        return javaScratch.resolve(opaqueWords, openCells);
    }

    /** Frame boundary start from the level renderer. Counts frames owned by FCr when primary. */
    public static void onFrameRenderBegin() {
        try {
            dev.fcr.compatibility.ownership.OwnershipDecision ownership = FcrRuntime.ownership();
            if (ownership != null && ownership.fcrActive()) {
                FcrRuntime.counters().increment(Counter.PRIMARY_FRAMES);
            }
        } catch (Throwable ignored) {
            // instrumentation must never affect rendering
        }
    }

    /** Frame boundary from the level renderer. Feeds FPS/1% low stats and the benchmark recorder. */
    public static void onFrameRendered() {
        if (!FcrRuntime.active(OptimizationModule.PROFILING)) {
            return;
        }
        long now = System.nanoTime();
        long previous = lastFrameNanos;
        lastFrameNanos = now;
        if (previous == 0L) {
            return;
        }
        long delta = now - previous;
        if (delta <= 0L || delta > 2_000_000_000L) {
            return;
        }
        FcrRuntime.frameStats().addFrame(delta);
        double frameMs = delta / 1_000_000.0;
        NativeEngine.schedReportFrameTime(frameMs, 16.0);
        SampleExtras extras = new SampleExtras(FcrRuntime.prepLatencies(), FcrRuntime.queueLatencies(),
                FcrRuntime.cpuSampler()::processCpuNanos, NativeEngine::nativeBytes, null);
        FcrRuntime.recorder().onFrame(delta, FcrRuntime.frameStats(), FcrRuntime.gcStats(), FcrRuntime.counters(), extras);
    }

    /**
     * Native frustum test for section AABBs. Returns {@link Integer#MIN_VALUE} when the native
     * math path is unavailable, so the caller keeps the vanilla frustum math.
     */
    public static int frustumTestAabb(float[] matrix, double minX, double minY, double minZ,
                                      double maxX, double maxY, double maxZ,
                                      double camX, double camY, double camZ) {
        if (!FcrRuntime.active(OptimizationModule.FRUSTUM_REUSE)) {
            return Integer.MIN_VALUE;
        }
        try {
            int result = NativeEngine.frustumTestAabb(matrix, minX, minY, minZ, maxX, maxY, maxZ, camX, camY, camZ);
            if (result != Integer.MIN_VALUE) {
                FcrRuntime.counters().increment(Counter.NATIVE_FRUSTUM);
            }
            return result;
        } catch (Throwable error) {
            FcrRuntime.onError(OptimizationModule.FRUSTUM_REUSE, error);
            return Integer.MIN_VALUE;
        }
    }

    /** Compile duration for /fcr stats. */
    public static void recordCompile(long startNanos) {
        long elapsed = System.nanoTime() - startNanos;
        if (elapsed <= 0L) {
            return;
        }
        FcrRuntime.counters().increment(Counter.COMPILE_TASKS);
        FcrRuntime.counters().add(Counter.COMPILE_NANOS, elapsed);
        FcrRuntime.prepLatencies().record(elapsed);
    }

    public static void onClientTick(Minecraft client) {
        if (!FcrRuntime.active(OptimizationModule.PROFILING)) {
            return;
        }
        if (client.level == null || client.player == null) {
            return;
        }
        BenchmarkRecorder recorder = FcrRuntime.recorder();
        if (FcrRuntime.config().benchmarkMode() && !autoStarted) {
            autoStarted = true;
            Path started = startBenchmarkRecording();
            if (started != null) {
                autoStopAtNanos = System.nanoTime() + FcrRuntime.config().benchmarkDurationSeconds() * 1_000_000_000L;
                LOGGER.info("[FCR] Benchmark mode running for {} s -> {}", FcrRuntime.config().benchmarkDurationSeconds(), started);
            }
        }
        if (recorder.isActive() && autoStopAtNanos != AUTO_STOP_UNSET && System.nanoTime() >= autoStopAtNanos) {
            autoStopAtNanos = AUTO_STOP_UNSET;
            Path finished = stopBenchmarkRecording();
            LOGGER.info("[FCR] Benchmark mode finished -> {}", finished);
        }
    }

    public static void onClientStopping() {
        stopBenchmarkRecording();
        autoStopAtNanos = AUTO_STOP_UNSET;
        autoStarted = false;
        lastFrameNanos = 0L;
        FrameSnapshotCache<Map<BlockPos, BlockEntity>, ImmutableMap<BlockPos, BlockEntity>> cache = snapshotCache;
        if (cache != null) {
            cache.clear();
        }
        FcrRuntime.shutdown();
    }

    /**
     * Called when the client joins, leaves or switches a world. Releases native engine scratch and
     * worker state, drops cached snapshots and restarts the auto benchmark flag so no state from
     * the previous world is reused.
     */
    public static void onWorldChanged() {
        FrameSnapshotCache<Map<BlockPos, BlockEntity>, ImmutableMap<BlockPos, BlockEntity>> cache = snapshotCache;
        if (cache != null) {
            cache.clear();
        }
        autoStopAtNanos = AUTO_STOP_UNSET;
        autoStarted = false;
        lastFrameNanos = 0L;
        FcrRuntime.releaseWorldResources();
        FcrRuntime.nextEpoch();
        NativeEngine.pacer().resetCounters();
        LOGGER.info("[FCR] world changed; native engine: {}", NativeEngine.describe());
    }

    /** Re-applies native settings from config after a GUI change. */
    public static void reloadNative() {
        FcrRuntime.reloadNative(LOGGER::info);
    }

    /**
     * Lines for the F3 debug overlay (appended under the vanilla left debug column by
     * {@code FcrDebugOverlayMixin}; vanilla debug text is never replaced or hidden). Shows
     * whether the native primary renderer is actually active — not just the toggle — why not
     * when it refused ownership, native engine state, and chunk-render counters.
     */
    public static java.util.List<String> debugOverlayLines() {
        java.util.List<String> lines = new java.util.ArrayList<>();
        var ownership = FcrRuntime.ownership();
        boolean active = ownership != null && ownership.fcrActive() && NativeEngine.supportsRenderer();
        boolean toggleOn = FcrRuntime.config().primaryRenderer();
        if (active) {
            lines.add("FCR primary: ON (native ABI " + NativeEngine.abiVersion() + ")");
        } else if (toggleOn) {
            lines.add("FCR primary: OFF (refused)");
            String detail = ownership == null ? "" : ownership.detail();
            int cut = detail.indexOf("keeps ownership.");
            String reason = cut >= 0 && cut + 16 < detail.length() ? detail.substring(cut + 16).trim() : detail;
            if (!reason.isEmpty()) {
                lines.add("FCR off reason: " + reason);
            }
        } else {
            lines.add("FCR primary: OFF (toggle OFF)");
        }
        lines.add(NativeEngine.loaded()
                ? "FCR engine: Rust ABI " + NativeEngine.abiVersion() + ", workers "
                        + NativeEngine.activeWorkers() + "/" + NativeEngine.maxWorkers()
                : "FCR engine: Java fallback");
        if (active) {
            lines.add("FCR draws/frame: " + dev.fcr.integration.renderer.FcrNativeRenderer.lastFrameDraws()
                    + ", GPU buffers: " + dev.fcr.integration.renderer.FcrNativeRenderer.gpuBufferCount());
        }
        long compiles = FcrRuntime.counters().get(Counter.COMPILE_TASKS);
        double avgMs = compiles > 0
                ? FcrRuntime.counters().get(Counter.COMPILE_NANOS) / (double) compiles / 1_000_000.0 : 0.0;
        lines.add(String.format(java.util.Locale.ROOT, "FCR compiles: %d (%.2f ms) queue +%d/-%d",
                compiles, avgMs, FcrRuntime.counters().get(Counter.TASKS_ADDED),
                FcrRuntime.counters().get(Counter.TASKS_CANCELLED_DROPPED)));
        var pacer = NativeEngine.pacer();
        lines.add(String.format(java.util.Locale.ROOT,
                "FCR pace: %d/f %.0f KiB skip %d/%d ttv %.2f ms",
                pacer.allowedTasksThisFrame(),
                pacer.uploadBudgetBytesThisFrame() / 1024.0,
                pacer.skippedEmptyCount(),
                pacer.skippedOpaqueCount(),
                pacer.ewmaTimeToVisibleMs()));
        return lines;
    }

    /** Starts writing a benchmark CSV. Returns the file, or null when it could not be created. */
    public static Path startBenchmarkRecording() {
        FcrRuntime.prepLatencies().clear();
        FcrRuntime.queueLatencies().clear();
        Path directory = FcrRuntime.configDir() == null
                ? Path.of("fcr-benchmarks")
                : FcrRuntime.configDir().resolve("fcr").resolve("benchmarks");
        Path file = directory.resolve("fcr-benchmark-" + FILE_STAMP.format(Instant.now()) + ".csv");
        BenchmarkRecorder recorder = FcrRuntime.recorder();
        if (recorder.isActive()) {
            recorder.close();
        }
        FcrRuntime.frameStats().reset();
        return recorder.start(file, FcrRuntime.config().benchmarkSampleFrames()) ? file : null;
    }

    /** Stops the recording. Returns the file that was written, or null when nothing was active. */
    public static Path stopBenchmarkRecording() {
        BenchmarkRecorder recorder = FcrRuntime.recorder();
        if (!recorder.isActive()) {
            return null;
        }
        Path file = recorder.path();
        recorder.close();
        return file;
    }

    private static FrameSnapshotCache<Map<BlockPos, BlockEntity>, ImmutableMap<BlockPos, BlockEntity>> snapshots() {
        FrameSnapshotCache<Map<BlockPos, BlockEntity>, ImmutableMap<BlockPos, BlockEntity>> cache = snapshotCache;
        if (cache != null) {
            return cache;
        }
        synchronized (FcrBridge.class) {
            if (snapshotCache == null) {
                snapshotCache = new FrameSnapshotCache<>(FcrRuntime.config().snapshotCacheSize());
            }
            return snapshotCache;
        }
    }
}
