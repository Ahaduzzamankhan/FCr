package dev.fcr.compatibility.renderers;

import java.util.Set;

public interface RendererIntegration {
    String id();

    Set<RendererCapability> capabilities();

    default boolean replacesTerrainPipeline() {
        return this.capabilities().contains(RendererCapability.TERRAIN_COMPILATION);
    }
}
