package dev.fcr.compatibility.detection;

/** Minimal view of the loaded mod list so detection can be unit tested without the game. */
@FunctionalInterface
public interface ModLookup {
    boolean isLoaded(String modId);
}
