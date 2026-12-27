package dev.fcr.integration.fabric;

import dev.fcr.compatibility.fallback.FcrRuntime;

/**
 * Handles the "Use FCr as Primary Renderer" toggle from the GUI and commands. The setting is
 * always persisted, the takeover file is prepared or removed for the next launch, and the live
 * ownership never changes in the running session (a Minecraft restart is required).
 */
public final class FcrRendererControl {
    private FcrRendererControl() {
    }

    public static String setPrimaryRenderer(boolean enabled) {
        FcrRuntime.config().setBoolean("renderer.primary", enabled);
        FcrRuntime.config().save();
        return FabricRendererTakeover.applyConfigChange(enabled, FcrRuntime.capabilities());
    }
}
