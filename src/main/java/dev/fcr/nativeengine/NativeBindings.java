package dev.fcr.nativeengine;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;

/**
 * Downcall bindings to the loaded fcr_native library using the Foreign Function &amp; Memory API.
 * Only primitive buffers and opaque engine handles cross the boundary; no Java object is passed to
 * native code.
 *
 * <p>ABI 3 adds the native chunk scheduler, mesher and GPU terrain renderer. ABI 1/2 libraries
 * remain loadable for the legacy visibility/math paths; {@link #supportsRenderer()} is false for
 * them, so primary renderer ownership is refused and the previous renderer stays active.</p>
 */
public final class NativeBindings implements AutoCloseable {
    public static final int MIN_ABI = 1;
    /** Current library ABI (3 adds the native chunk engine and GPU renderer commands). */
    public static final int SUPPORTED_ABI = 3;
    private static final int OPAQUE_BYTES = 64 * 8;
    private static final int OPAQUE_WORDS = 64;

    /** Plain data mirror of the native GpuDraw C layout. */
    public static final class DrawData {
        public int layer;
        public long resourceId;
        public int indexCount;
        public int quadCount;
        public int sectionX;
        public int sectionY;
        public int sectionZ;
        public int bufferStartOffset;
        public int bakedBufferOffset;
        public float visibility;
    }

    /** Plain data mirror of native scheduler pacing stats. */
    public static final class SchedulerStats {
        public long queued;
        public long deduplicated;
        public long polled;
        public int recommendedBatch;
        public int uploadBudgetBytes;
        public double ewmaFrameMs;
    }

    /** Thrown when a native call cannot complete. */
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

    private final Arena arena;
    private final ThreadLocal<MemorySegment> singleInput;
    private final ThreadLocal<MemorySegment> matrixInput;
    private final ThreadLocal<MemorySegment> commandData;
    private final ThreadLocal<MemorySegment> drawData;
    private final MethodHandle abiVersion;
    private final MethodHandle engineCreate;
    private final MethodHandle engineDestroy;
    private final MethodHandle setProfile;
    private final MethodHandle visibilityOne;
    private final MethodHandle visibilityBatch;
    private final MethodHandle activeWorkers;
    private final MethodHandle maxWorkers;
    private final MethodHandle profile;
    private final MethodHandle completedSections;
    private final MethodHandle completedBatches;
    private final MethodHandle nativeBytes;
    private final MethodHandle lastError;
    private final MethodHandle frustumTestAabb;
    private final MethodHandle taskDistances;

    // ABI 3: native scheduler, pacing, mesher, renderer.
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
    private final MethodHandle modelRegister;
    private final MethodHandle fluidRegister;
    private final MethodHandle sectionCompile;
    private final MethodHandle sectionCompileWithOffsets;
    private final MethodHandle sectionCompileV2;
    private final MethodHandle meshLayerPtr;
    private final MethodHandle meshLayerLen;
    private final MethodHandle meshLayerCopy;
    private final MethodHandle meshDestroy;
    private final MethodHandle meshVisibility;
    private final MethodHandle meshQuadCount;
    private final MethodHandle rendererBeginFrame;
    private final MethodHandle rendererAttach;
    private final MethodHandle rendererDetach;
    private final MethodHandle rendererGpuCommand;
    private final MethodHandle rendererGpuReady;
    private final MethodHandle rendererBuildLayer;
    private final MethodHandle rendererDraw;
    private final MethodHandle rendererShutdown;

    private final int abi;

