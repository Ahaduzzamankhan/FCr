package dev.fcr.compatibility.detection;

@FunctionalInterface
public interface ModLookup {
    boolean isLoaded(String modId);
}
