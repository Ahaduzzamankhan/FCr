package dev.fcr.integration.fabric;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.config.FcrConfig;
import dev.fcr.core.optimization.OptimizationModule;

import java.util.ArrayList;
import java.util.List;

/**
 * Handles the "Use FCr as Primary Renderer" toggle from the GUI and commands. The setting is
 * always persisted, the takeover file is prepared or removed for the next launch, and the live
 * ownership never changes in the running session (a Minecraft restart is required).
 *
 * <p>Switching ON also enables every module that primary ownership requires (chunk queue,
 * frustum reuse, visibility, mesh lookup, layer cache, block-entity snapshot). Those modules
 * are silent prerequisites of the takeover: leaving one off made the toggle appear to do
 * nothing (ownership refused at the next launch with only a log line explaining why).</p>
 */
public final class FcrRendererControl {
    private FcrRendererControl() {
    }

    public static String setPrimaryRenderer(boolean enabled) {
        FcrConfig config = FcrRuntime.config();
        config.setBoolean("renderer.primary", enabled);
        List<String> enabledNow = new ArrayList<>();
        if (enabled) {
            for (OptimizationModule module : OptimizationModule.values()) {
                if (module.primaryRendererRequired() && !config.moduleEnabled(module)) {
                    config.setBoolean(module.configKey(), true);
                    enabledNow.add(module.displayName());
                }
            }
        }
        config.save();
        String message = FabricRendererTakeover.applyConfigChange(enabled, FcrRuntime.capabilities());
        if (!enabledNow.isEmpty()) {
            message += " Also enabled required modules: " + String.join(", ", enabledNow) + ".";
        }
        return message;
    }
}
