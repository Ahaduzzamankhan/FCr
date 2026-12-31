package dev.fcr.tests;

import dev.fcr.config.FcrConfig;
import dev.fcr.config.PerformanceProfile;
import dev.fcr.core.optimization.OptimizationModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FcrConfigTest {

    @Test
    void defaultsAreConservativeAndWithinBounds(@TempDir Path dir) {
        FcrConfig config = FcrConfig.load(dir.resolve("missing.properties"));
        for (OptimizationModule module : OptimizationModule.values()) {
            assertTrue(config.moduleEnabled(module), "default should enable " + module.configKey());
        }
        assertEquals(2, config.recompileQuota());
        assertEquals(8.0, config.rekeyDistanceBlocks());
        assertEquals(50, config.spinParkMicros());
        assertEquals(16, config.snapshotCacheSize());
        assertTrue(config.respectOtherRenderers());
        assertTrue(config.safeFallback());
        assertFalse(config.benchmarkMode());
        assertFalse(config.customDatapackWorldgenEnabled());
        assertEquals(30, config.benchmarkDurationSeconds());
        assertEquals(10, config.benchmarkSampleFrames());
        assertTrue(config.moduleEnabled(OptimizationModule.SODIUM_DIRECTIONAL_VISGRAPH));
        assertTrue(config.moduleEnabled(OptimizationModule.SODIUM_WORKER_PACING));
        assertTrue(config.moduleEnabled(OptimizationModule.SODIUM_REDSTONE_COALESCING));
        assertTrue(config.moduleEnabled(OptimizationModule.SODIUM_TRANSLUCENT_SORTING));
        assertFalse(FcrConfig.knownKeys().contains("renderer.primary"), "primary takeover key must be removed");
    }

    @Test
    void sodiumTogglesPersist(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("fcr.properties");
        FcrConfig config = FcrConfig.load(file);
        config.setBoolean("optimization.sodium.directionalVisGraph", false);
        config.setBoolean("optimization.sodium.translucentSorting", false);
        config.save();
        FcrConfig reloaded = FcrConfig.load(file);
        assertFalse(reloaded.moduleEnabled(OptimizationModule.SODIUM_DIRECTIONAL_VISGRAPH));
        assertFalse(reloaded.moduleEnabled(OptimizationModule.SODIUM_TRANSLUCENT_SORTING));
        assertTrue(reloaded.moduleEnabled(OptimizationModule.SODIUM_WORKER_PACING));
    }

    @Test
    void invalidAndOutOfRangeValuesFallBackSafely(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("fcr.properties");
        Files.writeString(file, String.join("\n",
                "optimization.visibility.visgraphFast=maybe",
                "scheduler.recompileQuota=9999",
                "scheduler.rekeyDistanceBlocks=not-a-number",
                "scheduler.spinParkMicros=-5",
                "memory.snapshotCacheSize=0",
                "benchmark.sampleFrames=100000",
                "unknown.key=whatever"), StandardCharsets.UTF_8);
        FcrConfig config = FcrConfig.load(file);
        assertTrue(config.moduleEnabled(OptimizationModule.VISGRAPH_FAST), "invalid boolean falls back to default");
        assertEquals(16, config.recompileQuota());
        assertEquals(8.0, config.rekeyDistanceBlocks());
        assertEquals(1, config.spinParkMicros());
        assertEquals(1, config.snapshotCacheSize());
        assertEquals(600, config.benchmarkSampleFrames());
    }

    @Test
    void saveThenLoadRoundTripsAllKeys(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config").resolve("fcr.properties");
        FcrConfig first = FcrConfig.load(file);
        first.save();
        assertTrue(Files.isRegularFile(file));
        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(text.contains("optimization.scheduler.queue=true"));
        assertTrue(text.contains("scheduler.recompileQuota=2"));
        FcrConfig second = FcrConfig.load(file);
        for (OptimizationModule module : OptimizationModule.values()) {
            assertEquals(first.moduleEnabled(module), second.moduleEnabled(module));
        }
        assertEquals(first.recompileQuota(), second.recompileQuota());
        assertEquals(first.path(), second.path());
    }

    @Test
    void workerBudgetScalesForAllCpuSizes(@TempDir Path dir) {
        FcrConfig config = FcrConfig.load(dir.resolve("missing.properties"));
        assertEquals(1, config.effectiveNativeThreads(1));
        assertEquals(1, config.effectiveNativeThreads(2));
        assertEquals(3, config.effectiveNativeThreads(4));
        assertEquals(6, config.effectiveNativeThreads(8));
        assertEquals(12, config.effectiveNativeThreads(16));
        config.setProfile(PerformanceProfile.MAX_SPEED);
        assertEquals(16, config.effectiveNativeThreads(16));
        config.setProfile(PerformanceProfile.MAX_EFFICIENCY);
        assertEquals(1, config.effectiveNativeThreads(16));
        config.setProfile(PerformanceProfile.BALANCED);
        assertEquals(96, config.effectiveNativeThreads(128));
        config.setInt("native.maxThreads", 64);
        config.setProfile(PerformanceProfile.MAX_SPEED);
        assertEquals(64, config.effectiveNativeThreads(128));
        config.setInt("native.maxThreads", 200);
        assertEquals(128, config.effectiveNativeThreads(128));
        assertEquals(Runtime.getRuntime().availableProcessors(), config.nativeMaxThreads());
    }

    @Test
    void moduleFlagCanBeDisabled(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("fcr.properties");
        FcrConfig config = FcrConfig.load(file);
        config.save();
        String text = Files.readString(file, StandardCharsets.UTF_8)
                .replace("optimization.chunk.layerArrayCache=true", "optimization.chunk.layerArrayCache=false");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        FcrConfig reloaded = FcrConfig.load(file);
        assertFalse(reloaded.moduleEnabled(OptimizationModule.LAYER_ARRAY_CACHE));
        assertTrue(reloaded.moduleEnabled(OptimizationModule.SCHEDULER_QUEUE));
    }
}
