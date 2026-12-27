package dev.fcr.tests;

import dev.fcr.compatibility.fallback.ModuleRegistry;
import dev.fcr.core.optimization.ModuleState;
import dev.fcr.core.optimization.OptimizationModule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModuleRegistryTest {
    private static final Function<OptimizationModule, Boolean> ALL_ON = module -> true;

    @Test
    void vanillaEnablesEveryModule() {
        ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, Set.of("lithium", "modmenu"), true, true, null);
        for (OptimizationModule module : OptimizationModule.values()) {
            assertEquals(ModuleState.ENABLED, registry.state(module), module.configKey());
            assertTrue(registry.active(module));
        }
    }

    @Test
    void foreignRendererDisablesOnlyVanillaPipelineModules() {
        ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, Set.of("sodium", "lithium", "modmenu", "sodium-extra"),
                true, true, null);
        for (OptimizationModule module : OptimizationModule.values()) {
            if (module.foreignRendererSafe()) {
                assertEquals(ModuleState.ENABLED, registry.state(module), module.configKey());
            } else {
                assertEquals(ModuleState.DISABLED_FOREIGN_RENDERER, registry.state(module), module.configKey());
                assertTrue(registry.reason(module).contains("sodium"));
            }
        }
        assertTrue(registry.active(OptimizationModule.FRUSTUM_REUSE));
        assertTrue(registry.active(OptimizationModule.PROFILING));
        assertFalse(registry.active(OptimizationModule.SCHEDULER_QUEUE));
    }

    @Test
    void respectOtherRenderersCanBeTurnedOff() {
        ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, Set.of("sodium"), false, true, null);
        for (OptimizationModule module : OptimizationModule.values()) {
            assertEquals(ModuleState.ENABLED, registry.state(module), module.configKey());
        }
    }

    @Test
    void configDisableWinsOverEverything() {
        Function<OptimizationModule, Boolean> flags = module -> module != OptimizationModule.VISGRAPH_FAST;
        ModuleRegistry registry = ModuleRegistry.compute(flags, Set.of("sodium"), true, true, null);
        assertEquals(ModuleState.DISABLED_BY_CONFIG, registry.state(OptimizationModule.VISGRAPH_FAST));
        assertFalse(registry.active(OptimizationModule.VISGRAPH_FAST));
    }

    @Test
    void runtimeErrorDisablesOnlyThatModuleOnce() {
        List<String> log = new ArrayList<>();
        ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, Set.of(), true, true, log::add);
        registry.disableOnError(OptimizationModule.SCHEDULER_QUEUE, new IllegalStateException("boom"));
        assertEquals(ModuleState.DISABLED_ERROR, registry.state(OptimizationModule.SCHEDULER_QUEUE));
        assertFalse(registry.active(OptimizationModule.SCHEDULER_QUEUE));
        assertTrue(registry.active(OptimizationModule.MESH_FAST_LOOKUP));
        registry.disableOnError(OptimizationModule.SCHEDULER_QUEUE, new IllegalStateException("again"));
        assertEquals(1, log.size());
        assertTrue(registry.safeFallback());
    }

    @Test
    void multipleForeignRenderersConflict() {
        for (String renderer : List.of("embeddium", "vulkanmod", "bocc", "optifabric")) {
            ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, Set.of(renderer), true, true, null);
            assertEquals(ModuleState.DISABLED_FOREIGN_RENDERER, registry.state(OptimizationModule.SCHEDULER_QUEUE), renderer);
            assertTrue(registry.active(OptimizationModule.PROFILING), renderer);
        }
    }
}
