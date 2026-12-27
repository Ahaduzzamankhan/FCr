package dev.fcr.compatibility.renderers;

import java.util.EnumSet;
import java.util.Set;

/**
 * Sodium adapter. Sodium owns chunk compilation, scheduling, extraction, visibility and section
 * snapshots. FCR skips its terrain-pipeline modules and keeps renderer-independent modules
 * (frustum scratch reuse, profiling) active. FCR reuses Sodium's results and adds no GPU resources.
 */
public final class SodiumIntegration implements RendererIntegration {
    public static final String MOD_ID = "sodium";
    public static final SodiumIntegration INSTANCE = new SodiumIntegration();
    private static final Set<RendererCapability> CAPABILITIES = EnumSet.of(
            RendererCapability.TERRAIN_COMPILATION,
            RendererCapability.CHUNK_TASK_SCHEDULING,
            RendererCapability.TERRAIN_EXTRACTION,
            RendererCapability.VISIBILITY_COMPUTATION,
            RendererCapability.SECTION_COPY);

    private SodiumIntegration() {
    }

    @Override
    public String id() {
        return MOD_ID;
    }

    @Override
    public Set<RendererCapability> capabilities() {
        return CAPABILITIES;
    }
}
