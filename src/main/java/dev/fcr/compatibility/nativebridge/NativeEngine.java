package dev.fcr.compatibility.nativebridge;

import dev.fcr.core.scheduler.SodiumChunkPacer;
import dev.fcr.core.visibility.VisibilityMaskFlood;
import dev.fcr.nativeengine.NativeBindings;
import dev.fcr.nativeengine.NativeLibraryLoader;
import dev.fcr.nativeengine.NativePlatform;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;

/**
 * Facade over the Rust native engine with a safe Java fallback. Native code receives only
 * primitive buffers: a 4096-bit opaque map, scheduler arrays, distance keys and index arrays.
 * Any native failure switches to the Java path and records a readable reason.
 *
 * <p>FCR integrates with Sodium. This class no longer exposes mesh, shader, GPU buffer, or renderer
 * draw calls.</p>
 */
public final class NativeEngine {
    public enum Status {
        NOT_INITIALIZED,
        LOADED,
        FALLBACK_JAVA
    }

    private static final Object LOCK = new Object();
    private static final SodiumChunkPacer PACER = new SodiumChunkPacer();
    private static Status status = Status.NOT_INITIALIZED;
    private static String detail = "not initialised";
    private static String platformId = "";
    private static String platformDisplay = "UNKNOWN";
    private static String libraryFileName = "";
    private static String libraryPath = "";
    private static String failureReason = "not initialised";
    private static volatile NativeBindings bindings;
    private static volatile MemorySegment engine = MemorySegment.NULL;
    private static volatile boolean available;
    private static volatile int abiVersion;
    private static int configuredThreads = 1;
    private static int configuredProfile;
    private static int configuredBatch = 16;
    private static long engineGeneration;

    private NativeEngine() {
    }

