package dev.fcr.compatibility.detection;

import dev.fcr.compatibility.renderers.ModAdapters;
import dev.fcr.compatibility.renderers.RendererCapability;
import dev.fcr.compatibility.renderers.RendererIntegration;
import dev.fcr.compatibility.renderers.RendererIntegrations;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Runtime renderer and mod detection. Uses only mod ids, never renderer internals. */
public final class RendererDetector {
    /** Optimization and quality mods that FCR knows about and never conflicts with. */
    public static final List<String> KNOWN_OPTIMIZERS = List.of(
            "lithium",
            "modmenu",
            "sodium-extra",
            "immediatelyfast",
            "entityculling",
            "modernfix",
            "ferritecore",
            "iris",
            "reeses-sodium-options",
            "moreculling",
            "dynamic-fps",
            "c2me",
            "c2me-fabric",
            "noisium",
            "lithium-fabric",
            "debugify",
            "embeddium");

    private RendererDetector() {
    }

    public static RendererCapabilities detect(ModLookup lookup) {
        List<RendererIntegrations.AdapterOutcome> outcomes = RendererIntegrations.probeAll(lookup);
        Set<String> present = new LinkedHashSet<>();
        List<String> optimizers = new ArrayList<>();
        for (String optimizer : KNOWN_OPTIMIZERS) {
            if (safeLoaded(lookup, optimizer)) {
                present.add(optimizer);
                optimizers.add(optimizer);
            }
        }
        List<String> activeAdapters = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        Map<RendererCapability, String> owners = new EnumMap<>(RendererCapability.class);
        String terrainOwner = null;
        for (RendererIntegrations.AdapterOutcome outcome : outcomes) {
            if (outcome.error() != null) {
                errors.add(outcome.integration().id() + ": " + outcome.error());
                continue;
            }
            if (!outcome.active()) {
                continue;
            }
            RendererIntegration integration = outcome.integration();
            activeAdapters.add(integration.id());
            Set<RendererCapability> capabilities;
            try {
                capabilities = RendererIntegrations.capabilitiesOf(integration);
            } catch (Throwable error) {
                errors.add(integration.id() + ": " + error.getClass().getSimpleName() + ": " + error.getMessage());
                continue;
            }
            for (RendererCapability capability : capabilities) {
                owners.putIfAbsent(capability, integration.id());
            }
            if (terrainOwner == null && capabilities.contains(RendererCapability.TERRAIN_COMPILATION)) {
                terrainOwner = integration.id();
            }
        }
        if (terrainOwner != null) {
            present.add(terrainOwner);
        }
        return new RendererCapabilities(terrainOwner, Collections.unmodifiableSet(present),
                Collections.unmodifiableList(optimizers), Collections.unmodifiableList(activeAdapters),
                Collections.unmodifiableMap(owners), Collections.unmodifiableList(errors));
    }

    private static boolean safeLoaded(ModLookup lookup, String modId) {
        try {
            return lookup.isLoaded(modId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** True when a mod id is one of the adapter ids FCR knows about. */
    public static boolean hasAdapter(String modId) {
        return ModAdapters.ADAPTERS.stream().anyMatch(adapter -> adapter.id().equals(modId));
    }
}
