package dev.fcr.nativeengine;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

public final class NativeBindings implements AutoCloseable {
    public static final int MIN_ABI = 1;
    public static final int SUPPORTED_ABI = 6;
    private static final int OPAQUE_BYTES = 64 * 8;
    private static final int OPAQUE_WORDS = 64;

    public static final class SchedulerStats {
        public long queued;
        public long deduplicated;
        public long polled;
        public int recommendedBatch;
        public int uploadBudgetBytes;
        public double ewmaFrameMs;
    }

    public static final class NativeCallException extends RuntimeException {
        public NativeCallException(String message, Throwable cause) {
            super(message + ": " + rootCause(cause), cause);
        }

        private static String rootCause(Throwable error) {
            if (error == null) {
                return "unknown";
            }
            Throwable root = error;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            return root == error ? String.valueOf(error) : error + " caused by " + root;
        }
    }

    private static final class FacpScratch {
        private final Arena autoArena = Arena.ofAuto();
        private MemorySegment posSeg = MemorySegment.NULL;
        private MemorySegment stageSeg = MemorySegment.NULL;
        private MemorySegment ticketSeg = MemorySegment.NULL;
        private int capacity;

        void ensure(int count) {
            if (count <= this.capacity) {
                return;
            }
            int next = Math.max(16, count);
            this.posSeg = this.autoArena.allocate(next * 8L, 8);
            this.stageSeg = this.autoArena.allocate(next * 4L, 4);
            this.ticketSeg = this.autoArena.allocate(next * 4L, 4);
            this.capacity = next;
        }
    }

    private final Arena arena;
    private final ThreadLocal<MemorySegment> singleInput;
    private final ThreadLocal<MemorySegment> matrixInput;
    private final ThreadLocal<FacpScratch> facpScratch = ThreadLocal.withInitial(FacpScratch::new);
    private final int abi;
    private final MethodHandle abiVersion;
    private final MethodHandle engineCreate;
    private final MethodHandle engineDestroy;
    private final MethodHandle setProfile;
    private final MethodHandle setGraphicsBackend;
    private final MethodHandle graphicsBackend;
    private final MethodHandle setCspEnabled;
    private final MethodHandle cspEnabled;
    private final MethodHandle setLoadingMode;
    private final MethodHandle loadingMode;
    private final MethodHandle setCellSize;
    private final MethodHandle cellSize;
    private final MethodHandle visibilityOne;
    private final MethodHandle visibilityBatch;
    private final MethodHandle visgraphBuckets;
    private final MethodHandle activeWorkers;
    private final MethodHandle maxWorkers;
    private final MethodHandle profile;
    private final MethodHandle completedSections;
    private final MethodHandle completedBatches;
    private final MethodHandle nativeBytes;
    private final MethodHandle lastError;
    private final MethodHandle frustumTestAabb;
    private final MethodHandle taskDistances;
    private final MethodHandle schedConfigure;
    private final MethodHandle schedAdd;
    private final MethodHandle schedRemove;
    private final MethodHandle schedSetCamera;
    private final MethodHandle schedPoll;
    private final MethodHandle schedSize;
    private final MethodHandle schedClear;
    private final MethodHandle schedSetCameraMotion;
    private final MethodHandle schedReportFrameTime;
    private final MethodHandle schedSetPacingLimits;
    private final MethodHandle schedPollBatch;
    private final MethodHandle schedStats;
    private final MethodHandle sectionShouldSkip;
    private final MethodHandle sortTranslucentQuads;
    private final MethodHandle redstoneObserve;
    private final MethodHandle redstoneReset;
    private final MethodHandle redstoneStats;
    private final MethodHandle facpConfigure;
    private final MethodHandle facpRecommendCap;
    private final MethodHandle facpSetPlayer;
    private final MethodHandle facpSubmit;
    private final MethodHandle facpPoll;
    private final MethodHandle facpReportFrame;
    private final MethodHandle facpReset;
    private final MethodHandle facpStats;
    private final MethodHandle facpQueued;
    private final dev.fcr.worldgen.WorldgenBindings worldgen;

