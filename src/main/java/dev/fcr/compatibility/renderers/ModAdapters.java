package dev.fcr.compatibility.renderers;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Independent adapters for renderer and performance mods. Every adapter declares capabilities
 * only; FCR never calls into these mods' internals, so a missing or changed mod API cannot break
 * an FCR hook or another adapter.
 */
public final class ModAdapters {
    public static final String IRIS_ID = "iris";
    public static final String EMBEDDIUM_ID = "embeddium";
    public static final String C2ME_ID = "c2me";
    public static final String LITHIUM_ID = "lithium";
    public static final String IMMEDIATELY_FAST_ID = "immediatelyfast";

    private static final Set<RendererCapability> IRIS_CAPABILITIES = EnumSet.of(RendererCapability.SHADER_PIPELINE);
    private static final Set<RendererCapability> EMBEDDIUM_CAPABILITIES = EnumSet.of(
            RendererCapability.TERRAIN_COMPILATION,
            RendererCapability.CHUNK_TASK_SCHEDULING,
            RendererCapability.TERRAIN_EXTRACTION,
            RendererCapability.VISIBILITY_COMPUTATION,
            RendererCapability.SECTION_COPY);
    private static final Set<RendererCapability> C2ME_CAPABILITIES = EnumSet.of(RendererCapability.WORLDGEN_SCHEDULING);
    private static final Set<RendererCapability> LITHIUM_CAPABILITIES = Set.of();
    private static final Set<RendererCapability> IMMEDIATELY_FAST_CAPABILITIES = EnumSet.of(RendererCapability.IMMEDIATE_BUFFERING);

    /** All adapters in detection priority order. The first terrain owner wins the owner label. */
    public static final List<RendererIntegration> ADAPTERS = List.of(
            SodiumIntegration.INSTANCE,
            new ConfigurableAdapter(EMBEDDIUM_ID, EMBEDDIUM_CAPABILITIES),
            new ConfigurableAdapter(IRIS_ID, IRIS_CAPABILITIES),
            new ConfigurableAdapter(C2ME_ID, C2ME_CAPABILITIES),
            new ConfigurableAdapter(IMMEDIATELY_FAST_ID, IMMEDIATELY_FAST_CAPABILITIES),
            new ConfigurableAdapter(LITHIUM_ID, LITHIUM_CAPABILITIES));

    private ModAdapters() {
    }

    /** A capability-only adapter for a mod without special code. */
    public record ConfigurableAdapter(String id, Set<RendererCapability> capabilities) implements RendererIntegration {
    }
}
