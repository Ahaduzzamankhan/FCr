package dev.fcr.integration.fabric;

import com.google.common.collect.ImmutableMap;
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.worldgen.FacpIsolationState;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.worldgen.FacpSubmitBuffer;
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
    private static long lastDiagnosticsProcessed = 0L;
    private static long lastDiagnosticsCompileNanos = 0L;

    private FcrBridge() {
    }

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

    public static void beginRegionEpoch() {
        snapshots().beginEpoch(FcrRuntime.nextEpoch());
    }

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

    public static void recordCompile(long startNanos) {
        long elapsed = System.nanoTime() - startNanos;
        if (elapsed <= 0L) {
            return;
        }
        FcrRuntime.counters().increment(Counter.COMPILE_TASKS);
        FcrRuntime.counters().add(Counter.COMPILE_NANOS, elapsed);
        FcrRuntime.prepLatencies().record(elapsed);
    }

    private static final Object VIEW_AHEAD_LOCK = new Object();
    private static final Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, java.util.Set<Long>> VIEW_AHEAD_FORCED = new java.util.HashMap<>();
    private static long viewAheadNextScanNanos;
    private static long viewAheadReadyAtNanos;
    private static volatile java.lang.reflect.Method facpLookMethod;

    private static volatile java.lang.reflect.Method facpPositionMethod;
    private static volatile java.lang.reflect.Method facpVelocityMethod;
    private static volatile java.lang.reflect.Field facpXField;
    private static volatile java.lang.reflect.Field facpZField;

    private static void facpReportPlayer(Object player) {
        try {
            if (facpPositionMethod == null || facpVelocityMethod == null || facpXField == null || facpZField == null) {
                synchronized (FcrBridge.class) {
                    if (facpPositionMethod == null) {
                        java.lang.Class<?> cls = player.getClass();
                        facpPositionMethod = cls.getMethod("position");
                        facpVelocityMethod = cls.getMethod("getDeltaMovement");
                        java.lang.Class<?> vec = facpPositionMethod.getReturnType();
                        facpXField = vec.getField("x");
                        facpZField = vec.getField("z");
                    }
                }
            }
            Object pos = facpPositionMethod.invoke(player);
            Object vel = facpVelocityMethod.invoke(player);
            double x = facpXField.getDouble(pos);
            double z = facpZField.getDouble(pos);
            double vx = facpXField.getDouble(vel);
            double vz = facpZField.getDouble(vel);
            NativeEngine.facpSetPlayer(x, z, vx, vz);
        } catch (Throwable ignored) {
        }
    }

    private static void scheduleForcedRelease(net.minecraft.server.MinecraftServer server,
            Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, java.util.Set<Long>> release) {
        if (release.isEmpty()) {
            return;
        }
        server.execute(() -> {
            for (Map.Entry<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, java.util.Set<Long>> entry : release.entrySet()) {
                try {
                    net.minecraft.server.level.ServerLevel level = server.getLevel(entry.getKey());
                    if (level == null) {
                        continue;
                    }
                    net.minecraft.server.level.ServerChunkCache source = level.getChunkSource();
                    for (long key : entry.getValue()) {
                        try {
                            source.updateChunkForced(new net.minecraft.world.level.ChunkPos(
                                    net.minecraft.world.level.ChunkPos.getX(key),
                                    net.minecraft.world.level.ChunkPos.getZ(key)), false);
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void releaseViewAhead(Minecraft client) {
        viewAheadReadyAtNanos = 0L;
        viewAheadNextScanNanos = 0L;
        Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, java.util.Set<Long>> release = new java.util.HashMap<>();
        synchronized (VIEW_AHEAD_LOCK) {
            if (VIEW_AHEAD_FORCED.isEmpty()) {
                return;
            }
            for (Map.Entry<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, java.util.Set<Long>> entry : VIEW_AHEAD_FORCED.entrySet()) {
                release.put(entry.getKey(), new java.util.HashSet<>(entry.getValue()));
            }
            VIEW_AHEAD_FORCED.clear();
        }
        try {
            Object serverObj = client.getSingleplayerServer();
            if (serverObj != null) {
                scheduleForcedRelease((net.minecraft.server.MinecraftServer) serverObj, release);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int isolationTickCounter;
    private static long isolationJoinAtNanos;

    private static void adjustGenerationIsolation(Minecraft client) {
        try {
            if (client == null || client.level == null || client.player == null) {
                isolationJoinAtNanos = 0L;
                FacpIsolationState.setIsolationCap(Integer.MAX_VALUE);
                return;
            }
            long now = System.nanoTime();
            if (isolationJoinAtNanos == 0L) {
                isolationJoinAtNanos = now;
            }
            if (now - isolationJoinAtNanos < 15_000_000_000L) {
                FacpIsolationState.setIsolationCap(Integer.MAX_VALUE);
                return;
            }
            if ((++isolationTickCounter % 20) != 0) {
                return;
            }
            int vanillaCap = FacpIsolationState.vanillaCap();
            if (vanillaCap < 1) {
                return;
            }
            if (!FcrRuntime.config().getBoolean("optimization.generation.isolation", true)) {
                FacpIsolationState.setIsolationCap(Integer.MAX_VALUE);
                return;
            }
            double ratio = NativeEngine.pacer().ewmaFrameMs() / 16.666;
            int cap;
            if (ratio >= 2.0) {
                cap = Math.max(2, vanillaCap / 2);
            } else if (ratio >= 1.3) {
                cap = Math.max(2, (vanillaCap * 3) / 4);
            } else {
                cap = vanillaCap;
            }
            FacpIsolationState.setIsolationCap(cap);
        } catch (Throwable ignored) {
        }
    }

    private static void updateViewAhead(Minecraft client) {
        try {
            Object serverObj = client.getSingleplayerServer();
            if (serverObj == null || client.player == null || client.level == null) {
                releaseViewAhead(client);
                return;
            }
            dev.fcr.config.FcrConfig cfg = FcrRuntime.config();
            dev.fcr.config.GenerationLoadingMode mode = cfg.loadingMode();
            if (mode == dev.fcr.config.GenerationLoadingMode.CLASSIC) {
                releaseViewAhead(client);
                return;
            }
            long now = System.nanoTime();
            if (viewAheadReadyAtNanos == 0L) {
                viewAheadReadyAtNanos = now + 1_500_000_000L;
                viewAheadNextScanNanos = viewAheadReadyAtNanos;
                return;
            }
            if (now < viewAheadReadyAtNanos || now < viewAheadNextScanNanos) {
                return;
            }
            boolean surroundedMode = mode == dev.fcr.config.GenerationLoadingMode.SURROUNDED;
            viewAheadNextScanNanos = now + (surroundedMode ? 250_000_000L : 500_000_000L);
            if (NativeEngine.loaded() && NativeEngine.pacer().ewmaFrameMs() > 100.0) {
                return;
            }
            facpReportPlayer(client.player);
            if (facpPositionMethod == null || facpVelocityMethod == null || facpXField == null || facpZField == null) {
                return;
            }
            Object player = client.player;
            Object posObj = facpPositionMethod.invoke(player);
            double px = facpXField.getDouble(posObj);
            double pz = facpZField.getDouble(posObj);
            Object velObj = facpVelocityMethod.invoke(player);
            double vx = facpXField.getDouble(velObj);
            double vz = facpZField.getDouble(velObj);
            double lookX = vx;
            double lookZ = vz;
            try {
                if (facpLookMethod == null) {
                    facpLookMethod = player.getClass().getMethod("getViewVector", float.class);
                }
                Object lookObj = facpLookMethod.invoke(player, 1.0f);
                lookX = facpXField.getDouble(lookObj);
                lookZ = facpZField.getDouble(lookObj);
            } catch (Throwable ignored) {
            }
            double lookLen = Math.hypot(lookX, lookZ);
            if (lookLen < 0.01) {
                lookX = 0.0;
                lookZ = 1.0;
            } else {
                lookX /= lookLen;
                lookZ /= lookLen;
            }
            int renderDist = Math.max(2, Math.min(32, client.options.getEffectiveRenderDistance()));
            int ahead = Math.max(0, Math.min(16, cfg.getInt("optimization.generation.viewAheadDistance", 6)));
            boolean surrounded = mode == dev.fcr.config.GenerationLoadingMode.SURROUNDED;
            int budget = Math.max(1, Math.min(64, cfg.getInt("optimization.generation.viewAheadBudget", 8)));
            if (surrounded) {
                budget = Math.max(budget, 16);
            }
            int playerCx = (int) Math.floor(px) >> 4;
            int playerCz = (int) Math.floor(pz) >> 4;
            int radius = renderDist + ahead;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension = client.level.dimension();
            net.minecraft.server.MinecraftServer server = (net.minecraft.server.MinecraftServer) serverObj;
            Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, java.util.Set<Long>> stale = new java.util.HashMap<>();
            java.util.Set<Long> owned;
            synchronized (VIEW_AHEAD_LOCK) {
                var iterator = VIEW_AHEAD_FORCED.entrySet().iterator();
                while (iterator.hasNext()) {
                    var entry = iterator.next();
                    if (!entry.getKey().equals(dimension)) {
                        stale.put(entry.getKey(), new java.util.HashSet<>(entry.getValue()));
                        iterator.remove();
                    }
                }
                java.util.Set<Long> current = VIEW_AHEAD_FORCED.get(dimension);
                owned = current == null ? new java.util.HashSet<>() : new java.util.HashSet<>(current);
            }
            scheduleForcedRelease(server, stale);
            record Scored(long key, double score, double distSq) {
            }
            java.util.List<Scored> candidates = new java.util.ArrayList<>();
            double maxDist = radius * 16.0;
            double maxDistSq = maxDist * maxDist;
            for (int cx = playerCx - radius; cx <= playerCx + radius; cx++) {
                for (int cz = playerCz - radius; cz <= playerCz + radius; cz++) {
                    long key = net.minecraft.world.level.ChunkPos.pack(cx, cz);
                    if (owned.contains(key)) {
                        continue;
                    }
                    int offX = cx - playerCx;
                    int offZ = cz - playerCz;
                    if (Math.max(Math.abs(offX), Math.abs(offZ)) <= renderDist) {
                        continue;
                    }
                    double wx = cx * 16.0 + 8.0 - px;
                    double wz = cz * 16.0 + 8.0 - pz;
                    double distSq = wx * wx + wz * wz;
                    if (distSq > maxDistSq) {
                        continue;
                    }
                    double len = Math.sqrt(distSq);
                    double dot = len < 0.01 ? 1.0 : (wx * lookX + wz * lookZ) / len;
                    if (!surrounded && dot < -0.25) {
                        continue;
                    }
                    double score = surrounded ? -distSq : dot;
                    candidates.add(new Scored(key, score, distSq));
                }
            }
            candidates.sort(java.util.Comparator
                    .<Scored>comparingDouble(s -> -s.score())
                    .thenComparingDouble(Scored::distSq));
            java.util.List<Long> toRelease = new java.util.ArrayList<>();
            for (long key : owned) {
                double dx = net.minecraft.world.level.ChunkPos.getX(key) - playerCx;
                double dz = net.minecraft.world.level.ChunkPos.getZ(key) - playerCz;
                if (dx * dx + dz * dz > (double) radius * radius) {
                    toRelease.add(key);
                }
            }
            int maxForced = Math.max(64, Math.min(512, radius * 8));
            int room = Math.max(0, maxForced - (owned.size() - toRelease.size()));
            java.util.List<Long> toForce = new java.util.ArrayList<>();
            for (Scored scored : candidates) {
                if (toForce.size() >= budget || toForce.size() >= room) {
                    break;
                }
                toForce.add(scored.key());
            }
            if (toForce.isEmpty() && toRelease.isEmpty()) {
                return;
            }
            final java.util.List<Long> releaseKeys = toRelease;
            final java.util.List<Long> forceKeys = toForce;
            server.execute(() -> {
                try {
                    net.minecraft.server.level.ServerLevel level = server.getLevel(dimension);
                    if (level == null) {
                        return;
                    }
                    net.minecraft.server.level.ServerChunkCache source = level.getChunkSource();
                    for (long key : releaseKeys) {
                        try {
                            source.updateChunkForced(new net.minecraft.world.level.ChunkPos(
                                    net.minecraft.world.level.ChunkPos.getX(key),
                                    net.minecraft.world.level.ChunkPos.getZ(key)), false);
                            synchronized (VIEW_AHEAD_LOCK) {
                                java.util.Set<Long> current = VIEW_AHEAD_FORCED.get(dimension);
                                if (current != null) {
                                    current.remove(key);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    for (long key : forceKeys) {
                        try {
                            if (source.updateChunkForced(new net.minecraft.world.level.ChunkPos(
                                    net.minecraft.world.level.ChunkPos.getX(key),
                                    net.minecraft.world.level.ChunkPos.getZ(key)), true)) {
                                synchronized (VIEW_AHEAD_LOCK) {
                                    VIEW_AHEAD_FORCED.computeIfAbsent(dimension, k -> new java.util.HashSet<>()).add(key);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    public static void onClientTick(Minecraft client) {
        if (FcrRuntime.active(OptimizationModule.FACP_GENERATION)
                && !FabricBootstrap.c2meLoaded()) {
            try {
                Object player = client.player;
                if (player != null) {
                    facpReportPlayer(player);
                }
                NativeEngine.facpReportFrame(lastFrameNanos > 0
                        ? (System.nanoTime() - lastFrameNanos) / 1_000_000.0
                        : 16.0);
                FacpSubmitBuffer.flush();
            } catch (Throwable ignored) {
            }
        } else {
            FacpSubmitBuffer.clear();
        }
        updateViewAhead(client);
        adjustGenerationIsolation(client);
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
        }
    }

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
        long deltaProcessed = processed - lastDiagnosticsProcessed;
        long deltaNanos = compileNanos - lastDiagnosticsCompileNanos;
        double averageMs = deltaProcessed > 0 && deltaNanos >= 0
                ? deltaNanos / (double) deltaProcessed / 1_000_000.0
                : (processed > 0 ? compileNanos / (double) processed / 1_000_000.0 : 0.0);
        lastDiagnosticsProcessed = processed;
        lastDiagnosticsCompileNanos = compileNanos;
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
        try {
            releaseViewAhead(Minecraft.getInstance());
        } catch (Throwable ignored) {
        }
        stopBenchmarkRecording();
        FacpSubmitBuffer.clear();
        autoStopAtNanos = AUTO_STOP_UNSET;
        autoStarted = false;
        lastFrameNanos = 0L;
        nextDiagnosticsNanos = 0L;
        lastDiagnosticsSubmitted = -1L;
        lastDiagnosticsProcessed = 0L;
        lastDiagnosticsCompileNanos = 0L;
        FrameSnapshotCache<Map<BlockPos, BlockEntity>, ImmutableMap<BlockPos, BlockEntity>> cache = snapshotCache;
        if (cache != null) {
            cache.clear();
        }
        FcrRuntime.shutdown();
    }

    public static void onWorldChanged() {
        try {
            releaseViewAhead(Minecraft.getInstance());
        } catch (Throwable ignored) {
        }
        FrameSnapshotCache<Map<BlockPos, BlockEntity>, ImmutableMap<BlockPos, BlockEntity>> cache = snapshotCache;
        if (cache != null) {
            cache.clear();
        }
        autoStopAtNanos = AUTO_STOP_UNSET;
        autoStarted = false;
        lastFrameNanos = 0L;
        nextDiagnosticsNanos = 0L;
        lastDiagnosticsSubmitted = -1L;
        lastDiagnosticsProcessed = 0L;
        lastDiagnosticsCompileNanos = 0L;
        long genBefore = NativeEngine.engineGeneration();
        FacpSubmitBuffer.clear();
        FcrRuntime.releaseWorldResources();
        FcrRuntime.nextEpoch();
        NativeEngine.pacer().resetCounters();
        NativeEngine.redstoneReset();
        NativeEngine.facpReset();
        boolean restarted = NativeEngine.engineGeneration() != genBefore;
        LOGGER.info("[FCR] world changed ({}); native engine: {}",
                restarted ? "engine restarted" : "engine kept warm", NativeEngine.describe());
    }

    public static void reloadNative() {
        FcrRuntime.reloadNative(LOGGER::info);
    }

    public static java.util.List<String> debugOverlayLines() {
        var pacer = NativeEngine.pacer();
        String backend = NativeEngine.loaded()
                ? "Native " + NativeEngine.activeWorkers() + "/" + NativeEngine.maxWorkers()
                : "Java fallback";
        boolean facpActive = FcrRuntime.active(OptimizationModule.FACP_GENERATION)
                && !FabricBootstrap.c2meLoaded()
                && NativeEngine.supportsFacp();
        long[] facpStats = facpActive ? NativeEngine.facpStats() : null;
        if (facpStats != null) {
            return java.util.List.of(
                    "FCR: " + backend + ", batch " + pacer.allowedTasksThisFrame() + "/f",
                    String.format(java.util.Locale.ROOT, "FCR prep %.2f ms, skip opaque %d, folded %d",
                            pacer.ewmaTimeToVisibleMs(), pacer.skippedOpaqueCount(),
                            FcrRuntime.counters().get(Counter.REDSTONE_COALESCED)),
                    String.format(java.util.Locale.ROOT, "FACP: sub=%d q=%d p=%d dedup=%d stale=%d reject=%d",
                            facpStats[1], facpStats[0], facpStats[3], facpStats[2], facpStats[4], facpStats[5]));
        }
        return java.util.List.of(
                "FCR: " + backend + ", batch " + pacer.allowedTasksThisFrame() + "/f",
                String.format(java.util.Locale.ROOT, "FCR prep %.2f ms, skip opaque %d, folded %d",
                        pacer.ewmaTimeToVisibleMs(), pacer.skippedOpaqueCount(),
                        FcrRuntime.counters().get(Counter.REDSTONE_COALESCED)));
    }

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
