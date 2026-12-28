package dev.fcr.compatibility.nativebridge;

import dev.fcr.core.scheduler.SodiumChunkPacer;
import dev.fcr.core.visibility.VisibilityMaskFlood;
import dev.fcr.nativeengine.NativeBindings;
import dev.fcr.nativeengine.NativeLibraryLoader;
import dev.fcr.nativeengine.NativePlatform;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;

/**
 * Facade over the Rust native engine with a safe Java fallback. Native code only receives primitive
 * buffers (a 4096-bit opaque map and an open-cell count); every result is the same 36-bit face
 * visibility mask as {@link VisibilityMaskFlood}. Any native failure switches to the Java engine
 * and records a readable reason, which the GUI, commands and logs show.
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
    private static NativeBindings bindings;
    private static MemorySegment engine = MemorySegment.NULL;
    private static boolean available;
    private static int abiVersion;
    private static int configuredThreads = 1;
    private static int configuredProfile;
    private static int configuredBatch = 16;
    private static long engineGeneration;

    private NativeEngine() {
    }

    /** Loads the native library and creates an engine. Never throws; failures use the Java engine. */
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
            try {
                NativeLibraryLoader.LoadResult result = NativeLibraryLoader.load(configDir);
                if (!result.loaded()) {
                    unavailable("native library not loaded for " + result.platformId() + ": " + result.detail());
                    return;
                }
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
                bindings = createdBindings;
                engine = handle;
                available = true;
                status = Status.LOADED;
                detail = "loaded " + platformId + " (ABI " + abi + (createdBindings.supportsMathExtensions() ? ", math" : "") + ") from " + result.detail();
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

    /** Increments whenever a native engine instance is destroyed; stale mesh handles reject it. */
    public static long engineGeneration() {
        synchronized (LOCK) {
            return engineGeneration;
        }
    }

    /** Loaded native library ABI version, or 0 when no native library is active. */
    public static int abiVersion() {
        synchronized (LOCK) {
            return abiVersion;
        }
    }

    private static boolean supportsMathLocked() {
        return available && abiVersion >= 2 && bindings != null && bindings.supportsMathExtensions();
    }

    /**
     * Native frustum AABB test. Returns -2 inside, -1 intersect, 0 outside, or
     * {@link Integer#MIN_VALUE} when native math is not available (caller uses the Java path).
     */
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

    /**
     * Native batch task distance keys. Returns the number of keys written, or -1 when native
     * math is not available (caller uses the Java path).
     */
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

    public static String describe() {
        synchronized (LOCK) {
            if (available) {
                return "native Rust engine loaded (" + platformId + "), workers " + safeActiveWorkers() + "/" + safeMaxWorkers()
                        + ", " + safeNativeBytes() / 1024L + " KiB native scratch";
            }
            return "Java fallback: " + detail;
        }
    }

    /**
     * Resolves one section visibility mask. Uses the native engine when loaded and silently uses
     * the Java scratch resolver when native is unavailable or throws. The returned value is
     * identical in both paths.
     */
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

    /** Native-only single resolve for tests and diagnostics. Returns -1 when native is not loaded. */
    public static long resolveNativeOnly(long[] opaqueWords, int openCells) {
        synchronized (LOCK) {
            if (!available || bindings == null) {
                return -1L;
            }
            try {
                return bindings.visibilityOne(engine, opaqueWords, openCells);
            } catch (Throwable error) {
                unavailable("native visibility call failed: " + error);
                return -1L;
            }
        }
    }

    /**
     * Native batch resolve for independent sections.
     *
     * @return number of sections processed, or -1 when native is unavailable or the call failed
     */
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

    /** Re-applies worker count and profile without extracting the library again. */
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

    /**
     * Releases the engine (worker threads and native scratch) and creates a fresh one. Called on
     * world changes and disconnect so no native state or memory survives across worlds.
     */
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

    /** Test helper: true when the shared send buffer exists for the loaded library. */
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

    // ---------------------------------------------------------------------------------------
    // ABI 3: native chunk engine and GPU terrain renderer facade
    // ---------------------------------------------------------------------------------------

    /** True when the loaded native library exports the complete ABI 3 renderer surface. */
    public static boolean supportsRenderer() {
        synchronized (LOCK) {
            return available && abiVersion >= 3 && bindings != null && bindings.supportsRenderer();
        }
    }

    private static NativeBindings rendererBindings() {
        synchronized (LOCK) {
            if (!available || abiVersion < 3 || bindings == null || !bindings.supportsRenderer()) {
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
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return;
        }
        b.schedConfigure(e, Math.max(0, recompileQuota), rekeyDistanceBlocks);
    }

    public static int schedAdd(long taskId, int x, int y, int z, boolean recompile) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return -1;
        }
        return b.schedAdd(e, taskId, x, y, z, recompile);
    }

    public static int schedRemove(long taskId) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.schedRemove(e, taskId);
    }

    public static void schedSetCamera(double x, double y, double z) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return;
        }
        b.schedSetCamera(e, x, y, z);
    }

    /** Returns the polled native task id, or -1 when empty/unavailable. */
    public static long schedPoll() {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return -1L;
        }
        return b.schedPoll(e);
    }

    public static int schedSize() {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.schedSize(e);
    }

    public static int schedClear() {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.schedClear(e);
    }

    /** Shared lightweight chunk pacer used alongside Sodium (always available, zero native dependency). */
    public static SodiumChunkPacer pacer() {
        return PACER;
    }

    /** True when the loaded native library exports the pacing, batch-poll, and pre-filter ABI. */
    public static boolean supportsPacing() {
        synchronized (LOCK) {
            return available && abiVersion >= 3 && bindings != null && bindings.supportsPacing();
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
     * Automatically updates {@link #pacer()} skip counters.
     *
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

    public static int modelRegister(int modelId, float[] positions, long[] uvs, int[] meta) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.modelRegister(e, modelId, positions, uvs, meta);
    }

    public static int fluidRegister(int fluidModelId, int layer, int colorArgb, float[] uvs) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.fluidRegister(e, fluidModelId, layer, colorArgb, uvs);
    }

    public static long compileSection(int sx, int sy, int sz,
                                      int[] modelIds, int[] fluidIds, int[] fluidColors, byte[] heights,
                                      byte[] solid, short[] light, int[] tints) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0L;
        }
        return b.compileSection(e, sx, sy, sz, modelIds, fluidIds, fluidColors, heights, solid, light, tints);
    }

    public static long compileSectionWithOffsets(int sx, int sy, int sz,
                                                 int[] modelIds, int[] fluidIds, int[] fluidColors, byte[] heights,
                                                 byte[] solid, short[] light, int[] tints, float[] offsets) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0L;
        }
        return b.compileSectionWithOffsets(e, sx, sy, sz, modelIds, fluidIds, fluidColors, heights, solid, light, tints, offsets);
    }

    public static long compileSectionV2(int sx, int sy, int sz,
                                        int[] modelIds, int[] fluidIds, int[] fluidColors, byte[] heights,
                                        byte[] solid, short[] light, int[] tints, float[] offsets, byte[] cullMask) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0L;
        }
        return b.compileSectionV2(e, sx, sy, sz, modelIds, fluidIds, fluidColors, heights, solid, light, tints, offsets, cullMask);
    }

    public static int meshQuadCount(long mesh, int layer) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null || mesh == 0L) {
            return 0;
        }
        return b.meshQuadCount(e, mesh, layer);
    }

    public static long meshVisibility(long mesh) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null || mesh == 0L) {
            return 0L;
        }
        return b.meshVisibility(e, mesh);
    }

    public static byte[] meshLayerBytes(long mesh, int layer) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null || mesh == 0L) {
            return null;
        }
        return b.meshLayerBytes(e, mesh, layer);
    }

    public static int meshDestroy(long mesh) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null || mesh == 0L) {
            return 0;
        }
        return b.meshDestroy(e, mesh);
    }

    public static int rendererBeginFrame(float[] matrix, double x, double y, double z) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.rendererBeginFrame(e, matrix, x, y, z);
    }

    public static int rendererAttach(long mesh, int x, int y, int z) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.rendererAttach(e, mesh, x, y, z);
    }

    public static int rendererDetach(long mesh) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.rendererDetach(e, mesh);
    }

    public static int rendererGpuCommand(long[] out) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.rendererGpuCommand(e, out);
    }

    public static int rendererGpuReady(long resourceId, boolean ok) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.rendererGpuReady(e, resourceId, ok);
    }

    public static int rendererBuildLayer(int layer) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.rendererBuildLayer(e, layer);
    }

    public static boolean rendererDraw(int index, NativeBindings.DrawData out) {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return false;
        }
        return b.rendererDraw(e, index, out);
    }

    public static int rendererShutdown() {
        NativeBindings b = rendererBindings();
        MemorySegment e = rendererEngine();
        if (b == null || e == null) {
            return 0;
        }
        return b.rendererShutdown(e);
    }
}
