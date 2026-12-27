package dev.fcr.compatibility.renderers;

/**
 * A renderer integration. FCR never replaces a renderer. When {@link #replacesTerrainPipeline()}
 * is true, the renderer owns chunk compilation and terrain extraction, so FCR keeps only its
 * renderer-independent modules active for that renderer.
 */
public interface RendererIntegration {
    String id();

    boolean replacesTerrainPipeline();
}
