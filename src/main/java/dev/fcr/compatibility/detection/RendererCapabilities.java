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

    /**
     * Returns a copy where FCr owns every primary rendering capability. Used when FCr took over
     * as primary renderer, so module gating sees no foreign conflict for the bypassed parts while
     * foreign non-rendering capabilities (shaders, immediate buffering, worldgen) stay untouched.
     */
    public RendererCapabilities withFcrOwnership(String fcrId) {
        Map<RendererCapability, String> owners = new java.util.EnumMap<>(RendererCapability.class);
        owners.putAll(this.capabilityOwners);
        for (RendererCapability capability : RendererCapability.PRIMARY_CAPABILITIES) {
            owners.put(capability, fcrId);
        }
        return new RendererCapabilities(fcrId, this.presentMods, this.optimizersPresent, this.activeAdapters,
                java.util.Collections.unmodifiableMap(owners), this.adapterErrors);
    }

    public String describe() {
        String owner = this.terrainOwnerId == null ? "vanilla" : this.terrainOwnerId;
        String optimizers = this.optimizersPresent.isEmpty() ? "none" : String.join(", ", this.optimizersPresent);
        String adapters = this.activeAdapters.isEmpty() ? "none" : String.join(", ", this.activeAdapters);
        return "terrain renderer: " + owner + "; detected optimization mods: " + optimizers + "; adapters: " + adapters;
    }
}
