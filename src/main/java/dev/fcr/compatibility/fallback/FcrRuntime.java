package dev.fcr.compatibility.fallback;

import dev.fcr.compatibility.detection.ModLookup;
import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.detection.RendererDetector;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.config.FcrConfig;
import dev.fcr.core.optimization.ModuleState;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.BenchmarkRecorder;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.profiling.Counters;
import dev.fcr.core.profiling.CpuSampler;
import dev.fcr.core.profiling.FrameStats;
import dev.fcr.core.profiling.GcStats;
import dev.fcr.core.profiling.LatencyWindow;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Global, Fabric-free runtime state shared by mixins, commands, GUI and the benchmark sampler. */
public final class FcrRuntime {
    private static final FcrConfig FALLBACK_CONFIG = FcrConfig.load(null);
    private static final Counters COUNTERS = new Counters();
    private static final FrameStats FRAME_STATS = new FrameStats(2048);
    private static final GcStats GC_STATS = new GcStats();
    private static final BenchmarkRecorder RECORDER = new BenchmarkRecorder();
    private static final LatencyWindow PREP_LATENCIES = new LatencyWindow();
    private static final LatencyWindow QUEUE_LATENCIES = new LatencyWindow();
    private static final CpuSampler CPU_SAMPLER = new CpuSampler();
    private static final AtomicLong EPOCH = new AtomicLong();

    private static volatile FcrConfig config;
    private static volatile RendererCapabilities capabilities;
    private static volatile ModuleRegistry registry;
    private static volatile Path configDir;

    private FcrRuntime() {
    }

    /** Loads config, detects mods, computes module states and starts the native engine. */
    public static synchronized void bootstrap(Path configDirectory, ModLookup lookup, Consumer<String> logger) {
        if (registry != null) {
            return;
        }
        Path file = configDirectory == null ? null : configDirectory.resolve(FcrConfig.FILE_NAME);
        FcrConfig loadedConfig = FcrConfig.load(file);
        RendererCapabilities detected = RendererDetector.detect(lookup);

        startNative(configDirectory, loadedConfig, detected, logger);
        ModuleRegistry registry = ModuleRegistry.compute(loadedConfig::moduleEnabled, detected,
                loadedConfig.respectOtherRenderers(), loadedConfig.safeFallback(), logger);
        if (file != null) {
            loadedConfig.save();
        }
        configDir = configDirectory;
        config = loadedConfig;
        capabilities = detected;
        FcrRuntime.registry = registry;
        if (logger != null) {
            logger.accept("[FCR] " + detected.describe());
            for (String error : detected.adapterErrors()) {
                logger.accept("[FCR] adapter probe failed (other adapters unaffected): " + error);
            }
            if (loadedConfig.debugLogModuleStates()) {
                for (OptimizationModule module : OptimizationModule.values()) {
                    logger.accept("[FCR] module " + module.configKey() + " = " + registry.state(module)
                            + " (" + registry.reason(module) + ")");
                }
            }
        }
    }

    private static void startNative(Path directory, FcrConfig loadedConfig, RendererCapabilities detected,
                                    Consumer<String> logger) {
        loggerNoThrow(logger, "[CFR] Starting native engine initialization...");
        loggerNoThrow(logger, "[CFR] Platform: " + NativeEngine.platformDisplay());
        loggerNoThrow(logger, "[CFR] Native library: " + NativeEngine.libraryFileName());
        try {
            NativeEngine.initialize(directory, loadedConfig.nativeEnabled(),
                    loadedConfig.effectiveNativeThreads(Runtime.getRuntime().availableProcessors()),
                    loadedConfig.profile().nativeCode(), loadedConfig.effectiveNativeBatchSize());
        } catch (Throwable error) {
            // NativeEngine is designed not to throw; this is the last safety net.
            loggerNoThrow(logger, "[CFR] native engine init error, Java fallback stays active: " + error);
        }
        boolean sodiumActive = detected != null && detected.hasMod("sodium");
        if (NativeEngine.loaded()) {
            // Every line below reads live values from the verified native handle.
            loggerNoThrow(logger, "[CFR] Native library loaded successfully.");
            loggerNoThrow(logger, "[CFR] Native library path: " + NativeEngine.libraryPath());
            loggerNoThrow(logger, "[CFR] Native bridge (FFM downcalls, ABI " + NativeEngine.abiVersion()
                    + ") initialized successfully.");
            loggerNoThrow(logger, "[CFR] Rust engine initialized successfully.");
            loggerNoThrow(logger, "[CFR] Worker pool initialized: " + NativeEngine.maxWorkers() + " workers.");
            loggerNoThrow(logger, "[CFR] Input pipeline: " + (NativeEngine.inputPipelineReady() ? "READY" : "DEGRADED"));
            loggerNoThrow(logger, "[CFR] Output pipeline: " + (NativeEngine.outputPipelineReady() ? "READY" : "DEGRADED"));
            loggerNoThrow(logger, "[CFR] Sodium integration: "
                    + (sodiumActive ? "ACTIVE" : "INACTIVE (Sodium not detected)"));
            loggerNoThrow(logger, "[CFR] CFR engine status: OPERATIONAL");
        } else {
            loggerNoThrow(logger, "[CFR] ERROR: Native engine initialization failed.");
            loggerNoThrow(logger, "[CFR] Reason: " + NativeEngine.failureReason());
            loggerNoThrow(logger, "[CFR] CFR processing: DISABLED");
            loggerNoThrow(logger, "[CFR] Sodium fallback: ACTIVE");
        }
        loggerNoThrow(logger, "[FCR] native engine: " + NativeEngine.describe());
    }

