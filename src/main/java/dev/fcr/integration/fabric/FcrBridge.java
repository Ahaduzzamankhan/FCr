package dev.fcr.integration.fabric;

import com.google.common.collect.ImmutableMap;
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.memory.FrameSnapshotCache;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.BenchmarkRecorder;
import dev.fcr.core.profiling.BenchmarkRecorder.SampleExtras;
import dev.fcr.core.profiling.Counter;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/** Thin bridge between mixin hooks and the Fabric-free core. Every hook falls back to vanilla on error. */
public final class FcrBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("FCR");
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC);
    private static final long AUTO_STOP_UNSET = Long.MIN_VALUE;

    private static volatile FrameSnapshotCache<Map<BlockPos, BlockEntity>, ImmutableMap<BlockPos, BlockEntity>> snapshotCache;
    private static final long DIAGNOSTICS_INTERVAL_NANOS = 30_000_000_000L;
    private static long lastFrameNanos;
    private static long autoStopAtNanos = AUTO_STOP_UNSET;
    private static boolean autoStarted;
    private static long nextDiagnosticsNanos;
    private static long lastDiagnosticsSubmitted = -1L;

    private FcrBridge() {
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
        if (FcrRuntime.recorder().isActive()) {
            SampleExtras extras = new SampleExtras(FcrRuntime.prepLatencies(), FcrRuntime.queueLatencies(),
                    FcrRuntime.cpuSampler()::processCpuNanos, NativeEngine::nativeBytes, null);
            FcrRuntime.recorder().onFrame(delta, FcrRuntime.frameStats(), FcrRuntime.gcStats(),
                    FcrRuntime.counters(), extras);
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
        // FACP is exercised only by the thin player/frame update bridge: Rust owns score,
        // queue, dedup, player look-ahead and adaptive in-flight decisions. Java only samples
        // primitive player position/velocity and frame time.
        if (FcrRuntime.active(OptimizationModule.FACP_GENERATION)
                && !FabricBootstrap.c2meLoaded()) {
            try {
                if (client.player != null) {
                    var pos = client.player.position();
                    var vel = client.player.getDeltaMovement();
                    NativeEngine.facpSetPlayer(pos.x, pos.z, vel.x, vel.z);
                }
                NativeEngine.facpReportFrame(lastFrameNanos > 0
                        ? (System.nanoTime() - lastFrameNanos) / 1_000_000.0
                        : 16.0);
            } catch (Throwable ignored) {
                // FACP is always optional; it must never affect vanilla generation or the tick loop.
            }
        }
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
        try {
            maybeLogDiagnostics();
        } catch (Throwable ignored) {
            // Diagnostics logging must never throw out of the client tick handler.
        }
    }

    /**
     * Periodic runtime metrics while chunk work is active. Logs at most once per 30 s and only
     * when new chunk tasks arrived since the last report, so idle play stays silent.
     */
    private static void maybeLogDiagnostics() {
        long now = System.nanoTime();
        if (now < nextDiagnosticsNanos) {
            return;
        }
        nextDiagnosticsNanos = now + DIAGNOSTICS_INTERVAL_NANOS;
        long submitted = FcrRuntime.counters().get(Counter.TASKS_ADDED);
        if (submitted == lastDiagnosticsSubmitted) {
            return;
        }
        lastDiagnosticsSubmitted = submitted;
        long processed = FcrRuntime.counters().get(Counter.COMPILE_TASKS);
        long compileNanos = FcrRuntime.counters().get(Counter.COMPILE_NANOS);
        double averageMs = processed > 0 ? compileNanos / (double) processed / 1_000_000.0 : 0.0;
        int pending = NativeEngine.loaded() ? NativeEngine.schedSize() : 0;
        int activeWorkers = NativeEngine.loaded() ? NativeEngine.activeWorkers() : 0;
        long delivered = FcrRuntime.counters().get(Counter.NATIVE_VISIBILITY);
        LOGGER.info("[CFR] Chunks submitted: {}", submitted);
        LOGGER.info("[CFR] Chunks processed: {}", processed);
        LOGGER.info("[CFR] Chunks delivered: {}", delivered);
        LOGGER.info("[CFR] Pending jobs: {}", pending);
        LOGGER.info("[CFR] Active workers: {}", activeWorkers);
        LOGGER.info("[CFR] Average processing time: {} ms", String.format(java.util.Locale.ROOT, "%.3f", averageMs));
        LOGGER.info("[CFR] Stale results discarded: 0 (synchronous calls; no async result queue)");
    }

    public static void onClientStopping() {
        stopBenchmarkRecording();
        autoStopAtNanos = AUTO_STOP_UNSET;
        autoStarted = false;
        lastFrameNanos = 0L;
        nextDiagnosticsNanos = 0L;
        lastDiagnosticsSubmitted = -1L;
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
        nextDiagnosticsNanos = 0L;
        lastDiagnosticsSubmitted = -1L;
        FcrRuntime.releaseWorldResources();
        FcrRuntime.nextEpoch();
        NativeEngine.pacer().resetCounters();
        NativeEngine.redstoneReset();
        NativeEngine.facpReset();
        LOGGER.info("[FCR] world changed; native engine: {}", NativeEngine.describe());
    }

    /** Re-applies native settings from config after a GUI change. */
    public static void reloadNative() {
        FcrRuntime.reloadNative(LOGGER::info);
    }

    /**
     * Minimal optional lines for the F3 debug overlay. Vanilla F3 text is never replaced or hidden.
     */
    public static java.util.List<String> debugOverlayLines() {
        var pacer = NativeEngine.pacer();
        String backend = NativeEngine.loaded()
                ? "Native " + NativeEngine.activeWorkers() + "/" + NativeEngine.maxWorkers()
                : "Java fallback";
        long[] facpStats = NativeEngine.facpStats();
        if (facpStats != null) {
            return java.util.List.of(
                    "FCR: " + backend + ", batch " + pacer.allowedTasksThisFrame() + "/f",
                    String.format(java.util.Locale.ROOT, "FCR prep %.2f ms, skip opaque %d, folded %d",
                            pacer.ewmaTimeToVisibleMs(), pacer.skippedOpaqueCount(),
                            FcrRuntime.counters().get(Counter.REDSTONE_COALESCED)),
                    String.format(java.util.Locale.ROOT, "FACP: q=%d p=%d dedup=%d stale=%d reject=%d",
                            facpStats[0], facpStats[3], facpStats[2], facpStats[4], facpStats[5]));
        }
        return java.util.List.of(
                "FCR: " + backend + ", batch " + pacer.allowedTasksThisFrame() + "/f",
                String.format(java.util.Locale.ROOT, "FCR prep %.2f ms, skip opaque %d, folded %d",
                        pacer.ewmaTimeToVisibleMs(), pacer.skippedOpaqueCount(),
                        FcrRuntime.counters().get(Counter.REDSTONE_COALESCED)));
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
        return recorder.start(file, FcrRuntime.config().benchmarkSampleFrames(),
                FcrRuntime.counters(), FcrRuntime.gcStats()) ? file : null;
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
                snapshotCache = new FrameSnapshotCache<>(FcrRuntime.config().effectiveSnapshotCacheSize());
            }
            return snapshotCache;
        }
    }
}
