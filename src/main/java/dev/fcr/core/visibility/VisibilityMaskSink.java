package dev.fcr.core.visibility;

/** Implemented by the mixin on the game's visibility table so the fast resolver can write its result. */
public interface VisibilityMaskSink {
    /**
     * Replaces the 6x6 pair table with the given 36-bit mask. Bit {@code a + b * 6} tells whether
     * face a and face b can see each other.
     */
    void fcr$applyPairMask(long pairMask);
}
