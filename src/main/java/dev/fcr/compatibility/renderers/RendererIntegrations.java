package dev.fcr.compatibility.renderers;

import dev.fcr.compatibility.detection.ModLookup;

import java.util.List;

/** Chooses the renderer integration for the current mod set. */
public final class RendererIntegrations {
    /** Known renderers that replace vanilla terrain compilation and drawing. */
    public static final List<String> FOREIGN_TERRAIN_RENDERERS = List.of(
            "sodium",
            "embeddium",
            "vulkanmod",
            "bocc",
            "optifabric",
            "canvas");

    private RendererIntegrations() {
    }

    public static RendererIntegration detect(ModLookup lookup) {
        if (lookup.isLoaded(SodiumIntegration.MOD_ID)) {
            return SodiumIntegration.INSTANCE;
        }
        for (String id : FOREIGN_TERRAIN_RENDERERS) {
            if (lookup.isLoaded(id)) {
                return new ForeignRendererIntegration(id);
            }
        }
        return VanillaRendererIntegration.INSTANCE;
    }
}
