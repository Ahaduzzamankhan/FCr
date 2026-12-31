package dev.fcr.integration.mixin;

import dev.fcr.compatibility.nativebridge.NativeEngine;

final class FacpPendingTracker {
    private FacpPendingTracker() {
    }

    static boolean hasPending() {
        return NativeEngine.facpQueued() > 0;
    }
}
