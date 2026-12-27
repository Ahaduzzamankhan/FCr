package dev.fcr.compatibility.renderers;

import java.util.Set;

/**
 * A renderer or mod adapter. FCR never replaces a renderer: an adapter only declares which
 * capabilities the foreign mod owns. Modules whose hooks would collide with an owned capability
 * are skipped for that module alone; everything else stays active.
 */
public interface RendererIntegration {
    String id();

    Set<RendererCapability> capabilities();

    /** True when the adapter owns chunk compilation, i.e. vanilla terrain rendering is replaced. */
    default boolean replacesTerrainPipeline() {
        return this.capabilities().contains(RendererCapability.TERRAIN_COMPILATION);
    }
}
