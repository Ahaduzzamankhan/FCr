package dev.fcr.compatibility.fallback;

import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.detection.RendererDetector;
import dev.fcr.compatibility.ownership.RendererOwnership;
import dev.fcr.compatibility.renderers.RendererCapability;
import dev.fcr.compatibility.renderers.VanillaRendererIntegration;
import dev.fcr.core.optimization.ModuleState;
import dev.fcr.core.optimization.OptimizationModule;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Decides which modules run, and disables them safely. Decision order per module:
 * <ol>
 *     <li>disabled in config</li>
 *     <li>a foreign adapter owns a capability that the module's hooks would collide with</li>
 *     <li>otherwise enabled</li>
 * </ol>
 * The capability decision is per module, so unrelated modules stay active when a renderer or mod
 * adapter is present or fails. A module that throws at runtime is switched off and the vanilla path
 * is kept.
 */
public final class ModuleRegistry {
    private final EnumMap<OptimizationModule, ModuleState> states = new EnumMap<>(OptimizationModule.class);
    private final EnumMap<OptimizationModule, String> reasons = new EnumMap<>(OptimizationModule.class);
    private final boolean safeFallback;
    private final Consumer<String> logger;

    private ModuleRegistry(boolean safeFallback, Consumer<String> logger) {
        this.safeFallback = safeFallback;
        this.logger = logger == null ? message -> {
        } : logger;
    }

    /** Legacy mod-id entry point; builds capabilities through the adapter table. */
    public static ModuleRegistry compute(Function<OptimizationModule, Boolean> configFlags, Set<String> presentMods,
                                         boolean respectOtherRenderers, boolean safeFallback, Consumer<String> logger) {
        Set<String> mods = presentMods == null ? Set.of() : presentMods;
        RendererCapabilities capabilities = RendererDetector.detect(mods::contains);
        return compute(configFlags, capabilities, respectOtherRenderers, safeFallback, logger);
    }

    /** Capability-based entry point used by the runtime. */
    public static ModuleRegistry compute(Function<OptimizationModule, Boolean> configFlags,
                                         RendererCapabilities capabilities,
                                         boolean respectOtherRenderers, boolean safeFallback, Consumer<String> logger) {
        ModuleRegistry registry = new ModuleRegistry(safeFallback, logger);
        for (OptimizationModule module : OptimizationModule.values()) {
            if (!Boolean.TRUE.equals(configFlags.apply(module))) {
                registry.states.put(module, ModuleState.DISABLED_BY_CONFIG);
                registry.reasons.put(module, "disabled in " + module.configKey());
                continue;
            }
            String conflict = respectOtherRenderers ? findCapabilityConflict(module, capabilities) : null;
            if (conflict != null) {
                registry.states.put(module, ModuleState.DISABLED_FOREIGN_RENDERER);
                registry.reasons.put(module, conflict);
                continue;
            }
            registry.states.put(module, ModuleState.ENABLED);
            registry.reasons.put(module, "active");
        }
        return registry;
    }

    private static String findCapabilityConflict(OptimizationModule module, RendererCapabilities capabilities) {
        if (capabilities == null) {
            return null;
        }
        for (RendererCapability capability : module.conflictingCapabilities()) {
            String owner = capabilities.ownerOf(capability);
            if (owner != null && !VanillaRendererIntegration.ID.equals(owner)
                    && !RendererOwnership.FCR_ID.equals(owner)) {
                return "capability " + capability + " is owned by loaded mod '" + owner + "'";
            }
        }
        return null;
    }

    public boolean active(OptimizationModule module) {
        return this.states.get(module) == ModuleState.ENABLED;
    }

    public ModuleState state(OptimizationModule module) {
        ModuleState state = this.states.get(module);
        return state == null ? ModuleState.DISABLED_BY_CONFIG : state;
    }

    public String reason(OptimizationModule module) {
        return this.reasons.getOrDefault(module, "unknown");
    }

    public Map<OptimizationModule, ModuleState> states() {
        return Collections.unmodifiableMap(this.states);
    }

    public boolean safeFallback() {
        return this.safeFallback;
    }

    /** Switches a module off after an unexpected error. Only the first error per module is logged. */
    public synchronized void disableOnError(OptimizationModule module, Throwable error) {
        if (this.states.get(module) == ModuleState.DISABLED_ERROR) {
            return;
        }
        this.states.put(module, ModuleState.DISABLED_ERROR);
        this.reasons.put(module, "runtime error: " + (error == null ? "unknown" : error.getClass().getSimpleName()));
        this.logger.accept("[FCR] Module '" + module.configKey() + "' disabled after an error: "
                + (error == null ? "unknown" : error));
    }
}
