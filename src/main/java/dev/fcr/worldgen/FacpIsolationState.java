package dev.fcr.worldgen;

public final class FacpIsolationState {
    private static volatile int vanillaCap;
    private static volatile int effectiveCap = Integer.MAX_VALUE;

    private FacpIsolationState() {
    }

    public static void recordVanillaCap(int cap) {
        vanillaCap = cap;
        effectiveCap = cap;
    }

    public static void setIsolationCap(int cap) {
        effectiveCap = cap;
    }

    public static int effectiveCap() {
        return effectiveCap;
    }

    public static int vanillaCap() {
        return vanillaCap;
    }
}
