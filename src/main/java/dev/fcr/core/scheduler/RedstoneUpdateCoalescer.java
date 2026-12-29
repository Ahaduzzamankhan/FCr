package dev.fcr.core.scheduler;

import java.util.concurrent.atomic.AtomicLong;

public final class RedstoneUpdateCoalescer {
    private static final int TABLE_SIZE = 512;
    private static final int TABLE_MASK = TABLE_SIZE - 1;

    private final long[] keys = new long[TABLE_SIZE];
    private final long[] lastSubmitNanos = new long[TABLE_SIZE];
    private final AtomicLong coalescedCount = new AtomicLong();

    public RedstoneUpdateCoalescer() {
        java.util.Arrays.fill(keys, Long.MIN_VALUE);
    }

    public boolean shouldSubmit(long sectionKey, long nowNanos, long windowNanos) {
        if (windowNanos <= 0L) {
            return true;
        }
        int slot = mix(sectionKey) & TABLE_MASK;
        synchronized (this) {
            long prevKey = keys[slot];
            if (prevKey == sectionKey) {
                long elapsed = nowNanos - lastSubmitNanos[slot];
                if (elapsed >= 0L && elapsed < windowNanos) {
                    coalescedCount.incrementAndGet();
                    return false;
                }
            }
            keys[slot] = sectionKey;
            lastSubmitNanos[slot] = nowNanos;
            return true;
        }
    }

    public long coalescedCount() {
        return coalescedCount.get();
    }

    public void reset() {
        synchronized (this) {
            java.util.Arrays.fill(keys, Long.MIN_VALUE);
            java.util.Arrays.fill(lastSubmitNanos, 0L);
        }
        coalescedCount.set(0L);
    }

    private static int mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        z = z ^ (z >>> 31);
        return (int) (z ^ (z >>> 32));
    }
}
