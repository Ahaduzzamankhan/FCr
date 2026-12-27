package dev.fcr.core.profiling;

import java.util.Arrays;

/**
 * Bounded window of latency samples in nanoseconds. Samples are recorded by worker threads and
 * drained once per benchmark row on the render thread. Old samples are dropped when full, so the
 * memory use is fixed and the window can never grow without limit.
 */
public final class LatencyWindow {
    private static final int DEFAULT_CAPACITY = 2048;
    private final long[] samples;
    private int size;

    public LatencyWindow() {
        this(DEFAULT_CAPACITY);
    }

    public LatencyWindow(int capacity) {
        this.samples = new long[Math.max(16, capacity)];
    }

    public synchronized void record(long nanos) {
        if (nanos <= 0L) {
            return;
        }
        if (this.size == this.samples.length) {
            // Drop the oldest half so the window stays bounded without allocating per sample.
            int keep = this.samples.length / 2;
            System.arraycopy(this.samples, this.samples.length - keep, this.samples, 0, keep);
            this.size = keep;
        }
        this.samples[this.size++] = nanos;
    }

    /** Returns a copy of the samples collected since the last drain and clears the window. */
    public synchronized long[] drain() {
        if (this.size == 0) {
            return new long[0];
        }
        long[] copy = Arrays.copyOf(this.samples, this.size);
        this.size = 0;
        return copy;
    }

    public synchronized int size() {
        return this.size;
    }

    public synchronized void clear() {
        this.size = 0;
    }

    public static double averageMs(long[] nanos) {
        if (nanos == null || nanos.length == 0) {
            return 0.0;
        }
        long total = 0L;
        for (long value : nanos) {
            total += Math.max(0L, value);
        }
        return total / (double) nanos.length / 1_000_000.0;
    }

    /** Percentile latency in milliseconds (sorted copy; 0 when there are no samples). */
    public static double percentileMs(long[] nanos, double quantile) {
        if (nanos == null || nanos.length == 0) {
            return 0.0;
        }
        long[] sorted = Arrays.copyOf(nanos, nanos.length);
        Arrays.sort(sorted);
        double clamped = Math.max(0.0, Math.min(1.0, quantile));
        int index = (int) Math.min(sorted.length - 1L, Math.floor(clamped * sorted.length));
        return sorted[index] / 1_000_000.0;
    }
}