    private static void loggerNoThrow(Consumer<String> logger, String message) {
        if (logger != null) {
            try {
                logger.accept(message);
            } catch (Throwable ignored) {
                // logging must never break startup
            }
        }
    }

    public static boolean bootstrapped() {
        return registry != null;
    }

    public static FcrConfig config() {
        FcrConfig current = config;
        return current == null ? FALLBACK_CONFIG : current;
    }

    public static RendererCapabilities capabilities() {
        return capabilities;
    }

    public static ModuleRegistry registry() {
        return registry;
    }

    public static Path configDir() {
        return configDir;
    }

    public static boolean active(OptimizationModule module) {
        ModuleRegistry current = registry;
        return current != null && current.active(module);
    }

    public static ModuleState state(OptimizationModule module) {
        ModuleRegistry current = registry;
        return current == null ? ModuleState.DISABLED_BY_CONFIG : current.state(module);
    }

    public static Counters counters() {
        return COUNTERS;
    }

    public static FrameStats frameStats() {
        return FRAME_STATS;
    }

    public static GcStats gcStats() {
        return GC_STATS;
    }

    public static BenchmarkRecorder recorder() {
        return RECORDER;
    }

    public static LatencyWindow prepLatencies() {
        return PREP_LATENCIES;
    }

    public static LatencyWindow queueLatencies() {
        return QUEUE_LATENCIES;
    }

    public static CpuSampler cpuSampler() {
        return CPU_SAMPLER;
    }

    public static long nextEpoch() {
        return EPOCH.incrementAndGet();
    }

    /** Re-applies native settings from the current config (used after the GUI changes them). */
    public static synchronized void reloadNative(Consumer<String> logger) {
        FcrConfig current = config();
        try {
            NativeEngine.reconfigure(configDir, current.nativeEnabled(),
                    current.effectiveNativeThreads(Runtime.getRuntime().availableProcessors()),
                    current.profile().nativeCode(), current.effectiveNativeBatchSize());
        } catch (Throwable error) {
            loggerNoThrow(logger, "[FCR] native reconfigure error: " + error);
        }
        loggerNoThrow(logger, "[FCR] native engine: " + NativeEngine.describe());
    }

    /** Releases per-world state: native scratch/workers are recreated and latency windows cleared. */
    public static synchronized void releaseWorldResources() {
        FcrConfig current = config();
        try {
            NativeEngine.onWorldChanged(configDir, current.nativeEnabled(),
                    current.effectiveNativeThreads(Runtime.getRuntime().availableProcessors()),
                    current.profile().nativeCode(), current.effectiveNativeBatchSize());
        } catch (Throwable ignored) {
            // native fallback already active
        }
        PREP_LATENCIES.clear();
        QUEUE_LATENCIES.clear();
    }

    public static synchronized void shutdown() {
        try {
            NativeEngine.shutdown();
        } catch (Throwable ignored) {
            // best effort on shutdown
        }
        PREP_LATENCIES.clear();
        QUEUE_LATENCIES.clear();
    }

    /**
     * Handles an unexpected error in a module. With safe fallback the module is switched off and
     * the caller continues on the vanilla path; without it the error propagates.
     */
    public static void onError(OptimizationModule module, Throwable error) {
        COUNTERS.increment(Counter.HOOK_ERRORS);
        ModuleRegistry current = registry;
        if (current == null) {
            return;
        }
        if (current.safeFallback()) {
            current.disableOnError(module, error);
            return;
        }
        if (error instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (error instanceof Error fatal) {
            throw fatal;
        }
        throw new RuntimeException(error);
    }
}
