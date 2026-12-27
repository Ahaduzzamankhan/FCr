package dev.fcr.compatibility.renderers;

public final class VanillaRendererIntegration implements RendererIntegration {
    public static final VanillaRendererIntegration INSTANCE = new VanillaRendererIntegration();

    private VanillaRendererIntegration() {
    }

    @Override
    public String id() {
        return "vanilla";
    }

    @Override
    public boolean replacesTerrainPipeline() {
        return false;
    }
}
