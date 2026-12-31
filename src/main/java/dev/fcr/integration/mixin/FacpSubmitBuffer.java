package dev.fcr.integration.mixin;

import dev.fcr.compatibility.nativebridge.NativeEngine;

public final class FacpSubmitBuffer {
    private static final int BATCH_SIZE = 16;
    private static final long MAX_AGE_NANOS = 50_000_000L;
    private static final long[] POSITIONS = new long[BATCH_SIZE];
    private static final int[] STAGES = new int[BATCH_SIZE];
    private static final int[] LEVELS = new int[BATCH_SIZE];
    private static int length;
    private static long oldestNanos;

    private FacpSubmitBuffer() {
    }

    public static synchronized void record(long pos, int stage, int ticketLevel) {
        long now = System.nanoTime();
        if (length > 0 && now - oldestNanos >= MAX_AGE_NANOS) {
            flushLocked();
        }
        if (length == 0) {
            oldestNanos = now;
        }
        POSITIONS[length] = pos;
        STAGES[length] = stage;
        LEVELS[length] = ticketLevel;
        length++;
        if (length >= BATCH_SIZE) {
            flushLocked();
        }
    }

    public static synchronized void flush() {
        flushLocked();
    }

    public static synchronized void clear() {
        length = 0;
        oldestNanos = 0L;
    }

    private static void flushLocked() {
        int count = length;
        if (count <= 0) {
            return;
        }
        length = 0;
        oldestNanos = 0L;
        NativeEngine.facpSubmit(POSITIONS, STAGES, LEVELS, count);
    }
}
