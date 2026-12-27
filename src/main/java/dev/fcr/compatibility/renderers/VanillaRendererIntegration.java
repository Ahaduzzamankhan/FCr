package dev.fcr.compatibility.renderers;

import java.util.Set;

/** Vanilla renderer: owns nothing foreign, so every FCR module can run. */
public final class VanillaRendererIntegration implements RendererIntegration {
    public static final String ID = "vanilla";
    public static final VanillaRendererIntegration INSTANCE = new VanillaRendererIntegration();

    private VanillaRendererIntegration() {
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Set<RendererCapability> capabilities() {
        return Set.of();
    }

    @Override
    public boolean replacesTerrainPipeline() {
        return false;
    }
}
