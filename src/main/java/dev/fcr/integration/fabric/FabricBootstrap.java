package dev.fcr.integration.fabric;

import dev.fcr.compatibility.fallback.FcrRuntime;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Path;
import java.util.function.Consumer;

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
            logger.accept("[FCR] C2ME detected: FACP generation scheduling stands down (zero generation hooks applied); all other FCR features unaffected");
        }
    }

    public static boolean c2meLoaded() {
        try {
            var loader = FabricLoader.getInstance();
            return loader.isModLoaded("c2me-fabric") || loader.isModLoaded("c2me");
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean sodiumFamilyLoaded() {
        try {
            var loader = FabricLoader.getInstance();
            return loader.isModLoaded("sodium") || loader.isModLoaded("embeddium");
        } catch (Throwable ignored) {
            return false;
        }
    }
}
