package dev.fcr.integration.fabric;

import dev.fcr.compatibility.fallback.FcrRuntime;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Bootstrap that only needs Fabric Loader, not game classes. The mixin config plugin calls it
 * before any mixin is applied so mixin gating sees the final module states.
 */
public final class FabricBootstrap {
    private FabricBootstrap() {
    }

    public static void bootstrap(Consumer<String> logger) {
        if (FcrRuntime.bootstrapped()) {
            return;
        }
        Path configDir = FabricLoader.getInstance().getConfigDir();
        FcrRuntime.bootstrap(configDir, new FabricModLookup(), logger);
        if (c2meLoaded()) {
            // Presence-safe: FACP generation hooks stand down entirely when C2ME is present,
            // so FCR and C2ME can never fight over chunk-generation dispatch. All other FCR
            // features (visibility offload, pacing, profiling, settings) are unaffected.
            logger.accept("[FCR] C2ME detected: FACP generation scheduling stands down (zero generation hooks applied); all other FCR features unaffected");
        }
    }

    /** True when C2ME (Fabric) is loaded, under either of its historical mod ids. */
    public static boolean c2meLoaded() {
        try {
            var loader = FabricLoader.getInstance();
            return loader.isModLoaded("c2me-fabric") || loader.isModLoaded("c2me");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** True when Sodium or Embeddium is loaded (checked through Fabric Loader mod ids only). */
    public static boolean sodiumFamilyLoaded() {
        try {
            var loader = FabricLoader.getInstance();
            return loader.isModLoaded("sodium") || loader.isModLoaded("embeddium");
        } catch (Throwable ignored) {
            return false;
        }
    }
}
