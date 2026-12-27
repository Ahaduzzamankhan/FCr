package dev.fcr.compatibility.detection;

import java.util.List;
import java.util.Set;

/**
 * What FCR detected at startup: which mod (if any) owns terrain rendering, and which known
 * optimization mods are present.
 */
public record RendererCapabilities(String terrainOwnerId, Set<String> presentMods, List<String> optimizersPresent) {

    public boolean foreignTerrainOwner() {
        return this.terrainOwnerId != null;
    }

    public boolean hasMod(String modId) {
        return this.presentMods.contains(modId);
    }

    public String describe() {
        String owner = this.terrainOwnerId == null ? "vanilla" : this.terrainOwnerId;
        String optimizers = this.optimizersPresent.isEmpty() ? "none" : String.join(", ", this.optimizersPresent);
        return "terrain renderer: " + owner + "; detected optimization mods: " + optimizers;
    }
}
