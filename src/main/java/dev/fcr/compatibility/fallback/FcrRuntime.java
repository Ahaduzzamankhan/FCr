package dev.fcr.compatibility.fallback;

import dev.fcr.compatibility.detection.ModLookup;
import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.detection.RendererDetector;
import dev.fcr.config.FcrConfig;
import dev.fcr.core.optimization.ModuleState;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.BenchmarkRecorder;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.profiling.Counters;
import dev.fcr.core.profiling.FrameStats;
import dev.fcr.core.profiling.GcStats;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Global, Fabric-free runtime state shared by mixins, commands and the benchmark sampler. */
public final class FcrRuntime {
    private static final FcrConfig FALLBACK_CONFIG = FcrConfig.load(null);
    private static final Counters COUNTERS = new Counters();
    private static final FrameStats FRAME_STATS = new FrameStats(2048);
    private static final GcStats GC_STATS = new GcStats();
    private static final BenchmarkRecorder RECORDER = new BenchmarkRecorder();
    private static final AtomicLong EPOCH = new AtomicLong();

    private static volatile FcrConfig config;
    private static volatile RendererCapabilities capabilities;
    private static volatile ModuleRegistry registry;
    private static volatile Path configDir;

    private FcrRuntime() {
    }

    /** Loads config, detects mods and computes module states. Safe to call more than once. */
    public static synchronized void bootstrap(Path configDirectory, ModLookup lookup, Consumer<String> logger) {
        if (registry != null) {
            return;
        }
        Path file = configDirectory == null ? null : configDirectory.resolve(FcrConfig.FILE_NAME);
        FcrConfig loadedConfig = FcrConfig.load(file);
        RendererCapabilities detected = RendererDetector.detect(lookup);
        ModuleRegistry registry = ModuleRegistry.compute(loadedConfig::moduleEnabled, detected.presentMods(),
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
            if (loadedConfig.debugLogModuleStates()) {
                for (OptimizationModule module : OptimizationModule.values()) {
                    logger.accept("[FCR] module " + module.configKey() + " = " + registry.state(module)
                            + " (" + registry.reason(module) + ")");
                }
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

    public static long nextEpoch() {
        return EPOCH.incrementAndGet();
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
