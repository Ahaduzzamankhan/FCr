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
        FcrRuntime.setTakeoverHandler(FabricRendererTakeover.INSTANCE);
        FcrRuntime.bootstrap(configDir, new FabricModLookup(), logger);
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
