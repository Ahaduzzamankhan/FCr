package dev.fcr.compatibility.ownership;

import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.renderers.RendererCapability;
import dev.fcr.compatibility.renderers.VanillaRendererIntegration;
import dev.fcr.core.optimization.OptimizationModule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Pure ownership planner. FCr only becomes the active primary renderer when:
 * <ol>
 *     <li>{@code renderer.primary} is ON,</li>
 *     <li>every module that implements an FCr-owned capability is enabled,</li>
 *     <li>every renderer that currently owns one of those capabilities has an {@code APPLIED} or
 *     {@code NOT_NEEDED} takeover report (verified, not just detected).</li>
 * </ol>
 * If any condition fails, the previous renderer keeps ownership and FCr reports the exact reason.
 * No partial takeover is possible because the decision is all-or-nothing.
 */
public final class RendererOwnership {
    public static final String FCR_ID = "fcr";
    public static final String VANILLA_ID = VanillaRendererIntegration.ID;

    private RendererOwnership() {
    }

    public static OwnershipDecision decide(boolean requestedPrimary, RendererCapabilities detected,
                                            Function<OptimizationModule, Boolean> configEnabled,
                                            List<TakeoverReport> takeoverReports) {
        return decide(requestedPrimary, detected, configEnabled, takeoverReports, true);
    }

    /**
     * Ownership planner with native renderer readiness. FCR refuses primary ownership when the
     * Rust renderer ABI is not loaded; the previous renderer keeps ownership in that case.
     */
    public static OwnershipDecision decide(boolean requestedPrimary, RendererCapabilities detected,
                                            Function<OptimizationModule, Boolean> configEnabled,
                                            List<TakeoverReport> takeoverReports,
                                            boolean nativeRendererReady) {
        RendererCapabilities caps = detected == null ? emptyCapabilities() : detected;
        List<TakeoverReport> reports = takeoverReports == null ? List.of() : takeoverReports;
        Function<OptimizationModule, Boolean> enabled = configEnabled == null ? module -> Boolean.TRUE : configEnabled;

        String previous = caps.terrainOwnerId() == null ? VANILLA_ID : caps.terrainOwnerId();
        Map<RendererCapability, String> baseOwners = new EnumMap<>(RendererCapability.class);
        baseOwners.putAll(caps.capabilityOwners());
        Map<RendererCapability, String> immutableBase = Collections.unmodifiableMap(baseOwners);

        List<String> notes = new ArrayList<>();
        boolean restartRequired = false;
        for (TakeoverReport report : reports) {
            notes.add(report.rendererId() + ": " + report.outcome() + " - " + report.detail());
            if (report.needsRestart()) {
                restartRequired = true;
            }
        }

        if (!requestedPrimary) {
            String detail = "FCr primary renderer is OFF; " + previous + " keeps rendering ownership.";
            return new OwnershipDecision(false, false, previous, previous, immutableBase, Set.of(), detail,
                    restartRequired, Collections.unmodifiableList(notes));
        }

        List<String> blockers = new ArrayList<>();
        if (!nativeRendererReady) {
            blockers.add("native Rust terrain renderer is not loaded (ABI 3 with renderer exports is required)");
        }
        for (OptimizationModule module : OptimizationModule.values()) {
            if (module.primaryRendererRequired() && !Boolean.TRUE.equals(enabled.apply(module))) {
                blockers.add("required module " + module.configKey() + " is disabled");
            }
        }

        Set<String> requiredTakeover = requiredForeignOwners(baseOwners);
        for (String owner : requiredTakeover) {
            TakeoverReport match = null;
            for (TakeoverReport report : reports) {
                if (report.rendererId().equals(owner)) {
                    match = report;
                    break;
                }
            }
            if (match == null) {
                blockers.add("no takeover integration reported for renderer '" + owner + "'");
            } else if (!match.satisfied()) {
                blockers.add(owner + " takeover " + match.outcome() + ": " + match.detail());
            }
        }
        for (TakeoverReport report : reports) {
            if (!report.satisfied() && !requiredTakeover.contains(report.rendererId())) {
                if (report.needsRestart()) {
                    blockers.add(report.rendererId() + ": " + report.detail());
                }
            }
        }

        if (!blockers.isEmpty()) {
            String detail = "FCr could not initialize as primary renderer; " + previous
                    + " keeps ownership. " + String.join("; ", blockers);
            return new OwnershipDecision(true, false, previous, previous, immutableBase, Set.of(), detail,
                    restartRequired, Collections.unmodifiableList(notes));
        }

        Map<RendererCapability, String> owned = new EnumMap<>(baseOwners);
        Set<RendererCapability> fcrCapabilities = EnumSet.noneOf(RendererCapability.class);
        for (RendererCapability capability : RendererCapability.PRIMARY_CAPABILITIES) {
            owned.put(capability, FCR_ID);
            fcrCapabilities.add(capability);
        }
        String detail = "FCr is the primary renderer and owns " + fcrCapabilities.size()
                + " rendering capabilities." + (VANILLA_ID.equals(previous) ? "" : " Overlap of '" + previous + "' is bypassed.");
        return new OwnershipDecision(true, true, FCR_ID, previous, Collections.unmodifiableMap(owned),
                Collections.unmodifiableSet(fcrCapabilities), detail, restartRequired,
                Collections.unmodifiableList(notes));
    }

    /** Renderers that own at least one capability FCr needs to take over. */
    public static Set<String> requiredForeignOwners(Map<RendererCapability, String> owners) {
        Set<String> result = new LinkedHashSet<>();
        if (owners == null) {
            return result;
        }
        for (RendererCapability capability : RendererCapability.PRIMARY_CAPABILITIES) {
            String owner = owners.get(capability);
            if (owner != null && !VANILLA_ID.equals(owner) && !FCR_ID.equals(owner)) {
                result.add(owner);
            }
        }
        return result;
    }

    public static Set<String> requiredForeignOwners(RendererCapabilities capabilities) {
        return requiredForeignOwners(capabilities == null ? Map.of() : capabilities.capabilityOwners());
    }

    private static RendererCapabilities emptyCapabilities() {
        return new RendererCapabilities(null, Set.of(), List.of(), List.of(), Map.of(), List.of());
    }
}
