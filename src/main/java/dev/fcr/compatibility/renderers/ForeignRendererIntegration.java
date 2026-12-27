package dev.fcr.compatibility.renderers;

import java.util.EnumSet;
import java.util.Set;

/** Generic adapter for renderers that replace the vanilla terrain pipeline and have no special adapter. */
public record ForeignRendererIntegration(String id) implements RendererIntegration {
    private static final Set<RendererCapability> CAPABILITIES = EnumSet.of(
            RendererCapability.TERRAIN_COMPILATION,
            RendererCapability.CHUNK_TASK_SCHEDULING,
            RendererCapability.TERRAIN_EXTRACTION,
            RendererCapability.VISIBILITY_COMPUTATION,
            RendererCapability.SECTION_COPY);

    @Override
    public Set<RendererCapability> capabilities() {
        return CAPABILITIES;
    }
}
