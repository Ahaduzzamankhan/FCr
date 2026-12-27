package dev.fcr.compatibility.ownership;

import dev.fcr.compatibility.detection.RendererCapabilities;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Platform hook that prepares the takeover of competing renderers before the module registry is
 * computed. The Fabric implementation is {@code FabricRendererTakeover}; tests can supply a fake.
 */
@FunctionalInterface
public interface PrimaryTakeover {
    /**
     * Prepares or verifies the takeover for the requested primary-renderer mode. Must not throw;
     * failures are reported as {@link TakeoverReport}.
     */
    List<TakeoverReport> prepare(boolean requestedPrimary, RendererCapabilities detected, Path configDir,
                                 Consumer<String> logger);

    /** No-op takeover used when no platform hook is installed. */
    static PrimaryTakeover none() {
        return (requestedPrimary, detected, configDir, logger) -> List.of();
    }
}
