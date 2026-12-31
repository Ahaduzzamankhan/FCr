package dev.fcr.worldgen;

import dev.fcr.compatibility.nativebridge.NativeEngine;

public final class FacpPendingTracker {
    private FacpPendingTracker() {
    }

    public static boolean hasPending() {
        return NativeEngine.facpQueued() > 0;
    }
}