    /** Loads the native library and creates an engine. Never throws; failures use the Java path. */
    public static void initialize(Path configDir, boolean enabled, int maxThreads, int profileCode, int batchSize) {
        synchronized (LOCK) {
            shutdownLocked();
            configuredThreads = Math.max(1, maxThreads);
            configuredProfile = Math.max(0, Math.min(2, profileCode));
            configuredBatch = Math.max(1, batchSize);
            if (!enabled) {
                unavailable("disabled in config (native.enabled=false)");
                return;
            }
            NativePlatform platform = NativePlatform.current();
            platformId = platform.id();
            platformDisplay = platform.displayName();
            libraryFileName = platform.libraryFileName();
            libraryPath = "";
            NativeBindings createdBindings = null;
            MemorySegment createdHandle = null;
            boolean installed = false;
            try {
                NativeLibraryLoader.LoadResult result = NativeLibraryLoader.load(configDir);
                if (!result.loaded()) {
                    unavailable("native library not loaded for " + result.platformId() + ": " + result.detail());
                    return;
                }
                libraryPath = result.detail();
                createdBindings = new NativeBindings();
                int abi = createdBindings.abiVersion();
                if (abi < NativeBindings.MIN_ABI || abi > NativeBindings.SUPPORTED_ABI) {
                    createdBindings.close();
                    createdBindings = null;
                    unavailable("native ABI " + abi + " is outside supported range " + NativeBindings.MIN_ABI + ".." + NativeBindings.SUPPORTED_ABI);
                    return;
                }
                abiVersion = abi;
                createdHandle = createdBindings.engineCreate(configuredThreads, configuredProfile);
                if (createdHandle == null || createdHandle.address() == 0L) {
                    createdBindings.close();
                    createdBindings = null;
                    unavailable("native engine handle is null");
                    return;
                }
                // Verify the new handle with real native calls before reporting success.
                int poolWorkers = createdBindings.maxWorkers(createdHandle);
                int activeNow = createdBindings.activeWorkers(createdHandle);
                long bytesNow = createdBindings.nativeBytes(createdHandle);
                if (poolWorkers <= 0) {
                    createdBindings.engineDestroy(createdHandle);
                    createdBindings.close();
                    createdBindings = null;
                    createdHandle = null;
                    unavailable("native engine reported a 0 worker pool");
                    return;
                }
                bindings = createdBindings;
                engine = createdHandle;
                available = true;
                installed = true;
                status = Status.LOADED;
                detail = "loaded " + platformId + " (ABI " + abi + (createdBindings.supportsMathExtensions() ? ", math" : "")
                        + (createdBindings.supportsPacing() ? ", pacing" : "")
                        + (createdBindings.supportsTranslucentSort() ? ", sorting" : "")
                        + (createdBindings.supportsRedstone() ? ", redstone" : "") + ") from " + result.detail();
            } catch (Throwable error) {
                // Destroy/close the not-yet-installed locals: unavailable() only closes the
                // static fields (already nulled by shutdownLocked), so without this the new
                // bindings arena, Rust engine and worker threads would leak on every retry.
                if (!installed && createdBindings != null) {
                    if (createdHandle != null && createdHandle.address() != 0L) {
                        try {
                            createdBindings.engineDestroy(createdHandle);
                        } catch (Throwable ignored) {
                            // dropping the handle is still safe
                        }
                    }
                    try {
                        createdBindings.close();
                    } catch (Throwable ignored) {
                        // arena may already be closed
                    }
                }
                unavailable("native init failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            }
        }
    }

    private static void unavailable(String why) {
        available = false;
        abiVersion = 0;
        status = Status.FALLBACK_JAVA;
        detail = why;
        failureReason = why;
        engine = MemorySegment.NULL;
        engineGeneration++;
        closeBindings();
    }

    private static void closeBindings() {
        NativeBindings old = bindings;
        bindings = null;
        if (old != null) {
            try {
                old.close();
            } catch (Throwable ignored) {
                // native memory is reclaimed by the JVM at exit if the arena is busy
            }
        }
    }

    public static boolean loaded() {
        return available;
    }

    public static long engineGeneration() {
        synchronized (LOCK) {
            return engineGeneration;
        }
    }

    public static int abiVersion() {
        synchronized (LOCK) {
            return abiVersion;
        }
    }

    private static boolean supportsMathLocked() {
        return available && abiVersion >= 2 && bindings != null && bindings.supportsMathExtensions();
    }

    public static int frustumTestAabb(float[] matrix, double minX, double minY, double minZ,
                                      double maxX, double maxY, double maxZ,
                                      double camX, double camY, double camZ) {
        synchronized (LOCK) {
            if (!supportsMathLocked()) {
                return Integer.MIN_VALUE;
            }
            try {
                return bindings.frustumTestAabb(engine, matrix, minX, minY, minZ, maxX, maxY, maxZ, camX, camY, camZ);
            } catch (Throwable error) {
                markFailedLocked("native frustum call failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return Integer.MIN_VALUE;
            }
        }
    }

    public static int taskDistances(int[] origins, int count, double camX, double camY, double camZ, double[] out) {
        synchronized (LOCK) {
            if (!supportsMathLocked()) {
                return -1;
            }
            try {
                return bindings.taskDistances(engine, origins, count, camX, camY, camZ, out);
            } catch (Throwable error) {
                markFailedLocked("native task distance call failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return -1;
            }
        }
    }

    public static Status status() {
        synchronized (LOCK) {
            return status;
        }
    }

    public static String detail() {
        synchronized (LOCK) {
            return detail;
        }
    }

    public static String platformDisplay() {
        synchronized (LOCK) {
            return platformDisplay;
        }
    }

    public static String libraryFileName() {
        synchronized (LOCK) {
            return libraryFileName;
        }
    }

    public static String libraryPath() {
        synchronized (LOCK) {
            return libraryPath;
        }
    }

    /** Actual reason the native engine is not in use, or the loaded detail. */
    public static String failureReason() {
        synchronized (LOCK) {
            return available ? "" : failureReason;
        }
    }

    /** True when the native input handles (scheduler batch calls, skip filter) are verified. */
    public static boolean inputPipelineReady() {
        synchronized (LOCK) {
            return available && abiVersion >= 3 && bindings != null && bindings.supportsPacing();
        }
    }

    /** True when the native output handles (visibility mask results) are verified. */
    public static boolean outputPipelineReady() {
        synchronized (LOCK) {
            return available && bindings != null;
        }
    }

    public static String describe() {
        synchronized (LOCK) {
            if (available) {
                return "native Rust engine loaded (" + platformId + "), workers " + safeActiveWorkers() + "/" + safeMaxWorkers()
                        + ", " + safeNativeBytes() / 1024L + " KiB native scratch";
            }
            return "Java fallback: " + detail;
        }
    }

    public static long resolveVisibility(long[] opaqueWords, int openCells, VisibilityMaskFlood.Scratch javaScratch) {
        // The native call runs under LOCK: world-change destroys the Rust engine under the
        // same lock, so capturing the handle lock-free would allow use-after-free calls into
        // freed native memory. The Java fallback below runs outside the lock.
        synchronized (LOCK) {
            if (available && bindings != null && engine.address() != 0L) {
                try {
                    return bindings.visibilityOne(engine, opaqueWords, openCells);
                } catch (Throwable error) {
                    markFailedLocked("native visibility call failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                }
            }
        }
        return javaScratch.resolve(opaqueWords, openCells);
    }

    /**
     * Visibility call for Sodium worker threads. Held under LOCK for the engine lifetime
     * reason above (the call itself is short; the Rust side keeps per-thread scratch).
     */
    public static long resolveNativeOnly(long[] opaqueWords, int openCells) {
        synchronized (LOCK) {
            if (!available || bindings == null || engine.address() == 0L) {
                return -1L;
            }
            try {
                return bindings.visibilityOne(engine, opaqueWords, openCells);
            } catch (Throwable error) {
                markFailedLocked("native visibility call failed: " + error);
                return -1L;
            }
        }
    }

    /** 1 = submit rebuild, 0 = folded into a recent mark, -1 = native path unavailable. */
    public static int redstoneObserve(long sectionKey, long nowNanos, long windowNanos) {
        synchronized (LOCK) {
            if (!available || bindings == null || engine.address() == 0L || !bindings.supportsRedstone()) {
                return -1;
            }
            try {
                return bindings.redstoneObserve(engine, sectionKey, nowNanos, windowNanos);
            } catch (Throwable error) {
                markFailedLocked("native redstone observe failed: " + error);
                return -1;
            }
        }
    }

    public static void redstoneReset() {
        synchronized (LOCK) {
            if (!available || bindings == null || engine.address() == 0L || !bindings.supportsRedstone()) {
                return;
            }
            try {
                bindings.redstoneReset(engine);
            } catch (Throwable error) {
                markFailedLocked("native redstone reset failed: " + error);
            }
        }
    }

    /** Returns {seen, coalesced} from the native redstone burst table, or null when unavailable. */
    public static long[] redstoneStats() {
        synchronized (LOCK) {
            if (!available || bindings == null || engine.address() == 0L || !bindings.supportsRedstone()) {
                return null;
            }
            try {
                long[] out = new long[2];
                return bindings.redstoneStats(engine, out) ? out : null;
            } catch (Throwable error) {
                markFailedLocked("native redstone stats failed: " + error);
                return null;
            }
        }
    }

    public static int resolveVisibilityBatch(long[] opaqueWordsBatch, int[] openCells, long[] out, int count) {
        synchronized (LOCK) {
            if (!available || bindings == null) {
                return -1;
            }
            try {
                int processed = bindings.visibilityBatch(engine, opaqueWordsBatch, openCells, out, count);
                if (processed != count) {
                    String message = bindings.lastError(engine);
                    markFailedLocked("native batch rejected input (" + processed + "/" + count + "): " + message);
                    return -1;
                }
                return processed;
            } catch (Throwable error) {
                markFailedLocked("native batch call failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return -1;
            }
        }
    }

    public static int batchSize() {
        synchronized (LOCK) {
            return configuredBatch;
        }
    }

    public static void setProfile(int profileCode) {
        synchronized (LOCK) {
            configuredProfile = Math.max(0, Math.min(2, profileCode));
            if (available && bindings != null) {
                try {
                    bindings.setProfile(engine, configuredProfile);
                } catch (Throwable error) {
                    markFailedLocked("native setProfile failed: " + error);
                }
            }
        }
    }

    public static void reconfigure(Path configDir, boolean enabled, int maxThreads, int profileCode, int batchSize) {
        synchronized (LOCK) {
            int threads = Math.max(1, maxThreads);
            int profile = Math.max(0, Math.min(2, profileCode));
            int batch = Math.max(1, batchSize);
            if (!enabled) {
                shutdownLocked();
                configuredThreads = threads;
                configuredProfile = profile;
                configuredBatch = batch;
                unavailable("disabled in config (native.enabled=false)");
                return;
            }
            if (available && threads == configuredThreads && bindings != null) {
                configuredProfile = profile;
                configuredBatch = batch;
                try {
                    bindings.setProfile(engine, configuredProfile);
                    detail = "loaded " + platformId + " (reconfigured)";
                } catch (Throwable error) {
                    markFailedLocked("native reconfigure failed: " + error);
                }
                return;
            }
            initialize(configDir, enabled, threads, profile, batch);
        }
    }

    public static void onWorldChanged(Path configDir, boolean enabled, int maxThreads, int profileCode, int batchSize) {
        synchronized (LOCK) {
            if (!enabled || status == Status.FALLBACK_JAVA) {
                if (!enabled) {
                    reconfigure(configDir, false, maxThreads, profileCode, batchSize);
                }
                return;
            }
            initialize(configDir, true, maxThreads, profileCode, batchSize);
        }
    }

    public static void shutdown() {
        synchronized (LOCK) {
            shutdownLocked();
            status = Status.NOT_INITIALIZED;
            detail = "stopped";
        }
    }

    private static void shutdownLocked() {
        if (bindings != null && engine.address() != 0L) {
            try {
                bindings.engineDestroy(engine);
            } catch (Throwable ignored) {
                // dropping the handle is still safe
            }
        }
        available = false;
        engine = MemorySegment.NULL;
        engineGeneration++;
        closeBindings();
    }

    private static void markFailedLocked(String why) {
        if (bindings != null && engine.address() != 0L) {
            try {
                bindings.engineDestroy(engine);
            } catch (Throwable ignored) {
                // the library may already be in a bad state; dropping the handle is safe
            }
        }
        unavailable(why);
    }

    public static boolean hasNativeBindings() {
        synchronized (LOCK) {
            return bindings != null;
        }
    }

    private static void markFailed(String why) {
        synchronized (LOCK) {
            markFailedLocked(why);
        }
    }

    public static int activeWorkers() {
        synchronized (LOCK) {
            return safeActiveWorkers();
        }
    }

    public static int maxWorkers() {
        synchronized (LOCK) {
            return safeMaxWorkers();
        }
    }

    public static int profile() {
        synchronized (LOCK) {
            if (!available || bindings == null) {
                return configuredProfile;
            }
            try {
                return bindings.profile(engine);
            } catch (Throwable ignored) {
                return configuredProfile;
            }
        }
    }

    public static long completedSections() {
        synchronized (LOCK) {
            if (!available || bindings == null) {
                return 0L;
            }
            try {
                return bindings.completedSections(engine);
            } catch (Throwable ignored) {
                return 0L;
            }
        }
    }

    public static long completedBatches() {
        synchronized (LOCK) {
            if (!available || bindings == null) {
                return 0L;
            }
            try {
                return bindings.completedBatches(engine);
            } catch (Throwable ignored) {
                return 0L;
            }
        }
    }

    public static long nativeBytes() {
        synchronized (LOCK) {
            return safeNativeBytes();
        }
    }

    private static int safeActiveWorkers() {
        if (!available || bindings == null) {
            return 0;
        }
        try {
            return bindings.activeWorkers(engine);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int safeMaxWorkers() {
        if (!available || bindings == null) {
            return 0;
        }
        try {
            return bindings.maxWorkers(engine);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static long safeNativeBytes() {
        if (!available || bindings == null) {
            return 0L;
        }
        try {
            return bindings.nativeBytes(engine);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /** Shared lightweight chunk pacer used alongside Sodium (always available, zero native dependency). */
    public static SodiumChunkPacer pacer() {
        return PACER;
    }

    public static boolean supportsPacing() {
        synchronized (LOCK) {
            return available && abiVersion >= 3 && bindings != null && bindings.supportsPacing();
        }
    }

    /** True when the loaded library exports the contiguous translucent quad sorter. */
    public static boolean supportsTranslucentSort() {
        synchronized (LOCK) {
            return available && abiVersion >= 4 && bindings != null && bindings.supportsTranslucentSort();
        }
    }

    public static boolean supportsRedstone() {
        synchronized (LOCK) {
            return available && abiVersion >= 5 && bindings != null && bindings.supportsRedstone();
        }
    }

    /** Caller must hold LOCK. All pacing calls run under LOCK so the engine can never be
     *  destroyed (world change) while a call is in flight on another thread. */
    private static boolean pacingReadyLocked() {
        return available && abiVersion >= 3 && bindings != null && bindings.supportsPacing()
                && engine != null && engine.address() != 0L;
    }

    public static void schedConfigure(int recompileQuota, double rekeyDistanceBlocks) {
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return;
            }
            try {
                bindings.schedConfigure(engine, Math.max(0, recompileQuota), rekeyDistanceBlocks);
            } catch (Throwable error) {
                markFailedLocked("native sched configure failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            }
        }
    }

    public static int schedAdd(long taskId, int x, int y, int z, boolean recompile) {
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return -1;
            }
            try {
                return bindings.schedAdd(engine, taskId, x, y, z, recompile);
            } catch (Throwable error) {
                markFailedLocked("native sched add failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return -1;
            }
        }
    }

    public static int schedRemove(long taskId) {
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return 0;
            }
            try {
                return bindings.schedRemove(engine, taskId);
            } catch (Throwable error) {
                markFailedLocked("native sched remove failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return 0;
            }
        }
    }

    public static void schedSetCamera(double x, double y, double z) {
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return;
            }
            try {
                bindings.schedSetCamera(engine, x, y, z);
            } catch (Throwable error) {
                markFailedLocked("native sched set camera failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            }
        }
    }

    public static long schedPoll() {
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return -1L;
            }
            try {
                return bindings.schedPoll(engine);
            } catch (Throwable error) {
                markFailedLocked("native sched poll failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return -1L;
            }
        }
    }

    public static int schedSize() {
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return 0;
            }
            try {
                return bindings.schedSize(engine);
            } catch (Throwable error) {
                markFailedLocked("native sched size failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return 0;
            }
        }
    }

    public static int schedClear() {
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return 0;
            }
            try {
                return bindings.schedClear(engine);
            } catch (Throwable error) {
                markFailedLocked("native sched clear failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return 0;
            }
        }
    }

    public static void schedSetCameraMotion(double x, double y, double z,
                                            double lookX, double lookY, double lookZ,
                                            double velX, double velY, double velZ) {
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return;
            }
            try {
                bindings.schedSetCameraMotion(engine, x, y, z, lookX, lookY, lookZ, velX, velY, velZ);
            } catch (Throwable error) {
                markFailedLocked("native camera motion failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            }
        }
    }

    public static int schedReportFrameTime(double frameMs, double targetFrameMs) {
        PACER.onFrameEnd(frameMs);
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return PACER.allowedTasksThisFrame();
            }
            try {
                return bindings.schedReportFrameTime(engine, frameMs, targetFrameMs);
            } catch (Throwable error) {
                markFailedLocked("native frame time report failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return PACER.allowedTasksThisFrame();
            }
        }
    }

    public static void schedSetPacingLimits(double targetFrameMs, int maxBatch, int maxUploadBudgetBytes) {
        PACER.configure(targetFrameMs, maxBatch, maxUploadBudgetBytes);
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return;
            }
            try {
                bindings.schedSetPacingLimits(engine, maxBatch, maxUploadBudgetBytes);
            } catch (Throwable error) {
                markFailedLocked("native pacing limits failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            }
        }
    }

    public static int schedPollBatch(long[] outIds, int[] outRecompile, int maxCount, boolean respectBudget) {
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return 0;
            }
            try {
                return bindings.schedPollBatch(engine, outIds, outRecompile, maxCount, respectBudget);
            } catch (Throwable error) {
                markFailedLocked("native batch poll failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return 0;
            }
        }
    }

    public static boolean schedStats(NativeBindings.SchedulerStats out) {
        if (out == null) {
            return false;
        }
        synchronized (LOCK) {
            if (!pacingReadyLocked()) {
                return false;
            }
            try {
                return bindings.schedStats(engine, out);
            } catch (Throwable error) {
                markFailedLocked("native scheduler stats failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return false;
            }
        }
    }

    /**
     * Pre-filters empty or fully opaque sections before meshing/uploading.
     * @return 0 = needs meshing, 1 = skip empty, 2 = skip fully opaque
     */
    public static int sectionShouldSkip(long[] opaqueWords, int nonAirBlocks) {
        if (nonAirBlocks == 0) {
            PACER.recordSkippedEmpty();
            return 1;
        }
        synchronized (LOCK) {
            if (pacingReadyLocked()) {
                try {
                    int decision = bindings.sectionShouldSkip(opaqueWords, nonAirBlocks);
                    if (decision == 1) {
                        PACER.recordSkippedEmpty();
                    } else if (decision == 2) {
                        PACER.recordSkippedOpaque();
                    }
                    return decision;
                } catch (Throwable error) {
                    markFailedLocked("native section skip failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                }
            }
        }
        if (opaqueWords != null && opaqueWords.length >= 64) {
            boolean allOpaque = true;
            for (int i = 0; i < 64; i++) {
                if (opaqueWords[i] != -1L) {
                    allOpaque = false;
                    break;
                }
            }
            if (allOpaque) {
                PACER.recordSkippedOpaque();
                return 2;
            }
        }
        return 0;
    }

    /**
     * Rust contiguous translucent quad-index sort (far to near). Returns the number of sorted
     * indices, or -1 when the native sorter is unavailable (caller keeps Sodium's Java sorter).
     */
    // ---------------------------------------------------------------------------------------
    // FACP (ABI 6): Rust chunk-generation execution scheduler facade
    // ---------------------------------------------------------------------------------------

    /** True when the loaded library exports the FACP generation scheduler. */
    public static boolean supportsFacp() {
        synchronized (LOCK) {
            return available && abiVersion >= 6 && bindings != null && bindings.supportsFacp();
        }
    }

    /**
     * Recommended dispatcher in-flight cap from the Rust policy (identical Java mirror when
     * the native library/symbols are unavailable, so behavior is stable either way).
     */
    public static int facpRecommendCap(int cores, int profileCode, double frameMs) {
        synchronized (LOCK) {
            if (available && bindings != null && bindings.supportsFacp()) {
                try {
                    return Math.max(1, bindings.facpRecommendCap(Math.max(1, cores), profileCode, frameMs));
                } catch (Throwable error) {
                    markFailedLocked("native facp recommend cap failed: " + error);
                }
            }
        }
        int safeCores = Math.max(1, cores);
        int workers = switch (profileCode) {
            case 2 -> 1;
            case 1 -> safeCores;
            default -> Math.max(1, safeCores - Math.max(1, safeCores / 4));
        };
        int cap = Math.max(4, Math.min(256, workers * 8));
        double ratio = frameMs > 0 ? frameMs / 16.0 : 0.5;
        if (ratio >= 1.15) {
            cap = Math.max(1, cap / 4);
        } else if (ratio >= 0.85) {
            cap = Math.max(1, cap / 2);
        } else if (ratio >= 0.65) {
            cap = Math.max(1, cap * 3 / 4);
        }
        return cap;
    }

    public static void facpConfigure(int maxInFlightCap) {
        synchronized (LOCK) {
            if (!available || bindings == null || !bindings.supportsFacp()) {
                return;
            }
            try {
                bindings.facpConfigure(engine, maxInFlightCap);
            } catch (Throwable error) {
                markFailedLocked("native facp configure failed: " + error);
            }
        }
    }

    public static void facpReset() {
        synchronized (LOCK) {
            if (!available || bindings == null || !bindings.supportsFacp()) {
                return;
            }
            try {
                bindings.facpReset(engine);
            } catch (Throwable error) {
                markFailedLocked("native facp reset failed: " + error);
            }
        }
    }

    public static void facpSetPlayer(double x, double z, double vx, double vz) {
        synchronized (LOCK) {
            if (!available || bindings == null || !bindings.supportsFacp()) {
                return;
            }
            try {
                bindings.facpSetPlayer(engine, x, z, vx, vz);
            } catch (Throwable error) {
                markFailedLocked("native facp set player failed: " + error);
            }
        }
    }

    /** Submits candidate intents; returns accepted count, or -1 when FACP is unavailable. */
    public static int facpSubmit(long[] packedPositions, int[] stages, int[] ticketLevels) {
        synchronized (LOCK) {
            if (!available || bindings == null || !bindings.supportsFacp()) {
                return -1;
            }
            try {
                return bindings.facpSubmit(engine, packedPositions, stages, ticketLevels);
            } catch (Throwable error) {
                markFailedLocked("native facp submit failed: " + error);
                return -1;
            }
        }
    }

    /** Polls best-scoring intents; returns written count, or -1 when FACP is unavailable. */
    public static int facpPoll(long[] outPositions, int[] outStages, int maxCount) {
        synchronized (LOCK) {
            if (!available || bindings == null || !bindings.supportsFacp()) {
                return -1;
            }
            try {
                return bindings.facpPoll(engine, outPositions, outStages, maxCount);
            } catch (Throwable error) {
                markFailedLocked("native facp poll failed: " + error);
                return -1;
            }
        }
    }

    public static void facpReportFrame(double frameMs) {
        synchronized (LOCK) {
            if (!available || bindings == null || !bindings.supportsFacp()) {
                return;
            }
            try {
                bindings.facpReportFrame(engine, frameMs);
            } catch (Throwable error) {
                markFailedLocked("native facp report frame failed: " + error);
            }
        }
    }

    /** Returns [queued, submitted, deduped, polled, stale_dropped, rejected], or null. */
    public static long[] facpStats() {
        synchronized (LOCK) {
            if (!available || bindings == null || !bindings.supportsFacp()) {
                return null;
            }
            try {
                long[] out = new long[6];
                return bindings.facpStats(engine, out) ? out : null;
            } catch (Throwable error) {
                markFailedLocked("native facp stats failed: " + error);
                return null;
            }
        }
    }

    public static int sortTranslucentQuads(float[] keys, int[] indices, int count) {
        synchronized (LOCK) {
            if (!available || abiVersion < 4 || bindings == null || engine == null || engine.address() == 0L || count <= 0) {
                return -1;
            }
            try {
                int processed = bindings.sortTranslucentQuads(keys, indices, count);
                return processed == count ? processed : -1;
            } catch (Throwable error) {
                markFailedLocked("native translucent sort failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                return -1;
            }
        }
    }
}
