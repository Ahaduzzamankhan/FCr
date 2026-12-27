package dev.fcr.compatibility.renderers;

/** Generic integration for renderers that replace the vanilla terrain pipeline and have no special adapter. */
public record ForeignRendererIntegration(String id) implements RendererIntegration {
    @Override
    public boolean replacesTerrainPipeline() {
        return true;
    }
}
