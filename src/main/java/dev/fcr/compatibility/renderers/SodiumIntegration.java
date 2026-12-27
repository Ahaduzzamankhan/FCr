package dev.fcr.compatibility.renderers;

/**
 * Sodium integration. Sodium owns chunk compilation and terrain extraction in 26.4, so FCR does not
 * touch those paths while Sodium is loaded. FCR keeps profiling and frustum scratch reuse, which
 * only use the public occlusion graph and culling code that Sodium still calls.
 */
public final class SodiumIntegration implements RendererIntegration {
    public static final String MOD_ID = "sodium";
    public static final SodiumIntegration INSTANCE = new SodiumIntegration();

    private SodiumIntegration() {
    }

    @Override
    public String id() {
        return MOD_ID;
    }

    @Override
    public boolean replacesTerrainPipeline() {
        return true;
    }
}
