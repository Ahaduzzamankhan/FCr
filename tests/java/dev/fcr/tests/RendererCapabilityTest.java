package dev.fcr.tests;

import dev.fcr.compatibility.detection.ModLookup;
import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.detection.RendererDetector;
import dev.fcr.compatibility.fallback.ModuleRegistry;
import dev.fcr.compatibility.renderers.RendererCapability;
import dev.fcr.core.optimization.ModuleState;
import dev.fcr.core.optimization.OptimizationModule;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RendererCapabilityTest {
    private static final Function<OptimizationModule, Boolean> ALL_ON = module -> true;

    @Test
    void nonTerrainAdaptersKeepEveryModuleEnabled() {
        for (String mod : new String[]{"iris", "c2me", "immediatelyfast", "lithium"}) {
            RendererCapabilities caps = RendererDetector.detect(Set.of(mod)::contains);
            assertTrue(caps.activeAdapters().contains(mod), mod + " adapter should be active");
            ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, caps, true, true, null);
            for (OptimizationModule module : OptimizationModule.values()) {
                assertEquals(ModuleState.ENABLED, registry.state(module), mod + " -> " + module.configKey());
            }
        }
    }

    @Test
    void sodiumWithIrisAndExtrasKeepsOnlySafeModules() {
        ModLookup lookup = Set.of("sodium", "sodium-extra", "iris", "lithium", "modmenu", "immediatelyfast", "c2me")::contains;
        RendererCapabilities caps = RendererDetector.detect(lookup);
        assertEquals("sodium", caps.terrainOwnerId());
        assertEquals("sodium", caps.ownerOf(RendererCapability.TERRAIN_COMPILATION));
        assertEquals("iris", caps.ownerOf(RendererCapability.SHADER_PIPELINE));
        assertEquals("c2me", caps.ownerOf(RendererCapability.WORLDGEN_SCHEDULING));
        ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, caps, true, true, null);
        assertTrue(registry.active(OptimizationModule.FRUSTUM_REUSE));
        assertTrue(registry.active(OptimizationModule.PROFILING));
        assertFalse(registry.active(OptimizationModule.SCHEDULER_QUEUE));
        assertFalse(registry.active(OptimizationModule.VISGRAPH_FAST));
        assertTrue(registry.reason(OptimizationModule.SCHEDULER_QUEUE).contains("sodium"));
    }

    @Test
    void failedAdapterProbeDoesNotAffectOtherAdapters() {
        ModLookup lookup = id -> {
            if (id.equals("iris")) {
                throw new IllegalStateException("probe boom");
            }
            return id.equals("sodium") || id.equals("lithium");
        };
        RendererCapabilities caps = RendererDetector.detect(lookup);
        assertEquals("sodium", caps.terrainOwnerId());
        assertTrue(caps.activeAdapters().contains("sodium"));
        assertTrue(caps.activeAdapters().contains("lithium"));
        assertFalse(caps.activeAdapters().contains("iris"));
        assertTrue(caps.adapterErrors().stream().anyMatch(error -> error.contains("iris") && error.contains("probe boom")),
                "adapter error should name the failed adapter: " + caps.adapterErrors());
        // Lithium is an unrelated adapter and keeps its (empty) capability set active.
        ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, caps, true, true, null);
        assertTrue(registry.active(OptimizationModule.PROFILING));
        assertEquals(ModuleState.DISABLED_FOREIGN_RENDERER, registry.state(OptimizationModule.SCHEDULER_QUEUE));
    }

    @Test
    void vanillaHasNoForeignCapabilities() {
        RendererCapabilities caps = RendererDetector.detect(Set.of("lithium", "modmenu")::contains);
        assertTrue(caps.capabilityOwners().isEmpty());
        assertTrue(caps.adapterErrors().isEmpty());
        assertTrue(caps.activeAdapters().contains("lithium"));
    }
}
