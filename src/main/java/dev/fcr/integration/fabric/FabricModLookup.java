package dev.fcr.integration.fabric;

import dev.fcr.compatibility.detection.ModLookup;
import net.fabricmc.loader.api.FabricLoader;

/** Mod presence through Fabric Loader. */
public final class FabricModLookup implements ModLookup {
    @Override
    public boolean isLoaded(String modId) {
        return FabricLoader.getInstance().isModLoaded(modId);
    }
}
