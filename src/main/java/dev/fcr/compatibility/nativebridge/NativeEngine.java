package dev.fcr.compatibility.nativebridge;

import dev.fcr.core.scheduler.SodiumChunkPacer;
import dev.fcr.core.visibility.VisibilityMaskFlood;
import dev.fcr.nativeengine.NativeBindings;
import dev.fcr.nativeengine.NativeLibraryLoader;
import dev.fcr.nativeengine.NativePlatform;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;

/**
 * Facade over the Rust companion engine with a safe Java fallback. Native code receives only
 * primitive buffers: a 4096-bit opaque map, scheduler arrays, distance keys and index arrays.
 * Any native failure switches to the Java path and records a readable reason.
 *
 * <p>FCR is a Sodium companion. This class no longer exposes mesh, shader, GPU buffer, or renderer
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
    private static int abiVersion;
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
            try {
                NativeLibraryLoader.LoadResult result = NativeLibraryLoader.load(configDir);
                if (!result.loaded()) {
                    unavailable("native library not loaded for " + result.platformId() + ": " + result.detail());
                    return;
                }
                libraryPath = result.detail();
                NativeBindings createdBindings = new NativeBindings();
                int abi = createdBindings.abiVersion();
                if (abi < NativeBindings.MIN_ABI || abi > NativeBindings.SUPPORTED_ABI) {
                    createdBindings.close();
                    unavailable("native ABI " + abi + " is outside supported range " + NativeBindings.MIN_ABI + ".." + NativeBindings.SUPPORTED_ABI);
                    return;
                }
                abiVersion = abi;
                MemorySegment handle = createdBindings.engineCreate(configuredThreads, configuredProfile);
                if (handle == null || handle.address() == 0L) {
                    createdBindings.close();
                    unavailable("native engine handle is null");
                    return;
                }
                // Verify the new handle with real native calls before reporting success.
                int poolWorkers = createdBindings.maxWorkers(handle);
                int activeNow = createdBindings.activeWorkers(handle);
                long bytesNow = createdBindings.nativeBytes(handle);
                if (poolWorkers <= 0) {
                    createdBindings.engineDestroy(handle);
                    createdBindings.close();
                    unavailable("native engine reported a 0 worker pool");
                    return;
                }
                bindings = createdBindings;
                engine = handle;
                available = true;
                status = Status.LOADED;
                detail = "loaded " + platformId + " (ABI " + abi + (createdBindings.supportsMathExtensions() ? ", math" : "")
                        + (createdBindings.supportsPacing() ? ", pacing" : "")
                        + (createdBindings.supportsTranslucentSort() ? ", sorting" : "")
                        + (createdBindings.supportsRedstone() ? ", redstone" : "") + ") from " + result.detail();
            } catch (Throwable error) {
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
        if (available) {
            MemorySegment handle = engine;
            NativeBindings current = bindings;
            if (current != null && handle.address() != 0L) {
                try {
                    return current.visibilityOne(handle, opaqueWords, openCells);
                } catch (Throwable error) {
                    markFailed("native visibility call failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
                }
            }
        }
        return javaScratch.resolve(opaqueWords, openCells);
    }

    /**
     * Lock-free visibility call for Sodium worker threads. The Rust engine is thread-safe and
     * uses per-thread scratch buffers, so concurrent section resolves must not serialize here.
     */
    public static long resolveNativeOnly(long[] opaqueWords, int openCells) {
        NativeBindings current = bindings;
        MemorySegment handle = engine;
        if (!available || current == null || handle.address() == 0L) {
            return -1L;
        }
        try {
            return current.visibilityOne(handle, opaqueWords, openCells);
        } catch (Throwable error) {
            unavailable("native visibility call failed: " + error);
            return -1L;
        }
    }

    /** 1 = submit rebuild, 0 = folded into a recent mark, -1 = native path unavailable. */
    public static int redstoneObserve(long sectionKey, long nowNanos, long windowNanos) {
        NativeBindings current = bindings;
        MemorySegment handle = engine;
        if (!available || current == null || handle.address() == 0L || !current.supportsRedstone()) {
            return -1;
        }
        try {
            return current.redstoneObserve(handle, sectionKey, nowNanos, windowNanos);
        } catch (Throwable error) {
            return -1;
        }
    }

    public static void redstoneReset() {
        NativeBindings current = bindings;
        MemorySegment handle = engine;
        if (!available || current == null || handle.address() == 0L || !current.supportsRedstone()) {
            return;
        }
        try {
            current.redstoneReset(handle);
        } catch (Throwable ignored) {
            // Java coalescer remains available on failure
        }
    }

    /** Returns {seen, coalesced} from the native redstone burst table, or null when unavailable. */
    public static long[] redstoneStats() {
        NativeBindings current = bindings;
        MemorySegment handle = engine;
        if (!available || current == null || handle.address() == 0L || !current.supportsRedstone()) {
            return null;
        }
        try {
            long[] out = new long[2];
            return current.redstoneStats(handle, out) ? out : null;
        } catch (Throwable error) {
            return null;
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

    private static NativeBindings pacingBindings() {
        synchronized (LOCK) {
            if (!available || abiVersion < 3 || bindings == null || !bindings.supportsPacing()) {
                return null;
            }
            return bindings;
        }
    }

    private static MemorySegment rendererEngine() {
        synchronized (LOCK) {
            if (!available || engine == null || engine.address() == 0L) {
                return null;
            }
            return engine;
        }
    }

    public static void schedConfigure(int recompileQuota, double rekeyDistanceBlocks) {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return;
        }
        b.schedConfigure(e, Math.max(0, recompileQuota), rekeyDistanceBlocks);
    }

    public static int schedAdd(long taskId, int x, int y, int z, boolean recompile) {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return -1;
        }
        return b.schedAdd(e, taskId, x, y, z, recompile);
    }

    public static int schedRemove(long taskId) {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.schedRemove(e, taskId);
    }

    public static void schedSetCamera(double x, double y, double z) {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return;
        }
        b.schedSetCamera(e, x, y, z);
    }

    public static long schedPoll() {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return -1L;
        }
        return b.schedPoll(e);
    }

    public static int schedSize() {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.schedSize(e);
    }

    public static int schedClear() {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.schedClear(e);
    }

    public static void schedSetCameraMotion(double x, double y, double z,
                                            double lookX, double lookY, double lookZ,
                                            double velX, double velY, double velZ) {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return;
        }
        try {
            b.schedSetCameraMotion(e, x, y, z, lookX, lookY, lookZ, velX, velY, velZ);
        } catch (Throwable error) {
            markFailed("native camera motion failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
        }
    }

    public static int schedReportFrameTime(double frameMs, double targetFrameMs) {
        PACER.onFrameEnd(frameMs);
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return PACER.allowedTasksThisFrame();
        }
        try {
            return b.schedReportFrameTime(e, frameMs, targetFrameMs);
        } catch (Throwable error) {
            markFailed("native frame time report failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            return PACER.allowedTasksThisFrame();
        }
    }

    public static void schedSetPacingLimits(double targetFrameMs, int maxBatch, int maxUploadBudgetBytes) {
        PACER.configure(targetFrameMs, maxBatch, maxUploadBudgetBytes);
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return;
        }
        try {
            b.schedSetPacingLimits(e, maxBatch, maxUploadBudgetBytes);
        } catch (Throwable error) {
            markFailed("native pacing limits failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
        }
    }

    public static int schedPollBatch(long[] outIds, int[] outRecompile, int maxCount, boolean respectBudget) {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        try {
            return b.schedPollBatch(e, outIds, outRecompile, maxCount, respectBudget);
        } catch (Throwable error) {
            markFailed("native batch poll failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            return 0;
        }
    }

    public static boolean schedStats(NativeBindings.SchedulerStats out) {
        NativeBindings b = pacingBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null || out == null) {
            return false;
        }
        try {
            return b.schedStats(e, out);
        } catch (Throwable error) {
            markFailed("native scheduler stats failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            return false;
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
        NativeBindings b = pacingBindings();
        if (b != null) {
            try {
                int decision = b.sectionShouldSkip(opaqueWords, nonAirBlocks);
                if (decision == 1) {
                    PACER.recordSkippedEmpty();
                } else if (decision == 2) {
                    PACER.recordSkippedOpaque();
                }
                return decision;
            } catch (Throwable error) {
                markFailed("native section skip failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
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
    public static int sortTranslucentQuads(float[] keys, int[] indices, int count) {
        if (!available || abiVersion < 4 || bindings == null || count <= 0) {
            return -1;
        }
        try {
            int processed = bindings.sortTranslucentQuads(keys, indices, count);
            return processed == count ? processed : -1;
        } catch (Throwable error) {
            markFailed("native translucent sort failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            return -1;
        }
    }
}