    public NativeBindings() {
        this.arena = Arena.ofShared();
        this.singleInput = ThreadLocal.withInitial(() -> this.arena.allocate(OPAQUE_BYTES, 8));
        this.matrixInput = ThreadLocal.withInitial(() -> this.arena.allocate(16L * Float.BYTES, 4));
        Linker linker = Linker.nativeLinker();
        SymbolLookup lookup = SymbolLookup.loaderLookup();
        this.abiVersion = linker.downcallHandle(symbol(lookup, "fcr_native_abi_version"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT));
        try {
            this.abi = (int) this.abiVersion.invokeExact();
        } catch (Throwable t) {
            throw new NativeCallException("ABI version call failed", t);
        }
        this.engineCreate = linker.downcallHandle(symbol(lookup, "fcr_engine_create"),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        this.engineDestroy = linker.downcallHandle(symbol(lookup, "fcr_engine_destroy"),
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
        this.setProfile = linker.downcallHandle(symbol(lookup, "fcr_engine_set_profile"),
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.setGraphicsBackend = optionalHandle(linker, lookup, "fcr_engine_set_graphics_backend",
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.graphicsBackend = optionalHandle(linker, lookup, "fcr_engine_graphics_backend",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.setCspEnabled = optionalHandle(linker, lookup, "fcr_engine_set_csp_enabled",
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.cspEnabled = optionalHandle(linker, lookup, "fcr_engine_csp_enabled",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.setLoadingMode = optionalHandle(linker, lookup, "fcr_engine_set_loading_mode",
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.loadingMode = optionalHandle(linker, lookup, "fcr_engine_loading_mode",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.setCellSize = optionalHandle(linker, lookup, "fcr_engine_set_cell_size",
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.cellSize = optionalHandle(linker, lookup, "fcr_engine_cell_size",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.visibilityOne = linker.downcallHandle(symbol(lookup, "fcr_engine_visibility_one"),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.visibilityBatch = linker.downcallHandle(symbol(lookup, "fcr_engine_visibility_batch"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.visgraphBuckets = optionalHandle(linker, lookup, "fcr_engine_visgraph_buckets",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        this.activeWorkers = linker.downcallHandle(symbol(lookup, "fcr_engine_active_workers"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.maxWorkers = linker.downcallHandle(symbol(lookup, "fcr_engine_max_workers"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.profile = linker.downcallHandle(symbol(lookup, "fcr_engine_profile"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.completedSections = linker.downcallHandle(symbol(lookup, "fcr_engine_completed_sections"),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        this.completedBatches = linker.downcallHandle(symbol(lookup, "fcr_engine_completed_batches"),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        this.nativeBytes = linker.downcallHandle(symbol(lookup, "fcr_engine_native_bytes"),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        this.lastError = linker.downcallHandle(symbol(lookup, "fcr_engine_last_error"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));

        MethodHandle frustum = null;
        MethodHandle tasks = null;
        if (this.abi >= 2) {
            frustum = optionalHandle(linker, lookup, "fcr_frustum_test_aabb",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));
            tasks = optionalHandle(linker, lookup, "fcr_tasks_distances",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.ADDRESS));
        }
        this.frustumTestAabb = frustum;
        this.taskDistances = tasks;

        MethodHandle schedConfigure = null;
        MethodHandle schedAdd = null;
        MethodHandle schedRemove = null;
        MethodHandle schedSetCamera = null;
        MethodHandle schedPoll = null;
        MethodHandle schedSize = null;
        MethodHandle schedClear = null;
        MethodHandle schedSetCameraMotion = null;
        MethodHandle schedReportFrameTime = null;
        MethodHandle schedSetPacingLimits = null;
        MethodHandle schedPollBatch = null;
        MethodHandle schedStats = null;
        MethodHandle sectionShouldSkip = null;
        MethodHandle sortTranslucentQuads = null;
        if (this.abi >= 3) {
            schedConfigure = optionalHandle(linker, lookup, "fcr_sched_configure",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_DOUBLE));
            schedAdd = optionalHandle(linker, lookup, "fcr_sched_add",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            schedRemove = optionalHandle(linker, lookup, "fcr_sched_remove",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            schedSetCamera = optionalHandle(linker, lookup, "fcr_sched_set_camera",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_DOUBLE,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));
            schedPoll = optionalHandle(linker, lookup, "fcr_sched_poll",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            schedSize = optionalHandle(linker, lookup, "fcr_sched_size",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            schedClear = optionalHandle(linker, lookup, "fcr_sched_clear",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            schedSetCameraMotion = optionalHandle(linker, lookup, "fcr_sched_set_camera_motion",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));
            schedReportFrameTime = optionalHandle(linker, lookup, "fcr_sched_report_frame_time",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));
            schedSetPacingLimits = optionalHandle(linker, lookup, "fcr_sched_set_pacing_limits",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            schedPollBatch = optionalHandle(linker, lookup, "fcr_sched_poll_batch",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            schedStats = optionalHandle(linker, lookup, "fcr_sched_stats",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            sectionShouldSkip = optionalHandle(linker, lookup, "fcr_section_should_skip",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        }
        if (this.abi >= 4) {
            sortTranslucentQuads = optionalHandle(linker, lookup, "fcr_sort_translucent_quads",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        }
        MethodHandle redstoneObserve = null;
        MethodHandle redstoneReset = null;
        MethodHandle redstoneStats = null;
        if (this.abi >= 5) {
            redstoneObserve = optionalHandle(linker, lookup, "fcr_redstone_observe",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG));
            redstoneReset = optionalHandle(linker, lookup, "fcr_redstone_reset",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            redstoneStats = optionalHandle(linker, lookup, "fcr_redstone_stats",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        }
        this.redstoneObserve = redstoneObserve;
        this.redstoneReset = redstoneReset;
        this.redstoneStats = redstoneStats;
        MethodHandle facpConfigure = null;
        MethodHandle facpRecommendCap = null;
        MethodHandle facpSetPlayer = null;
        MethodHandle facpSubmit = null;
        MethodHandle facpPoll = null;
        MethodHandle facpReportFrame = null;
        MethodHandle facpReset = null;
        MethodHandle facpStats = null;
        MethodHandle facpQueued = null;
        if (this.abi >= 6) {
            facpConfigure = optionalHandle(linker, lookup, "fcr_facp_configure",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            facpRecommendCap = optionalHandle(linker, lookup, "fcr_facp_recommend_cap",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_DOUBLE));
            facpSetPlayer = optionalHandle(linker, lookup, "fcr_facp_set_player",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_DOUBLE,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));
            facpSubmit = optionalHandle(linker, lookup, "fcr_facp_submit",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            facpPoll = optionalHandle(linker, lookup, "fcr_facp_poll",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            facpReportFrame = optionalHandle(linker, lookup, "fcr_facp_report_frame",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_DOUBLE));
            facpReset = optionalHandle(linker, lookup, "fcr_facp_reset",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            facpStats = optionalHandle(linker, lookup, "fcr_facp_stats",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            facpQueued = optionalHandle(linker, lookup, "fcr_facp_queued",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        }
        this.facpConfigure = facpConfigure;
        this.facpRecommendCap = facpRecommendCap;
        this.facpSetPlayer = facpSetPlayer;
        this.facpSubmit = facpSubmit;
        this.facpPoll = facpPoll;
        this.facpReportFrame = facpReportFrame;
        this.facpReset = facpReset;
        this.facpStats = facpStats;
        this.facpQueued = facpQueued;
        this.schedConfigure = schedConfigure;
        this.schedAdd = schedAdd;
        this.schedRemove = schedRemove;
        this.schedSetCamera = schedSetCamera;
        this.schedPoll = schedPoll;
        this.schedSize = schedSize;
        this.schedClear = schedClear;
        this.schedSetCameraMotion = schedSetCameraMotion;
        this.schedReportFrameTime = schedReportFrameTime;
        this.schedSetPacingLimits = schedSetPacingLimits;
        this.schedPollBatch = schedPollBatch;
        this.schedStats = schedStats;
        this.sectionShouldSkip = sectionShouldSkip;
        this.sortTranslucentQuads = sortTranslucentQuads;
        this.worldgen = dev.fcr.worldgen.WorldgenBindings.tryLoad(lookup).orElse(null);
    }

    public dev.fcr.worldgen.WorldgenBindings worldgen() {
        return this.worldgen;
    }

    private static MemorySegment symbol(SymbolLookup lookup, String name) {
        return lookup.find(name).orElseThrow(() -> new UnsatisfiedLinkError("native symbol not found: " + name));
    }

    private static MethodHandle optionalHandle(Linker linker, SymbolLookup lookup, String name, FunctionDescriptor descriptor) {
        return lookup.find(name).map(address -> linker.downcallHandle(address, descriptor)).orElse(null);
    }

    private static void require(MethodHandle handle, String name) {
        if (handle == null) {
            throw new IllegalStateException("native symbol unavailable: " + name);
        }
    }

    public int abiVersion() {
        return this.abi;
    }

    public boolean supportsVisGraphBuckets() {
        return this.visgraphBuckets != null;
    }

    public boolean supportsMathExtensions() {
        return this.abi >= 2 && this.frustumTestAabb != null && this.taskDistances != null;
    }

    public boolean supportsPacing() {
        return this.abi >= 3 && this.schedConfigure != null && this.schedAdd != null && this.schedRemove != null
                && this.schedSetCamera != null && this.schedPoll != null && this.schedSize != null
                && this.schedClear != null && this.schedSetCameraMotion != null && this.schedReportFrameTime != null
                && this.schedSetPacingLimits != null && this.schedPollBatch != null && this.schedStats != null
                && this.sectionShouldSkip != null;
    }

    public boolean supportsTranslucentSort() {
        return this.abi >= 4 && this.sortTranslucentQuads != null;
    }

    public boolean supportsRedstone() {
        return this.abi >= 5 && this.redstoneObserve != null && this.redstoneReset != null && this.redstoneStats != null;
    }

    public boolean supportsFacp() {
        return this.abi >= 6 && this.facpConfigure != null && this.facpRecommendCap != null
                && this.facpSetPlayer != null && this.facpSubmit != null && this.facpPoll != null
                && this.facpReportFrame != null && this.facpReset != null && this.facpStats != null;
    }


    public void facpConfigure(MemorySegment engine, int maxInFlightCap) {
        try {
            require(this.facpConfigure, "fcr_facp_configure");
            this.facpConfigure.invokeExact(engine, maxInFlightCap);
        } catch (Throwable t) {
            throw new NativeCallException("facp configure failed", t);
        }
    }

    public int facpRecommendCap(int cores, int profileCode, double frameMs) {
        try {
            require(this.facpRecommendCap, "fcr_facp_recommend_cap");
            return (int) this.facpRecommendCap.invokeExact(cores, profileCode, frameMs);
        } catch (Throwable t) {
            throw new NativeCallException("facp recommend cap failed", t);
        }
    }

    public void facpSetPlayer(MemorySegment engine, double x, double z, double vx, double vz) {
        try {
            require(this.facpSetPlayer, "fcr_facp_set_player");
            this.facpSetPlayer.invokeExact(engine, x, z, vx, vz);
        } catch (Throwable t) {
            throw new NativeCallException("facp set player failed", t);
        }
    }

    public int facpSubmit(MemorySegment engine, long[] packedPositions, int[] stages, int[] ticketLevels) {
        return this.facpSubmit(engine, packedPositions, stages, ticketLevels,
                Math.min(packedPositions.length, Math.min(stages.length, ticketLevels.length)));
    }

    public int facpSubmit(MemorySegment engine, long[] packedPositions, int[] stages, int[] ticketLevels, int maxCount) {
        try {
            require(this.facpSubmit, "fcr_facp_submit");
            int count = Math.min(Math.max(0, maxCount),
                    Math.min(packedPositions.length, Math.min(stages.length, ticketLevels.length)));
            if (count <= 0) {
                return 0;
            }
            FacpScratch scratch = this.facpScratch.get();
            scratch.ensure(count);
            MemorySegment.copy(packedPositions, 0, scratch.posSeg, ValueLayout.JAVA_LONG, 0, count);
            MemorySegment.copy(stages, 0, scratch.stageSeg, ValueLayout.JAVA_INT, 0, count);
            MemorySegment.copy(ticketLevels, 0, scratch.ticketSeg, ValueLayout.JAVA_INT, 0, count);
            return (int) this.facpSubmit.invokeExact(engine, scratch.posSeg, scratch.stageSeg, scratch.ticketSeg, count);
        } catch (Throwable t) {
            throw new NativeCallException("facp submit failed", t);
        }
    }

    public int facpPoll(MemorySegment engine, long[] outPositions, int[] outStages, int maxCount) {
        try {
            require(this.facpPoll, "fcr_facp_poll");
            int count = Math.min(maxCount, Math.min(outPositions.length, outStages.length));
            if (count <= 0) {
                return 0;
            }
            FacpScratch scratch = this.facpScratch.get();
            scratch.ensure(count);
            int written = (int) this.facpPoll.invokeExact(engine, scratch.posSeg, scratch.stageSeg, count);
            if (written > 0) {
                MemorySegment.copy(scratch.posSeg, ValueLayout.JAVA_LONG, 0, outPositions, 0, written);
                MemorySegment.copy(scratch.stageSeg, ValueLayout.JAVA_INT, 0, outStages, 0, written);
            }
            return written;
        } catch (Throwable t) {
            throw new NativeCallException("facp poll failed", t);
        }
    }

    public void facpReportFrame(MemorySegment engine, double frameMs) {
        try {
            require(this.facpReportFrame, "fcr_facp_report_frame");
            this.facpReportFrame.invokeExact(engine, frameMs);
        } catch (Throwable t) {
            throw new NativeCallException("facp report frame failed", t);
        }
    }

    public void facpReset(MemorySegment engine) {
        try {
            require(this.facpReset, "fcr_facp_reset");
            this.facpReset.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("facp reset failed", t);
        }
    }

    public int facpQueued(MemorySegment engine) {
        try {
            if (this.facpQueued != null) {
                return (int) this.facpQueued.invokeExact(engine);
            }
            long[] out = new long[6];
            return this.facpStats(engine, out) ? (int) Math.min(Integer.MAX_VALUE, Math.max(0L, out[0])) : 0;
        } catch (Throwable t) {
            throw new NativeCallException("facp queued failed", t);
        }
    }

    public boolean facpStats(MemorySegment engine, long[] out) {
        try {
            require(this.facpStats, "fcr_facp_stats");
            try (Arena confined = Arena.ofConfined()) {
                MemorySegment seg = confined.allocate(6L * 8, 8);
                int ok = (int) this.facpStats.invokeExact(engine, seg);
                if (ok == 0) {
                    return false;
                }
                MemorySegment.copy(seg, ValueLayout.JAVA_LONG, 0, out, 0, Math.min(6, out.length));
                return true;
            }
        } catch (Throwable t) {
            throw new NativeCallException("facp stats failed", t);
        }
    }

    public int redstoneObserve(MemorySegment engine, long sectionKey, long nowNanos, long windowNanos) {
        try {
            require(this.redstoneObserve, "fcr_redstone_observe");
            return (int) this.redstoneObserve.invokeExact(engine, sectionKey, nowNanos, windowNanos);
        } catch (Throwable t) {
            throw new NativeCallException("redstone observe failed", t);
        }
    }

    public void redstoneReset(MemorySegment engine) {
        try {
            require(this.redstoneReset, "fcr_redstone_reset");
            this.redstoneReset.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("redstone reset failed", t);
        }
    }

    public boolean redstoneStats(MemorySegment engine, long[] out) {
        try {
            require(this.redstoneStats, "fcr_redstone_stats");
            if (out == null || out.length < 2) {
                return false;
            }
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment seen = scoped.allocate(8, 8);
                MemorySegment coalesced = scoped.allocate(8, 8);
                MemorySegment entries = scoped.allocate(4, 4);
                int ok = (int) this.redstoneStats.invokeExact(engine, seen, coalesced, entries);
                if (ok == 0) {
                    return false;
                }
                out[0] = seen.get(ValueLayout.JAVA_LONG, 0);
                out[1] = coalesced.get(ValueLayout.JAVA_LONG, 0);
                return true;
            }
        } catch (Throwable t) {
            throw new NativeCallException("redstone stats failed", t);
        }
    }

    public MemorySegment engineCreate(int maxWorkers, int profileCode) {
        try {
            return (MemorySegment) this.engineCreate.invokeExact(maxWorkers, profileCode);
        } catch (Throwable t) {
            throw new NativeCallException("engine create failed", t);
        }
    }

    public void engineDestroy(MemorySegment engine) {
        if (engine == null || engine.address() == 0L) {
            return;
        }
        try {
            this.engineDestroy.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("engine destroy failed", t);
        }
    }

    public void setProfile(MemorySegment engine, int profileCode) {
        try {
            this.setProfile.invokeExact(engine, profileCode);
        } catch (Throwable t) {
            throw new NativeCallException("set profile failed", t);
        }
    }

    public long visibilityOne(MemorySegment engine, long[] opaqueWords, int openCells) {
        try {
            if (opaqueWords.length < OPAQUE_WORDS) {
                throw new IllegalArgumentException("opaque map needs 64 longs");
            }
            MemorySegment input = this.singleInput.get();
            MemorySegment.copy(opaqueWords, 0, input, ValueLayout.JAVA_LONG, 0, OPAQUE_WORDS);
            return (long) this.visibilityOne.invokeExact(engine, input, openCells);
        } catch (Throwable t) {
            throw new NativeCallException("visibility call failed", t);
        }
    }

    public int visgraphBuckets(MemorySegment engine, long[] opaqueWords, long[] out) {
        try {
            if (opaqueWords.length < OPAQUE_WORDS) {
                throw new IllegalArgumentException("opaque map needs 64 longs");
            }
            if (out.length < 4) {
                throw new IllegalArgumentException("visgraph output needs 4 longs");
            }
            MemorySegment input = this.singleInput.get();
            MemorySegment.copy(opaqueWords, 0, input, ValueLayout.JAVA_LONG, 0, OPAQUE_WORDS);
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment output = scoped.allocate(32L, 8);
                int written = (int) this.visgraphBuckets.invokeExact(engine, input, output);
                if (written > 0) {
                    MemorySegment.copy(output, ValueLayout.JAVA_LONG, 0, out, 0, Math.min(written, 4));
                }
                return written;
            }
        } catch (Throwable t) {
            throw new NativeCallException("visgraph buckets call failed", t);
        }
    }

    public int visibilityBatch(MemorySegment engine, long[] opaqueWords, int[] openCells, long[] out, int count) {
        try {
            if (opaqueWords.length < count * OPAQUE_WORDS || openCells.length < count || out.length < count) {
                throw new IllegalArgumentException("batch buffers are smaller than the batch count");
            }
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment input = scoped.allocate((long) count * OPAQUE_BYTES, 8);
                MemorySegment copyOpen = scoped.allocate(4L * count, 4);
                MemorySegment output = scoped.allocate(8L * count, 8);
                MemorySegment.copy(opaqueWords, 0, input, ValueLayout.JAVA_LONG, 0, count * OPAQUE_WORDS);
                MemorySegment.copy(openCells, 0, copyOpen, ValueLayout.JAVA_INT, 0, count);
                int processed = (int) this.visibilityBatch.invokeExact(engine, input, copyOpen, output, count);
                if (processed > 0) {
                    MemorySegment.copy(output, ValueLayout.JAVA_LONG, 0, out, 0, Math.min(processed, count));
                }
                return processed;
            }
        } catch (Throwable t) {
            throw new NativeCallException("visibility batch call failed", t);
        }
    }

    public int activeWorkers(MemorySegment engine) {
        try {
            return (int) this.activeWorkers.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("active workers call failed", t);
        }
    }

    public int maxWorkers(MemorySegment engine) {
        try {
            return (int) this.maxWorkers.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("max workers call failed", t);
        }
    }

    public int profile(MemorySegment engine) {
        try {
            return (int) this.profile.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("profile call failed", t);
        }
    }

    public boolean supportsGraphicsBackend() {
        return this.setGraphicsBackend != null && this.graphicsBackend != null;
    }

    public void setGraphicsBackend(MemorySegment engine, int kind) {
        if (this.setGraphicsBackend == null) {
            return;
        }
        try {
            this.setGraphicsBackend.invokeExact(engine, kind);
        } catch (Throwable t) {
            throw new NativeCallException("set graphics backend call failed", t);
        }
    }

    public int graphicsBackend(MemorySegment engine) {
        if (this.graphicsBackend == null) {
            return -1;
        }
        try {
            return (int) this.graphicsBackend.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("graphics backend call failed", t);
        }
    }

    public boolean supportsCspToggle() {
        return this.setCspEnabled != null && this.cspEnabled != null;
    }

    public void setCspEnabled(MemorySegment engine, boolean enabled) {
        if (this.setCspEnabled == null) {
            return;
        }
        try {
            this.setCspEnabled.invokeExact(engine, enabled ? 1 : 0);
        } catch (Throwable t) {
            throw new NativeCallException("set csp enabled call failed", t);
        }
    }

    public boolean cspEnabled(MemorySegment engine) {
        if (this.cspEnabled == null) {
            return false;
        }
        try {
            return (int) this.cspEnabled.invokeExact(engine) != 0;
        } catch (Throwable t) {
            throw new NativeCallException("csp enabled call failed", t);
        }
    }

    public boolean supportsLoadingMode() {
        return this.setLoadingMode != null && this.loadingMode != null;
    }

    public void setLoadingMode(MemorySegment engine, int kind) {
        if (this.setLoadingMode == null) {
            return;
        }
        try {
            this.setLoadingMode.invokeExact(engine, kind);
        } catch (Throwable t) {
            throw new NativeCallException("set loading mode call failed", t);
        }
    }

    public int loadingMode(MemorySegment engine) {
        if (this.loadingMode == null) {
            return -1;
        }
        try {
            return (int) this.loadingMode.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("loading mode call failed", t);
        }
    }

    public boolean supportsCellSize() {
        return this.setCellSize != null && this.cellSize != null;
    }

    public void setCellSize(MemorySegment engine, int value) {
        if (this.setCellSize == null) {
            return;
        }
        try {
            this.setCellSize.invokeExact(engine, value);
        } catch (Throwable t) {
            throw new NativeCallException("set cell size call failed", t);
        }
    }

    public int cellSize(MemorySegment engine) {
        if (this.cellSize == null) {
            return -1;
        }
        try {
            return (int) this.cellSize.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("cell size call failed", t);
        }
    }

    public long completedSections(MemorySegment engine) {
        try {
            return (long) this.completedSections.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("completed sections call failed", t);
        }
    }

    public long completedBatches(MemorySegment engine) {
        try {
            return (long) this.completedBatches.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("completed batches call failed", t);
        }
    }

    public long nativeBytes(MemorySegment engine) {
        try {
            return (long) this.nativeBytes.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("native bytes call failed", t);
        }
    }

    public String lastError(MemorySegment engine) {
        try (Arena confined = Arena.ofConfined()) {
            MemorySegment buffer = confined.allocate(1024, 1);
            int written = (int) this.lastError.invokeExact(engine, buffer, 1024);
            if (written <= 0) {
                return "";
            }
            byte[] bytes = new byte[written];
            MemorySegment.copy(buffer, ValueLayout.JAVA_BYTE, 0, bytes, 0, written);
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "last error call failed: " + t.getMessage();
        }
    }

    public int frustumTestAabb(MemorySegment engine, float[] matrix, double minX, double minY, double minZ,
                               double maxX, double maxY, double maxZ, double camX, double camY, double camZ) {
        try {
            if (matrix == null || matrix.length < 16) {
                throw new IllegalArgumentException("matrix needs 16 floats");
            }
            require(this.frustumTestAabb, "fcr_frustum_test_aabb");
            MemorySegment input = this.matrixInput.get();
            MemorySegment.copy(matrix, 0, input, ValueLayout.JAVA_FLOAT, 0, 16);
            return (int) this.frustumTestAabb.invokeExact(engine, input, minX, minY, minZ, maxX, maxY, maxZ, camX, camY, camZ);
        } catch (Throwable t) {
            throw new NativeCallException("frustum call failed", t);
        }
    }

    public int taskDistances(MemorySegment engine, int[] origins, int count, double camX, double camY, double camZ, double[] out) {
        try {
            require(this.taskDistances, "fcr_tasks_distances");
            if (count <= 0 || origins.length < count * 3 || out.length < count) {
                throw new IllegalArgumentException("task buffers are smaller than the task count");
            }
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment input = scoped.allocate(12L * count, 4);
                MemorySegment output = scoped.allocate(8L * count, 8);
                MemorySegment.copy(origins, 0, input, ValueLayout.JAVA_INT, 0, count * 3);
                int processed = (int) this.taskDistances.invokeExact(engine, input, count, camX, camY, camZ, output);
                if (processed > 0) {
                    MemorySegment.copy(output, ValueLayout.JAVA_DOUBLE, 0, out, 0, Math.min(processed, count));
                }
                return processed;
            }
        } catch (Throwable t) {
            throw new NativeCallException("task distance call failed", t);
        }
    }

    public void schedConfigure(MemorySegment engine, int recompileQuota, double rekeyDistanceBlocks) {
        try {
            require(this.schedConfigure, "fcr_sched_configure");
            this.schedConfigure.invokeExact(engine, Math.max(0, recompileQuota), rekeyDistanceBlocks);
        } catch (Throwable t) {
            throw new NativeCallException("scheduler configure failed", t);
        }
    }

    public int schedAdd(MemorySegment engine, long taskId, int x, int y, int z, boolean recompile) {
        try {
            require(this.schedAdd, "fcr_sched_add");
            return (int) this.schedAdd.invokeExact(engine, taskId, x, y, z, recompile ? 1 : 0);
        } catch (Throwable t) {
            throw new NativeCallException("scheduler add failed", t);
        }
    }

    public int schedRemove(MemorySegment engine, long taskId) {
        try {
            require(this.schedRemove, "fcr_sched_remove");
            return (int) this.schedRemove.invokeExact(engine, taskId);
        } catch (Throwable t) {
            throw new NativeCallException("scheduler remove failed", t);
        }
    }

    public void schedSetCamera(MemorySegment engine, double x, double y, double z) {
        try {
            require(this.schedSetCamera, "fcr_sched_set_camera");
            this.schedSetCamera.invokeExact(engine, x, y, z);
        } catch (Throwable t) {
            throw new NativeCallException("scheduler camera failed", t);
        }
    }

    public long schedPoll(MemorySegment engine) {
        try {
            require(this.schedPoll, "fcr_sched_poll");
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment id = scoped.allocate(8, 8);
                MemorySegment rec = scoped.allocate(4, 4);
                int ok = (int) this.schedPoll.invokeExact(engine, id, rec);
                return ok == 0 ? -1L : id.get(ValueLayout.JAVA_LONG, 0);
            }
        } catch (Throwable t) {
            throw new NativeCallException("scheduler poll failed", t);
        }
    }

    public int schedSize(MemorySegment engine) {
        try {
            require(this.schedSize, "fcr_sched_size");
            return (int) this.schedSize.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("scheduler size failed", t);
        }
    }

    public int schedClear(MemorySegment engine) {
        try {
            require(this.schedClear, "fcr_sched_clear");
            return (int) this.schedClear.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("scheduler clear failed", t);
        }
    }

    public void schedSetCameraMotion(MemorySegment engine, double x, double y, double z,
                                     double lookX, double lookY, double lookZ, double velX, double velY, double velZ) {
        try {
            require(this.schedSetCameraMotion, "fcr_sched_set_camera_motion");
            this.schedSetCameraMotion.invokeExact(engine, x, y, z, lookX, lookY, lookZ, velX, velY, velZ);
        } catch (Throwable t) {
            throw new NativeCallException("scheduler camera motion failed", t);
        }
    }

    public int schedReportFrameTime(MemorySegment engine, double frameMs, double targetFrameMs) {
        try {
            require(this.schedReportFrameTime, "fcr_sched_report_frame_time");
            return (int) this.schedReportFrameTime.invokeExact(engine, frameMs, targetFrameMs);
        } catch (Throwable t) {
            throw new NativeCallException("scheduler frame time failed", t);
        }
    }

    public void schedSetPacingLimits(MemorySegment engine, int maxBatch, int maxUploadBudgetBytes) {
        try {
            require(this.schedSetPacingLimits, "fcr_sched_set_pacing_limits");
            this.schedSetPacingLimits.invokeExact(engine, maxBatch, maxUploadBudgetBytes);
        } catch (Throwable t) {
            throw new NativeCallException("scheduler pacing limits failed", t);
        }
    }

    public int schedPollBatch(MemorySegment engine, long[] outIds, int[] outRecompile, int maxCount, boolean respectBudget) {
        try {
            require(this.schedPollBatch, "fcr_sched_poll_batch");
            if (maxCount <= 0 || outIds.length < maxCount || outRecompile.length < maxCount) {
                throw new IllegalArgumentException("scheduler output buffers are too small");
            }
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment ids = scoped.allocate(8L * maxCount, 8);
                MemorySegment rec = scoped.allocate(4L * maxCount, 4);
                int count = (int) this.schedPollBatch.invokeExact(engine, ids, rec, maxCount, respectBudget ? 1 : 0);
                if (count > 0) {
                    MemorySegment.copy(ids, ValueLayout.JAVA_LONG, 0, outIds, 0, count);
                    MemorySegment.copy(rec, ValueLayout.JAVA_INT, 0, outRecompile, 0, count);
                }
                return count;
            }
        } catch (Throwable t) {
            throw new NativeCallException("scheduler batch poll failed", t);
        }
    }

    public boolean schedStats(MemorySegment engine, SchedulerStats out) {
        try {
            require(this.schedStats, "fcr_sched_stats");
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment queued = scoped.allocate(8, 8);
                MemorySegment dedup = scoped.allocate(8, 8);
                MemorySegment polled = scoped.allocate(8, 8);
                MemorySegment batch = scoped.allocate(4, 4);
                MemorySegment upload = scoped.allocate(4, 4);
                MemorySegment ewma = scoped.allocate(8, 8);
                int ok = (int) this.schedStats.invokeExact(engine, queued, dedup, polled, batch, upload, ewma);
                if (ok == 0) {
                    return false;
                }
                out.queued = queued.get(ValueLayout.JAVA_LONG, 0);
                out.deduplicated = dedup.get(ValueLayout.JAVA_LONG, 0);
                out.polled = polled.get(ValueLayout.JAVA_LONG, 0);
                out.recommendedBatch = batch.get(ValueLayout.JAVA_INT, 0);
                out.uploadBudgetBytes = upload.get(ValueLayout.JAVA_INT, 0);
                out.ewmaFrameMs = ewma.get(ValueLayout.JAVA_DOUBLE, 0);
                return true;
            }
        } catch (Throwable t) {
            throw new NativeCallException("scheduler stats failed", t);
        }
    }

    public int sectionShouldSkip(long[] opaqueWords, int nonAirBlocks) {
        try {
            require(this.sectionShouldSkip, "fcr_section_should_skip");
            if (opaqueWords == null || opaqueWords.length < OPAQUE_WORDS) {
                return 0;
            }
            MemorySegment input = this.singleInput.get();
            MemorySegment.copy(opaqueWords, 0, input, ValueLayout.JAVA_LONG, 0, OPAQUE_WORDS);
            return (int) this.sectionShouldSkip.invokeExact(input, nonAirBlocks);
        } catch (Throwable t) {
            throw new NativeCallException("section skip failed", t);
        }
    }

    public int sortTranslucentQuads(float[] keys, int[] indices, int count) {
        try {
            require(this.sortTranslucentQuads, "fcr_sort_translucent_quads");
            if (count <= 0 || keys.length < count || indices.length < count) {
                throw new IllegalArgumentException("sort buffers are smaller than the count");
            }
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment inputKeys = scoped.allocate(4L * count, 4);
                MemorySegment inputIndices = scoped.allocate(4L * count, 4);
                MemorySegment.copy(keys, 0, inputKeys, ValueLayout.JAVA_FLOAT, 0, count);
                MemorySegment.copy(indices, 0, inputIndices, ValueLayout.JAVA_INT, 0, count);
                int processed = (int) this.sortTranslucentQuads.invokeExact(inputKeys, inputIndices, count);
                if (processed > 0) {
                    MemorySegment.copy(inputIndices, ValueLayout.JAVA_INT, 0, indices, 0, Math.min(processed, count));
                }
                return processed;
            }
        } catch (Throwable t) {
            throw new NativeCallException("translucent sort failed", t);
        }
    }

    @Override
    public void close() {
        if (this.worldgen != null) {
            this.worldgen.close();
        }
        try {
            this.arena.close();
        } catch (Throwable ignored) {
        }
    }
}
