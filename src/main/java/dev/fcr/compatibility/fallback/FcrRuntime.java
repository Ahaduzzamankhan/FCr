package dev.fcr.compatibility.fallback;

import dev.fcr.compatibility.detection.ModLookup;
import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.detection.RendererDetector;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.compatibility.ownership.OwnershipDecision;
import dev.fcr.compatibility.ownership.PrimaryTakeover;
import dev.fcr.compatibility.ownership.RendererOwnership;
import dev.fcr.compatibility.ownership.TakeoverReport;
import dev.fcr.config.FcrConfig;
import dev.fcr.integration.renderer.FcrNativeRenderer;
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
    private static volatile RendererCapabilities effectiveCapabilities;
    private static volatile ModuleRegistry registry;
    private static volatile Path configDir;
    private static volatile OwnershipDecision ownership;
    private static volatile String pendingRestartReason;
    private static volatile PrimaryTakeover takeover = PrimaryTakeover.none();

    private FcrRuntime() {
    }

    /** Installs the platform takeover hook. Must be called before {@link #bootstrap}. */
    public static void setTakeoverHandler(PrimaryTakeover handler) {
        if (handler != null) {
            takeover = handler;
        }
    }

    /** Loads config, detects mods, resolves renderer ownership, computes module states and starts the native engine. */
    public static synchronized void bootstrap(Path configDirectory, ModLookup lookup, Consumer<String> logger) {
        if (registry != null) {
            return;
        }
        Path file = configDirectory == null ? null : configDirectory.resolve(FcrConfig.FILE_NAME);
        FcrConfig loadedConfig = FcrConfig.load(file);
        RendererCapabilities detected = RendererDetector.detect(lookup);

        // Renderer ownership is resolved once, before any mixin or module decision. The takeover
        // hook prepares or verifies the bypass of competing renderers and never throws.
        List<TakeoverReport> takeoverReports = List.of();
        try {
            takeoverReports = takeover.prepare(loadedConfig.primaryRenderer(), detected, configDirectory, logger);
        } catch (Throwable error) {
            loggerNoThrow(logger, "[FCR] renderer takeover hook failed: " + error);
        }
        startNative(configDirectory, loadedConfig, logger);
        OwnershipDecision decision = RendererOwnership.decide(loadedConfig.primaryRenderer(), detected,
                loadedConfig::moduleEnabled, takeoverReports, NativeEngine.supportsRenderer());
        RendererCapabilities effective = decision.fcrActive()
                ? detected.withFcrOwnership(RendererOwnership.FCR_ID)
                : detected;
        ModuleRegistry registry = ModuleRegistry.compute(loadedConfig::moduleEnabled, effective,
                loadedConfig.respectOtherRenderers(), loadedConfig.safeFallback(), logger);
        if (file != null) {
            loadedConfig.save();
        }
        configDir = configDirectory;
        config = loadedConfig;
        capabilities = detected;
        effectiveCapabilities = effective;
        ownership = decision;
        FcrRuntime.registry = registry;
        if (logger != null) {
            logger.accept("[FCR] " + detected.describe());
            logger.accept("[FCR] renderer ownership: " + decision.describe());
            logger.accept("[FCR] " + decision.detail());
            for (String note : decision.notes()) {
                logger.accept("[FCR] takeover: " + note);
            }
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

    private static void startNative(Path directory, FcrConfig loadedConfig, Consumer<String> logger) {
        try {
            NativeEngine.initialize(directory, loadedConfig.nativeEnabled(),
                    loadedConfig.effectiveNativeThreads(Runtime.getRuntime().availableProcessors()),
                    loadedConfig.profile().nativeCode(), loadedConfig.effectiveNativeBatchSize());
        } catch (Throwable error) {
            // NativeEngine is designed not to throw; this is the last safety net.
            loggerNoThrow(logger, "[FCR] native engine init error, Java fallback stays active: " + error);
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

    /** Capabilities after ownership resolution (FCr owns primary capabilities when active). */
    public static RendererCapabilities effectiveCapabilities() {
        return effectiveCapabilities;
    }

    /** The startup ownership decision; null before bootstrap. */
    public static OwnershipDecision ownership() {
        return ownership;
    }

    /** Marks that a renderer-ownership config change needs a restart to take effect. */
    public static void markRestartRequired(String reason) {
        pendingRestartReason = reason;
    }

    public static String pendingRestartReason() {
        return pendingRestartReason;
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
        if (FcrNativeRenderer.primaryActive()) {
            markRestartRequired("Native settings changed while the Rust primary renderer is active; restart Minecraft to apply them.");
            loggerNoThrow(logger, "[FCR] native settings need a restart while the Rust primary renderer is active");
            return;
        }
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
            FcrNativeRenderer.shutdown();
        } catch (Throwable ignored) {
            // renderer already released
        }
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
            FcrNativeRenderer.shutdown();
        } catch (Throwable ignored) {
            // renderer already released
        }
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
