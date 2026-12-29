package dev.fcr.compatibility.detection;

import dev.fcr.compatibility.renderers.RendererCapability;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What FCR detected at startup: which mod (if any) owns terrain rendering, which adapters are
 * active with their capabilities, which known optimization mods are present and which adapters
 * failed their probe (a failed probe only removes that adapter's capabilities).
 */
public record RendererCapabilities(String terrainOwnerId, Set<String> presentMods, List<String> optimizersPresent,
                                   List<String> activeAdapters, Map<RendererCapability, String> capabilityOwners,
                                   List<String> adapterErrors) {

    public boolean foreignTerrainOwner() {
        return this.terrainOwnerId != null;
    }

    public boolean hasMod(String modId) {
        return this.presentMods.contains(modId);
    }

    /** Adapter id that owns a capability, or null when no adapter declared it. */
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
