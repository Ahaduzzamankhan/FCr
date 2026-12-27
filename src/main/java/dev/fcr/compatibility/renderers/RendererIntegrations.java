package dev.fcr.compatibility.renderers;

import dev.fcr.compatibility.detection.ModLookup;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Detects renderer and mod adapters. Each adapter is probed independently and can fail alone. */
public final class RendererIntegrations {
    /** Known renderers that replace vanilla terrain compilation and drawing. */
    public static final List<String> FOREIGN_TERRAIN_RENDERERS = List.of(
            "sodium",
            "embeddium",
            "vulkanmod",
            "bocc",
            "optifabric",
            "canvas");

    /** Result of probing one adapter; a probe error never affects other adapters. */
    public record AdapterOutcome(RendererIntegration integration, boolean active, String error) {
        public static AdapterOutcome active(RendererIntegration integration) {
            return new AdapterOutcome(integration, true, null);
        }

        public static AdapterOutcome inactive(RendererIntegration integration) {
            return new AdapterOutcome(integration, false, null);
        }

        public static AdapterOutcome failed(RendererIntegration integration, Throwable error) {
            String message = error == null ? "unknown" : error.getClass().getSimpleName() + ": " + error.getMessage();
            return new AdapterOutcome(integration, false, message);
        }
    }

    private RendererIntegrations() {
    }

    /** Probes every adapter independently. A throwing adapter is recorded and skipped. */
    public static List<AdapterOutcome> probeAll(ModLookup lookup) {
        List<AdapterOutcome> outcomes = new ArrayList<>();
        for (RendererIntegration adapter : ModAdapters.ADAPTERS) {
            outcomes.add(probe(adapter, lookup));
        }
        for (String id : FOREIGN_TERRAIN_RENDERERS) {
            if (ModAdapters.ADAPTERS.stream().anyMatch(a -> a.id().equals(id))) {
                continue;
            }
            RendererIntegration adapter = new ForeignRendererIntegration(id);
            outcomes.add(probe(adapter, lookup));
        }
        return outcomes;
    }

    private static AdapterOutcome probe(RendererIntegration adapter, ModLookup lookup) {
        try {
            return lookup.isLoaded(adapter.id()) ? AdapterOutcome.active(adapter) : AdapterOutcome.inactive(adapter);
        } catch (Throwable error) {
            return AdapterOutcome.failed(adapter, error);
        }
    }

    /** All active adapters (plus vanilla when no adapter owns terrain). */
    public static List<RendererIntegration> detectAll(ModLookup lookup) {
        List<RendererIntegration> active = new ArrayList<>();
        for (AdapterOutcome outcome : probeAll(lookup)) {
            if (outcome.active()) {
                active.add(outcome.integration());
            }
        }
        return active;
    }

    /** Highest-priority terrain-owning adapter, or the vanilla integration when none owns terrain. */
    public static RendererIntegration detect(ModLookup lookup) {
        for (RendererIntegration adapter : detectAll(lookup)) {
            if (adapter.replacesTerrainPipeline()) {
                return adapter;
            }
        }
        return VanillaRendererIntegration.INSTANCE;
    }

    public static Set<RendererCapability> capabilitiesOf(RendererIntegration integration) {
        Set<RendererCapability> caps = integration.capabilities();
        return caps == null ? Set.of() : caps;
    }
}
