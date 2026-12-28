package dev.fcr.tests;

import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.detection.RendererDetector;
import dev.fcr.compatibility.fallback.ModuleRegistry;
import dev.fcr.compatibility.ownership.OwnershipDecision;
import dev.fcr.compatibility.ownership.RendererOwnership;
import dev.fcr.compatibility.ownership.TakeoverReport;
import dev.fcr.compatibility.ownership.TakeoverReport.Outcome;
import dev.fcr.compatibility.renderers.RendererCapability;
import dev.fcr.core.optimization.OptimizationModule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RendererOwnershipTest {
    private static final Function<OptimizationModule, Boolean> ALL_ON = module -> true;

    private static RendererCapabilities detect(String... mods) {
        Set<String> set = Set.of(mods);
        return RendererDetector.detect(set::contains);
    }

    @Test
    void defaultOffKeepsVanillaOwnership() {
        RendererCapabilities caps = detect();
        OwnershipDecision decision = RendererOwnership.decide(false, caps, ALL_ON, List.of());
        assertFalse(decision.requestedPrimary());
        assertFalse(decision.fcrActive());
        assertEquals(RendererOwnership.VANILLA_ID, decision.activeRendererId());
        assertTrue(decision.fcrOwnedCapabilities().isEmpty());
        assertTrue(decision.capabilityOwners().isEmpty());
    }

    @Test
    void offWithSodiumLeavesSodiumInControl() {
        RendererCapabilities caps = detect("sodium", "lithium");
        OwnershipDecision decision = RendererOwnership.decide(false, caps, ALL_ON,
                List.of(new TakeoverReport("sodium", Outcome.APPLIED, "ignored when off")));
        assertFalse(decision.fcrActive());
        assertEquals("sodium", decision.activeRendererId());
        assertEquals("sodium", decision.capabilityOwners().get(RendererCapability.TERRAIN_COMPILATION));
    }

    @Test
    void onWithoutCompetingRendererTakesOwnership() {
        OwnershipDecision decision = RendererOwnership.decide(true, detect("lithium", "c2me"), ALL_ON, List.of());
        assertTrue(decision.fcrActive());
        assertEquals(RendererOwnership.FCR_ID, decision.activeRendererId());
        assertEquals(RendererOwnership.VANILLA_ID, decision.previousRendererId());
        assertEquals(RendererCapability.PRIMARY_CAPABILITIES, decision.fcrOwnedCapabilities());
        for (RendererCapability capability : RendererCapability.PRIMARY_CAPABILITIES) {
            assertEquals(RendererOwnership.FCR_ID, decision.capabilityOwners().get(capability));
        }
    }

    @Test
    void onPreservesNonRenderingForeignCapabilities() {
        RendererCapabilities caps = detect("iris", "c2me", "immediatelyfast", "lithium");
        OwnershipDecision decision = RendererOwnership.decide(true, caps, ALL_ON, List.of());
        assertTrue(decision.fcrActive());
        assertEquals("iris", decision.capabilityOwners().get(RendererCapability.SHADER_PIPELINE));
        assertEquals("c2me", decision.capabilityOwners().get(RendererCapability.WORLDGEN_SCHEDULING));
        assertEquals("immediatelyfast", decision.capabilityOwners().get(RendererCapability.IMMEDIATE_BUFFERING));
    }

    @Test
    void onWithSodiumNeedsVerifiedAppliedTakeover() {
        RendererCapabilities caps = detect("sodium");
        OwnershipDecision applied = RendererOwnership.decide(true, caps, ALL_ON,
                List.of(new TakeoverReport("sodium", Outcome.APPLIED, "bypassed")));
        assertTrue(applied.fcrActive());
        assertEquals(RendererOwnership.FCR_ID, applied.activeRendererId());
        assertEquals(RendererOwnership.FCR_ID, applied.capabilityOwners().get(RendererCapability.TERRAIN_COMPILATION));
        assertEquals("sodium", applied.previousRendererId());

        OwnershipDecision pending = RendererOwnership.decide(true, caps, ALL_ON,
                List.of(new TakeoverReport("sodium", Outcome.PENDING_RESTART, "restart")));
        assertFalse(pending.fcrActive());
        assertEquals("sodium", pending.activeRendererId());
        assertTrue(pending.restartRequired());
        assertTrue(pending.detail().contains("pending") || pending.detail().contains("PENDING_RESTART"));
        assertEquals("sodium", pending.capabilityOwners().get(RendererCapability.TERRAIN_COMPILATION));
    }

    @Test
    void primaryRequiresNativeRendererWithoutNativeOwnership() {
        OwnershipDecision decision = RendererOwnership.decide(true, detect(), ALL_ON, List.of(), false);
        assertFalse(decision.fcrActive());
        assertEquals(RendererOwnership.VANILLA_ID, decision.activeRendererId());
        assertTrue(decision.detail().contains("native Rust terrain renderer"), decision.detail());
    }

    @Test
    void unsupportedTakeoverFallsBackToPreviousRenderer() {
        RendererCapabilities caps = detect("vulkanmod");
        OwnershipDecision decision = RendererOwnership.decide(true, caps, ALL_ON,
                List.of(new TakeoverReport("vulkanmod", Outcome.UNSUPPORTED, "no API")));
        assertFalse(decision.fcrActive());
        assertEquals("vulkanmod", decision.activeRendererId());
        assertFalse(decision.fcrOwnedCapabilities().size() > 0);
        assertTrue(decision.detail().contains("UNSUPPORTED"));
    }

    @Test
    void missingTakeoverReportFallsBack() {
        OwnershipDecision decision = RendererOwnership.decide(true, detect("sodium"), ALL_ON, List.of());
        assertFalse(decision.fcrActive());
        assertEquals("sodium", decision.activeRendererId());
        assertTrue(decision.detail().contains("no takeover integration"));
    }

    @Test
    void disabledRequiredModuleBlocksOwnership() {
        Function<OptimizationModule, Boolean> flags = module -> module != OptimizationModule.VISGRAPH_FAST;
        OwnershipDecision decision = RendererOwnership.decide(true, detect(), flags, List.of());
        assertFalse(decision.fcrActive());
        assertEquals("vanilla", decision.activeRendererId());
        assertTrue(decision.detail().contains(OptimizationModule.VISGRAPH_FAST.configKey()));
    }

    @Test
    void effectiveCapabilitiesEnableModulesWhenFcrOwnsRendering() {
        RendererCapabilities sodium = detect("sodium", "lithium");
        OwnershipDecision decision = RendererOwnership.decide(true, sodium, ALL_ON,
                List.of(new TakeoverReport("sodium", Outcome.APPLIED, "bypassed")));
        RendererCapabilities effective = sodium.withFcrOwnership(RendererOwnership.FCR_ID);
        ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, effective, true, true, null);
        for (OptimizationModule module : OptimizationModule.values()) {
            assertTrue(registry.active(module), "module should be active when FCr owns: " + module);
        }
        assertTrue(decision.fcrActive());
    }

    @Test
    void effectiveCapabilitiesStillGateWhenFcrIsOff() {
        RendererCapabilities sodium = detect("sodium");
        OwnershipDecision decision = RendererOwnership.decide(false, sodium, ALL_ON, List.of());
        ModuleRegistry registry = ModuleRegistry.compute(ALL_ON, sodium, true, true, null);
        assertFalse(decision.fcrActive());
        assertFalse(registry.active(OptimizationModule.VISGRAPH_FAST));
        assertTrue(registry.active(OptimizationModule.PROFILING));
    }
}
