package dev.fcr.compatibility.detection;

import dev.fcr.compatibility.renderers.RendererIntegration;
import dev.fcr.compatibility.renderers.RendererIntegrations;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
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
            "noisium",
            "lithium-fabric",
            "debugify");

    private RendererDetector() {
    }

    public static RendererCapabilities detect(ModLookup lookup) {
        RendererIntegration integration = RendererIntegrations.detect(lookup);
        Set<String> present = new LinkedHashSet<>();
        List<String> optimizers = new ArrayList<>();
        for (String optimizer : KNOWN_OPTIMIZERS) {
            if (lookup.isLoaded(optimizer)) {
                present.add(optimizer);
                optimizers.add(optimizer);
            }
        }
        if (integration.replacesTerrainPipeline()) {
            present.add(integration.id());
        }
        String owner = integration.replacesTerrainPipeline() ? integration.id() : null;
        return new RendererCapabilities(owner, Collections.unmodifiableSet(present),
                Collections.unmodifiableList(optimizers));
    }
}
