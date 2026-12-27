package dev.fcr.compatibility.ownership;

import dev.fcr.compatibility.renderers.RendererCapability;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable result of the primary-renderer ownership decision made once at startup.
 *
 * @param requestedPrimary    value of {@code renderer.primary} in the config
 * @param fcrActive           true only when FCr verified every requirement and owns rendering
 * @param activeRendererId    renderer that owns chunk rendering in this session ({@code fcr}, a mod id or {@code vanilla})
 * @param previousRendererId  renderer that would own rendering with the toggle OFF
 * @param capabilityOwners    effective owner of every known renderer capability
 * @param fcrOwnedCapabilities capabilities FCr owns in this session (empty unless {@code fcrActive})
 * @param detail              readable summary or the exact fallback reason
 * @param restartRequired     true when a config change needs a restart to change ownership
 * @param notes               integration notes shown in the GUI and {@code /fcr status}
 */
public record OwnershipDecision(boolean requestedPrimary, boolean fcrActive, String activeRendererId,
                                String previousRendererId, Map<RendererCapability, String> capabilityOwners,
                                Set<RendererCapability> fcrOwnedCapabilities, String detail,
                                boolean restartRequired, List<String> notes) {

    public String describe() {
        StringBuilder text = new StringBuilder();
        text.append("requested=").append(this.requestedPrimary ? "ON" : "OFF");
        text.append("; active renderer=").append(this.activeRendererId);
        text.append("; fcr ownership=").append(this.fcrActive ? "active" : "off");
        text.append("; previous renderer=").append(this.previousRendererId);
        if (this.fcrActive) {
            text.append("; owned=");
            boolean first = true;
            for (RendererCapability capability : this.fcrOwnedCapabilities) {
                if (!first) {
                    text.append(',');
                }
                text.append(capability);
                first = false;
            }
        }
        if (this.restartRequired) {
            text.append("; restart required");
        }
        return text.toString();
    }

    public String describeOwners() {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<RendererCapability, String> entry : this.capabilityOwners.entrySet()) {
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(entry.getKey()).append(" -> ").append(entry.getValue());
        }
        return text.length() == 0 ? "none" : text.toString();
    }
}
