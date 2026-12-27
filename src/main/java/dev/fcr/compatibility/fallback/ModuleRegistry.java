package dev.fcr.compatibility.fallback;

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
 *     <li>conflicts with a loaded mod (for example a renderer that owns chunk compilation)</li>
 *     <li>otherwise enabled</li>
 * </ol>
 * A module that throws at runtime is switched off and the vanilla path is kept.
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

    public static ModuleRegistry compute(Function<OptimizationModule, Boolean> configFlags, Set<String> presentMods,
                                          boolean respectOtherRenderers, boolean safeFallback, Consumer<String> logger) {
        ModuleRegistry registry = new ModuleRegistry(safeFallback, logger);
        for (OptimizationModule module : OptimizationModule.values()) {
            if (!Boolean.TRUE.equals(configFlags.apply(module))) {
                registry.states.put(module, ModuleState.DISABLED_BY_CONFIG);
                registry.reasons.put(module, "disabled in " + module.configKey());
                continue;
            }
            String conflict = respectOtherRenderers ? findConflict(module, presentMods) : null;
            if (conflict != null) {
                ModuleState state = OptimizationModuleConflicts.isTerrainOwner(conflict)
                        ? ModuleState.DISABLED_FOREIGN_RENDERER
                        : ModuleState.DISABLED_CONFLICT;
                registry.states.put(module, state);
                registry.reasons.put(module, "conflicts with loaded mod '" + conflict + "'");
                continue;
            }
            registry.states.put(module, ModuleState.ENABLED);
            registry.reasons.put(module, "active");
        }
        return registry;
    }

    private static String findConflict(OptimizationModule module, Set<String> presentMods) {
        for (String conflicting : module.conflictingMods()) {
            if (presentMods.contains(conflicting)) {
                return conflicting;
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

    /** Small helper kept separate so registry logic stays free of renderer constants. */
    static final class OptimizationModuleConflicts {
        private OptimizationModuleConflicts() {
        }

        static boolean isTerrainOwner(String modId) {
            return dev.fcr.compatibility.renderers.RendererIntegrations.FOREIGN_TERRAIN_RENDERERS.contains(modId);
        }
    }
}