    public NativeBindings() {
        Linker linker = Linker.nativeLinker();
        SymbolLookup lookup = SymbolLookup.loaderLookup();
        this.arena = Arena.ofShared();
        this.singleInput = ThreadLocal.withInitial(() -> this.arena.allocate(OPAQUE_BYTES, 8));
        this.matrixInput = ThreadLocal.withInitial(() -> this.arena.allocate(64, 4));
        this.commandData = ThreadLocal.withInitial(() -> this.arena.allocate(32, 8));
        this.drawData = ThreadLocal.withInitial(() -> this.arena.allocate(56, 8));
        this.abiVersion = linker.downcallHandle(symbol(lookup, "fcr_native_abi_version"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT));
        try {
            this.abi = (int) this.abiVersion.invokeExact();
        } catch (Throwable t) {
            throw new NativeCallException("abi version call failed", t);
        }
        if (this.abi < MIN_ABI || this.abi > SUPPORTED_ABI) {
            throw new UnsatisfiedLinkError("unsupported native ABI " + this.abi + " (supported " + MIN_ABI + ".." + SUPPORTED_ABI + ")");
        }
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

        this.engineCreate = linker.downcallHandle(symbol(lookup, "fcr_engine_create"),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        this.engineDestroy = linker.downcallHandle(symbol(lookup, "fcr_engine_destroy"),
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
        this.setProfile = linker.downcallHandle(symbol(lookup, "fcr_engine_set_profile"),
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.visibilityOne = linker.downcallHandle(symbol(lookup, "fcr_engine_visibility_one"),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.visibilityBatch = linker.downcallHandle(symbol(lookup, "fcr_engine_visibility_batch"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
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
        MethodHandle modelRegister = null;
        MethodHandle fluidRegister = null;
        MethodHandle sectionCompile = null;
        MethodHandle sectionCompileWithOffsets = null;
        MethodHandle sectionCompileV2 = null;
        MethodHandle meshLayerPtr = null;
        MethodHandle meshLayerLen = null;
        MethodHandle meshLayerCopy = null;
        MethodHandle meshDestroy = null;
        MethodHandle meshVisibility = null;
        MethodHandle meshQuadCount = null;
        MethodHandle rendererBeginFrame = null;
        MethodHandle rendererAttach = null;
        MethodHandle rendererDetach = null;
        MethodHandle rendererGpuCommand = null;
        MethodHandle rendererGpuReady = null;
        MethodHandle rendererBuildLayer = null;
        MethodHandle rendererDraw = null;
        MethodHandle rendererShutdown = null;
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
            modelRegister = optionalHandle(linker, lookup, "fcr_model_register",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            fluidRegister = optionalHandle(linker, lookup, "fcr_fluid_register",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            sectionCompile = optionalHandle(linker, lookup, "fcr_section_compile",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            sectionCompileWithOffsets = optionalHandle(linker, lookup, "fcr_section_compile_with_offsets",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            sectionCompileV2 = optionalHandle(linker, lookup, "fcr_section_compile_v2",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS));
            meshLayerPtr = optionalHandle(linker, lookup, "fcr_mesh_layer_ptr",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            meshLayerLen = optionalHandle(linker, lookup, "fcr_mesh_layer_len",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT));
            meshLayerCopy = optionalHandle(linker, lookup, "fcr_mesh_layer_copy",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            meshDestroy = optionalHandle(linker, lookup, "fcr_mesh_destroy",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            meshVisibility = optionalHandle(linker, lookup, "fcr_mesh_visibility",
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            meshQuadCount = optionalHandle(linker, lookup, "fcr_mesh_quad_count",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT));
            rendererBeginFrame = optionalHandle(linker, lookup, "fcr_renderer_begin_frame",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));
            rendererAttach = optionalHandle(linker, lookup, "fcr_renderer_attach",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            rendererDetach = optionalHandle(linker, lookup, "fcr_renderer_detach",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            rendererGpuCommand = optionalHandle(linker, lookup, "fcr_renderer_gpu_command",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            rendererGpuReady = optionalHandle(linker, lookup, "fcr_renderer_gpu_ready",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT));
            rendererBuildLayer = optionalHandle(linker, lookup, "fcr_renderer_build_layer",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            rendererDraw = optionalHandle(linker, lookup, "fcr_renderer_draw",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            rendererShutdown = optionalHandle(linker, lookup, "fcr_renderer_shutdown",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        }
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
        this.modelRegister = modelRegister;
        this.fluidRegister = fluidRegister;
        this.sectionCompile = sectionCompile;
        this.sectionCompileWithOffsets = sectionCompileWithOffsets;
        this.sectionCompileV2 = sectionCompileV2;
        this.meshLayerPtr = meshLayerPtr;
        this.meshLayerLen = meshLayerLen;
        this.meshLayerCopy = meshLayerCopy;
        this.meshDestroy = meshDestroy;
        this.meshVisibility = meshVisibility;
        this.meshQuadCount = meshQuadCount;
        this.rendererBeginFrame = rendererBeginFrame;
        this.rendererAttach = rendererAttach;
        this.rendererDetach = rendererDetach;
        this.rendererGpuCommand = rendererGpuCommand;
        this.rendererGpuReady = rendererGpuReady;
        this.rendererBuildLayer = rendererBuildLayer;
        this.rendererDraw = rendererDraw;
        this.rendererShutdown = rendererShutdown;
    }

    private static MemorySegment symbol(SymbolLookup lookup, String name) {
        return lookup.find(name).orElseThrow(() -> new UnsatisfiedLinkError("native symbol missing: " + name));
    }

    private static MethodHandle optionalHandle(Linker linker, SymbolLookup lookup, String name, FunctionDescriptor descriptor) {
        return lookup.find(name).map(symbol -> linker.downcallHandle(symbol, descriptor)).orElse(null);
    }

    private static void require(Object handle, String name) {
        if (handle == null) {
            throw new NativeCallException("native function missing: " + name, null);
        }
    }

    public int abiVersion() {
        return this.abi;
    }

    /** True when the loaded library exports the optional frustum and task math functions. */
    public boolean supportsMathExtensions() {
        return this.frustumTestAabb != null && this.taskDistances != null;
    }

    /** True when the loaded library exports the Sodium pacing/batching/pre-filter ABI functions. */
    public boolean supportsPacing() {
        return this.abi >= 3
                && this.schedSetCameraMotion != null
                && this.schedReportFrameTime != null
                && this.schedSetPacingLimits != null
                && this.schedPollBatch != null
                && this.schedStats != null
                && this.sectionShouldSkip != null;
    }

    /** True when the loaded library exports the complete ABI 3 renderer surface. */
    public boolean supportsRenderer() {
        return this.abi >= 3
                && this.schedConfigure != null && this.schedAdd != null && this.schedRemove != null
                && this.schedSetCamera != null && this.schedPoll != null && this.schedSize != null
                && this.schedClear != null && this.modelRegister != null && this.fluidRegister != null
                && this.sectionCompile != null && this.meshLayerPtr != null && this.meshLayerLen != null
                && this.meshLayerCopy != null
                && this.meshDestroy != null && this.meshVisibility != null && this.meshQuadCount != null
                && this.rendererBeginFrame != null && this.rendererAttach != null
                && this.rendererDetach != null && this.rendererGpuCommand != null
                && this.rendererGpuReady != null && this.rendererBuildLayer != null
                && this.rendererDraw != null && this.rendererShutdown != null;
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
        try (Arena scoped = Arena.ofConfined()) {
            MemorySegment segment = scoped.allocate(256, 1);
            int written = (int) this.lastError.invokeExact(engine, segment, 256);
            if (written <= 0) {
                return "";
            }
            byte[] buffer = new byte[Math.min(written, 256)];
            MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, 0, buffer, 0, buffer.length);
            return new String(buffer, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "last error unavailable: " + t;
        }
    }

    // ---------------------------------------------------------------------------------------
    // ABI 3: scheduler
    // ---------------------------------------------------------------------------------------

    public void schedConfigure(MemorySegment engine, int recompileQuota, double rekeyDistanceBlocks) {
        try {
            require(this.schedConfigure, "fcr_sched_configure");
            this.schedConfigure.invokeExact(engine, recompileQuota, rekeyDistanceBlocks);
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

    /** Returns the polled task id, or -1 when the queue is empty. */
    public long schedPoll(MemorySegment engine) {
        try {
            require(this.schedPoll, "fcr_sched_poll");
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment outId = scoped.allocate(8, 8);
                MemorySegment outRecompile = scoped.allocate(4, 4);
                int found = (int) this.schedPoll.invokeExact(engine, outId, outRecompile);
                if (found == 0) {
                    return -1L;
                }
                return outId.get(ValueLayout.JAVA_LONG, 0);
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

    public void schedSetCameraMotion(MemorySegment engine,
                                     double x, double y, double z,
                                     double lookX, double lookY, double lookZ,
                                     double velX, double velY, double velZ) {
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
            throw new NativeCallException("scheduler report frame time failed", t);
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
            int count = Math.min(maxCount, Math.min(outIds.length, outRecompile.length));
            if (count <= 0) {
                return 0;
            }
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment idsSeg = scoped.allocate(ValueLayout.JAVA_LONG, count);
                MemorySegment recSeg = scoped.allocate(ValueLayout.JAVA_INT, count);
                int polled = (int) this.schedPollBatch.invokeExact(engine, idsSeg, recSeg, count, respectBudget ? 1 : 0);
                if (polled > 0) {
                    MemorySegment.copy(idsSeg, ValueLayout.JAVA_LONG, 0, outIds, 0, polled);
                    MemorySegment.copy(recSeg, ValueLayout.JAVA_INT, 0, outRecompile, 0, polled);
                }
                return polled;
            }
        } catch (Throwable t) {
            throw new NativeCallException("scheduler poll batch failed", t);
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
                MemorySegment budget = scoped.allocate(4, 4);
                MemorySegment ewma = scoped.allocate(8, 8);
                int ok = (int) this.schedStats.invokeExact(engine, queued, dedup, polled, batch, budget, ewma);
                if (ok == 0) {
                    return false;
                }
                out.queued = queued.get(ValueLayout.JAVA_LONG, 0);
                out.deduplicated = dedup.get(ValueLayout.JAVA_LONG, 0);
                out.polled = polled.get(ValueLayout.JAVA_LONG, 0);
                out.recommendedBatch = batch.get(ValueLayout.JAVA_INT, 0);
                out.uploadBudgetBytes = budget.get(ValueLayout.JAVA_INT, 0);
                out.ewmaFrameMs = ewma.get(ValueLayout.JAVA_DOUBLE, 0);
                return true;
            }
        } catch (Throwable t) {
            throw new NativeCallException("scheduler stats failed", t);
        }
    }

    /** Returns 0 = mesh, 1 = skip empty, 2 = skip fully opaque. */
    public int sectionShouldSkip(long[] opaqueWords, int nonAirBlocks) {
        try {
            require(this.sectionShouldSkip, "fcr_section_should_skip");
            if (nonAirBlocks == 0) {
                return 1;
            }
            if (opaqueWords == null || opaqueWords.length < OPAQUE_WORDS) {
                return 0;
            }
            MemorySegment input = this.singleInput.get();
            MemorySegment.copy(opaqueWords, 0, input, ValueLayout.JAVA_LONG, 0, OPAQUE_WORDS);
            return (int) this.sectionShouldSkip.invokeExact(input, nonAirBlocks);
        } catch (Throwable t) {
            throw new NativeCallException("section skip pre-filter failed", t);
        }
    }

    // ---------------------------------------------------------------------------------------
    // ABI 3: mesher and mesh storage
    // ---------------------------------------------------------------------------------------

    public int modelRegister(MemorySegment engine, int modelId, float[] positions, long[] uvs, int[] meta) {
        try {
            require(this.modelRegister, "fcr_model_register");
            int quads = meta.length / 5;
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment posSeg = scoped.allocate(Math.max(1, positions.length) * 4L, 4);
                MemorySegment uvSeg = scoped.allocate(Math.max(1, uvs.length) * 8L, 8);
                MemorySegment metaSeg = scoped.allocate(Math.max(1, meta.length) * 4L, 4);
                MemorySegment.copy(positions, 0, posSeg, ValueLayout.JAVA_FLOAT, 0, positions.length);
                MemorySegment.copy(uvs, 0, uvSeg, ValueLayout.JAVA_LONG, 0, uvs.length);
                MemorySegment.copy(meta, 0, metaSeg, ValueLayout.JAVA_INT, 0, meta.length);
                return (int) this.modelRegister.invokeExact(engine, modelId, quads, posSeg, uvSeg, metaSeg);
            }
        } catch (Throwable t) {
            throw new NativeCallException("model register failed", t);
        }
    }

    public int fluidRegister(MemorySegment engine, int fluidModelId, int layer, int colorArgb, float[] uvs) {
        try {
            require(this.fluidRegister, "fcr_fluid_register");
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment uvSeg = scoped.allocate(8 * 4L, 4);
                MemorySegment.copy(uvs, 0, uvSeg, ValueLayout.JAVA_FLOAT, 0, Math.min(8, uvs.length));
                return (int) this.fluidRegister.invokeExact(engine, fluidModelId, layer, colorArgb, uvSeg);
            }
        } catch (Throwable t) {
            throw new NativeCallException("fluid register failed", t);
        }
    }

    public long compileSection(MemorySegment engine, int sx, int sy, int sz,
                               int[] modelIds, int[] fluidIds, int[] fluidColors, byte[] heights,
                               byte[] solid, short[] light, int[] tints) {
        try {
            require(this.sectionCompile, "fcr_section_compile");
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment out = scoped.allocate(8, 8);
                MemorySegment modelsSeg = scoped.allocate(4096L * 4, 8);
                MemorySegment fluidsSeg = scoped.allocate(4096L * 4, 8);
                MemorySegment colorsSeg = scoped.allocate(4096L * 4, 8);
                MemorySegment heightsSeg = scoped.allocate(4096, 4);
                MemorySegment solidSeg = scoped.allocate(5832, 4);
                MemorySegment lightSeg = scoped.allocate(5832L * 2, 8);
                MemorySegment tintsSeg = scoped.allocate(4096L * 3 * 4, 8);
                MemorySegment.copy(modelIds, 0, modelsSeg, ValueLayout.JAVA_INT, 0, 4096);
                MemorySegment.copy(fluidIds, 0, fluidsSeg, ValueLayout.JAVA_INT, 0, 4096);
                MemorySegment.copy(fluidColors, 0, colorsSeg, ValueLayout.JAVA_INT, 0, 4096);
                MemorySegment.copy(heights, 0, heightsSeg, ValueLayout.JAVA_BYTE, 0, 4096);
                MemorySegment.copy(solid, 0, solidSeg, ValueLayout.JAVA_BYTE, 0, 5832);
                MemorySegment.copy(light, 0, lightSeg, ValueLayout.JAVA_SHORT, 0, 5832);
                MemorySegment.copy(tints, 0, tintsSeg, ValueLayout.JAVA_INT, 0, 4096 * 3);
                int ok = (int) this.sectionCompile.invokeExact(engine, out, sx, sy, sz,
                        modelsSeg, fluidsSeg, colorsSeg, heightsSeg, solidSeg, lightSeg, tintsSeg);
                if (ok <= 0) {
                    return 0L;
                }
                return out.get(ValueLayout.JAVA_LONG, 0);
            }
        } catch (Throwable t) {
            throw new NativeCallException("section compile failed", t);
        }
    }

    public long compileSectionWithOffsets(MemorySegment engine, int sx, int sy, int sz,
                                          int[] modelIds, int[] fluidIds, int[] fluidColors, byte[] heights,
                                          byte[] solid, short[] light, int[] tints, float[] offsets) {
        if (this.sectionCompileWithOffsets == null || offsets == null || offsets.length < 4096 * 3) {
            return compileSection(engine, sx, sy, sz, modelIds, fluidIds, fluidColors, heights, solid, light, tints);
        }
        try {
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment out = scoped.allocate(8, 8);
                MemorySegment modelsSeg = scoped.allocate(4096L * 4, 8);
                MemorySegment fluidsSeg = scoped.allocate(4096L * 4, 8);
                MemorySegment colorsSeg = scoped.allocate(4096L * 4, 8);
                MemorySegment heightsSeg = scoped.allocate(4096, 4);
                MemorySegment solidSeg = scoped.allocate(5832, 4);
                MemorySegment lightSeg = scoped.allocate(5832L * 2, 8);
                MemorySegment tintsSeg = scoped.allocate(4096L * 3 * 4, 8);
                MemorySegment offsetsSeg = scoped.allocate(4096L * 3 * 4, 8);
                MemorySegment.copy(modelIds, 0, modelsSeg, ValueLayout.JAVA_INT, 0, 4096);
                MemorySegment.copy(fluidIds, 0, fluidsSeg, ValueLayout.JAVA_INT, 0, 4096);
                MemorySegment.copy(fluidColors, 0, colorsSeg, ValueLayout.JAVA_INT, 0, 4096);
                MemorySegment.copy(heights, 0, heightsSeg, ValueLayout.JAVA_BYTE, 0, 4096);
                MemorySegment.copy(solid, 0, solidSeg, ValueLayout.JAVA_BYTE, 0, 5832);
                MemorySegment.copy(light, 0, lightSeg, ValueLayout.JAVA_SHORT, 0, 5832);
                MemorySegment.copy(tints, 0, tintsSeg, ValueLayout.JAVA_INT, 0, 4096 * 3);
                MemorySegment.copy(offsets, 0, offsetsSeg, ValueLayout.JAVA_FLOAT, 0, 4096 * 3);
                int ok = (int) this.sectionCompileWithOffsets.invokeExact(engine, out, sx, sy, sz,
                        modelsSeg, fluidsSeg, colorsSeg, heightsSeg, solidSeg, lightSeg, tintsSeg, offsetsSeg);
                if (ok <= 0) {
                    return 0L;
                }
                return out.get(ValueLayout.JAVA_LONG, 0);
            }
        } catch (Throwable t) {
            throw new NativeCallException("section compile with offsets failed", t);
        }
    }

    public long compileSectionV2(MemorySegment engine, int sx, int sy, int sz,
                                 int[] modelIds, int[] fluidIds, int[] fluidColors, byte[] heights,
                                 byte[] solid, short[] light, int[] tints, float[] offsets, byte[] cullMask) {
        if (this.sectionCompileV2 == null || cullMask == null || cullMask.length < 4096) {
            return compileSectionWithOffsets(engine, sx, sy, sz, modelIds, fluidIds, fluidColors, heights, solid, light, tints, offsets);
        }
        try {
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment out = scoped.allocate(8, 8);
                MemorySegment modelsSeg = scoped.allocate(4096L * 4, 8);
                MemorySegment fluidsSeg = scoped.allocate(4096L * 4, 8);
                MemorySegment colorsSeg = scoped.allocate(4096L * 4, 8);
                MemorySegment heightsSeg = scoped.allocate(4096, 4);
                MemorySegment solidSeg = scoped.allocate(5832, 4);
                MemorySegment lightSeg = scoped.allocate(5832L * 2, 8);
                MemorySegment tintsSeg = scoped.allocate(4096L * 3 * 4, 8);
                MemorySegment cullSeg = scoped.allocate(4096, 4);
                MemorySegment offsetsSeg = MemorySegment.NULL;
                MemorySegment.copy(modelIds, 0, modelsSeg, ValueLayout.JAVA_INT, 0, 4096);
                MemorySegment.copy(fluidIds, 0, fluidsSeg, ValueLayout.JAVA_INT, 0, 4096);
                MemorySegment.copy(fluidColors, 0, colorsSeg, ValueLayout.JAVA_INT, 0, 4096);
                MemorySegment.copy(heights, 0, heightsSeg, ValueLayout.JAVA_BYTE, 0, 4096);
                MemorySegment.copy(solid, 0, solidSeg, ValueLayout.JAVA_BYTE, 0, 5832);
                MemorySegment.copy(light, 0, lightSeg, ValueLayout.JAVA_SHORT, 0, 5832);
                MemorySegment.copy(tints, 0, tintsSeg, ValueLayout.JAVA_INT, 0, 4096 * 3);
                if (offsets != null && offsets.length >= 4096 * 3) {
                    offsetsSeg = scoped.allocate(4096L * 3 * 4, 8);
                    MemorySegment.copy(offsets, 0, offsetsSeg, ValueLayout.JAVA_FLOAT, 0, 4096 * 3);
                }
                MemorySegment.copy(cullMask, 0, cullSeg, ValueLayout.JAVA_BYTE, 0, 4096);
                int ok = (int) this.sectionCompileV2.invokeExact(engine, out, sx, sy, sz,
                        modelsSeg, fluidsSeg, colorsSeg, heightsSeg, solidSeg, lightSeg, tintsSeg, offsetsSeg, cullSeg);
                if (ok <= 0) {
                    return 0L;
                }
                return out.get(ValueLayout.JAVA_LONG, 0);
            }
        } catch (Throwable t) {
            throw new NativeCallException("section compile v2 failed", t);
        }
    }

    public int meshQuadCount(MemorySegment engine, long mesh, int layer) {
        try {
            require(this.meshQuadCount, "fcr_mesh_quad_count");
            return (int) this.meshQuadCount.invokeExact(engine, mesh, layer);
        } catch (Throwable t) {
            throw new NativeCallException("mesh quad count failed", t);
        }
    }

    public long meshVisibility(MemorySegment engine, long mesh) {
        try {
            require(this.meshVisibility, "fcr_mesh_visibility");
            return (long) this.meshVisibility.invokeExact(engine, mesh);
        } catch (Throwable t) {
            throw new NativeCallException("mesh visibility failed", t);
        }
    }

    public int meshDestroy(MemorySegment engine, long mesh) {
        try {
            require(this.meshDestroy, "fcr_mesh_destroy");
            return (int) this.meshDestroy.invokeExact(engine, mesh);
        } catch (Throwable t) {
            throw new NativeCallException("mesh destroy failed", t);
        }
    }

    /**
     * Copies one native mesh layer into a Java byte array (used once per GPU upload). The copy
     * happens inside Rust while the mesh-store lock is held ({@code fcr_mesh_layer_copy}), so a
     * compile worker destroying the mesh concurrently can never free the bytes mid-copy. The
     * older raw-pointer export ({@code fcr_mesh_layer_ptr}) is intentionally not used here: it
     * returned a pointer after releasing the lock, which was a use-after-free.
     */
    public byte[] meshLayerBytes(MemorySegment engine, long mesh, int layer) {
        try {
            require(this.meshLayerLen, "fcr_mesh_layer_len");
            require(this.meshLayerCopy, "fcr_mesh_layer_copy");
            int length = (int) this.meshLayerLen.invokeExact(engine, mesh, layer);
            if (length <= 0) {
                return null;
            }
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment buffer = scoped.allocate(length, 1);
                MemorySegment lenOut = scoped.allocate(4, 4);
                int copied = (int) this.meshLayerCopy.invokeExact(engine, mesh, layer, buffer, length, lenOut);
                if (copied <= 0) {
                    // Mesh destroyed (or replaced) between the length query and the copy:
                    // report "no bytes" so the caller marks the GPU resource not-ready
                    // instead of uploading a dangling buffer.
                    return null;
                }
                byte[] bytes = new byte[copied];
                MemorySegment.copy(buffer, ValueLayout.JAVA_BYTE, 0, bytes, 0, copied);
                return bytes;
            }
        } catch (Throwable t) {
            throw new NativeCallException("mesh layer copy failed", t);
        }
    }

    // ---------------------------------------------------------------------------------------
    // ABI 3: renderer
    // ---------------------------------------------------------------------------------------

    public int rendererBeginFrame(MemorySegment engine, float[] matrix, double x, double y, double z) {
        try {
            require(this.rendererBeginFrame, "fcr_renderer_begin_frame");
            MemorySegment input = this.matrixInput.get();
            MemorySegment.copy(matrix, 0, input, ValueLayout.JAVA_FLOAT, 0, 16);
            return (int) this.rendererBeginFrame.invokeExact(engine, input, x, y, z);
        } catch (Throwable t) {
            throw new NativeCallException("renderer begin frame failed", t);
        }
    }

    public int rendererAttach(MemorySegment engine, long mesh, int x, int y, int z) {
        try {
            require(this.rendererAttach, "fcr_renderer_attach");
            return (int) this.rendererAttach.invokeExact(engine, mesh, x, y, z);
        } catch (Throwable t) {
            throw new NativeCallException("renderer attach failed", t);
        }
    }

    public int rendererDetach(MemorySegment engine, long mesh) {
        try {
            require(this.rendererDetach, "fcr_renderer_detach");
            return (int) this.rendererDetach.invokeExact(engine, mesh);
        } catch (Throwable t) {
            throw new NativeCallException("renderer detach failed", t);
        }
    }

    /** Polls one GPU command into {@code out}: [op, layer, resourceId, meshHandle, size]. */
    public int rendererGpuCommand(MemorySegment engine, long[] out) {
        try {
            require(this.rendererGpuCommand, "fcr_renderer_gpu_command");
            MemorySegment segment = this.commandData.get();
            segment.fill((byte) 0);
            int ok = (int) this.rendererGpuCommand.invokeExact(engine, segment);
            if (ok == 0) {
                return 0;
            }
            int op = segment.get(ValueLayout.JAVA_INT, 0);
            out[0] = op;
            out[1] = segment.get(ValueLayout.JAVA_INT, 4);
            out[2] = segment.get(ValueLayout.JAVA_LONG, 8);
            out[3] = segment.get(ValueLayout.JAVA_LONG, 16);
            out[4] = segment.get(ValueLayout.JAVA_INT, 24) & 0xFFFF_FFFFL;
            return op;
        } catch (Throwable t) {
            throw new NativeCallException("renderer gpu command failed", t);
        }
    }

    public int rendererGpuReady(MemorySegment engine, long resourceId, boolean ok) {
        try {
            require(this.rendererGpuReady, "fcr_renderer_gpu_ready");
            return (int) this.rendererGpuReady.invokeExact(engine, resourceId, ok ? 1 : 0);
        } catch (Throwable t) {
            throw new NativeCallException("renderer gpu ready failed", t);
        }
    }

    public int rendererBuildLayer(MemorySegment engine, int layer) {
        try {
            require(this.rendererBuildLayer, "fcr_renderer_build_layer");
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment count = scoped.allocate(4, 4);
                int ok = (int) this.rendererBuildLayer.invokeExact(engine, layer, count);
                return ok == 0 ? 0 : count.get(ValueLayout.JAVA_INT, 0);
            }
        } catch (Throwable t) {
            throw new NativeCallException("renderer build layer failed", t);
        }
    }

    public boolean rendererDraw(MemorySegment engine, int index, DrawData out) {
        try {
            require(this.rendererDraw, "fcr_renderer_draw");
            MemorySegment segment = this.drawData.get();
            int ok = (int) this.rendererDraw.invokeExact(engine, index, segment);
            if (ok == 0) {
                return false;
            }
            out.layer = segment.get(ValueLayout.JAVA_INT, 0);
            out.resourceId = segment.get(ValueLayout.JAVA_LONG, 8);
            out.indexCount = segment.get(ValueLayout.JAVA_INT, 16);
            out.quadCount = segment.get(ValueLayout.JAVA_INT, 20);
            out.sectionX = segment.get(ValueLayout.JAVA_INT, 24);
            out.sectionY = segment.get(ValueLayout.JAVA_INT, 28);
            out.sectionZ = segment.get(ValueLayout.JAVA_INT, 32);
            out.bufferStartOffset = segment.get(ValueLayout.JAVA_INT, 36);
            out.bakedBufferOffset = segment.get(ValueLayout.JAVA_INT, 40);
            out.visibility = segment.get(ValueLayout.JAVA_FLOAT, 44);
            return true;
        } catch (Throwable t) {
            throw new NativeCallException("renderer draw failed", t);
        }
    }

    public int rendererShutdown(MemorySegment engine) {
        try {
            require(this.rendererShutdown, "fcr_renderer_shutdown");
            return (int) this.rendererShutdown.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("renderer shutdown failed", t);
        }
    }

    @Override
    public void close() {
        try {
            this.arena.close();
        } catch (Throwable ignored) {
            // arena already closed or used by an active call; the JVM reclaims it on exit
        }
    }
}
