package dev.fcr.compatibility.detection;

import dev.fcr.compatibility.renderers.RendererCapability;

import java.util.List;
import java.util.Map;
import java.util.Set;

public record RendererCapabilities(String terrainOwnerId, Set<String> presentMods, List<String> optimizersPresent,
                                   List<String> activeAdapters, Map<RendererCapability, String> capabilityOwners,
                                   List<String> adapterErrors) {

    public boolean foreignTerrainOwner() {
        return this.terrainOwnerId != null;
    }

    public boolean hasMod(String modId) {
        return this.presentMods.contains(modId);
    }

    public String ownerOf(RendererCapability capability) {
        return this.capabilityOwners.get(capability);
    }

    public Set<RendererCapability> foreignCapabilities() {
        return this.capabilityOwners.keySet();
    }

    public String describe() {
        String owner = this.terrainOwnerId == null ? "vanilla" : this.terrainOwnerId;
        String optimizers = this.optimizersPresent.isEmpty() ? "none" : String.join(", ", this.optimizersPresent);
        String adapters = this.activeAdapters.isEmpty() ? "none" : String.join(", ", this.activeAdapters);
        return "terrain renderer: " + owner + "; detected optimization mods: " + optimizers + "; adapters: " + adapters;
    }
}
