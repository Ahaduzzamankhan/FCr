package dev.fcr.core.profiling;

import java.util.Arrays;

/** Ring buffer of frame times with the usual summary values: average FPS, 1% low FPS, frame times. */
public final class FrameStats {
    private final long[] samples;
    private int next;
    private int count;

    public FrameStats(int capacity) {
        this.samples = new long[Math.max(1, capacity)];
    }

    public synchronized void addFrame(long frameNanos) {
        if (frameNanos <= 0L) {
            return;
        }
        this.samples[this.next] = frameNanos;
        this.next = (this.next + 1) % this.samples.length;
        if (this.count < this.samples.length) {
            this.count++;
        }
    }

    public synchronized int sampleCount() {
        return this.count;
    }

    public synchronized double averageNanos() {
        if (this.count == 0) {
            return 0.0;
        }
        long total = 0L;
        for (int i = 0; i < this.count; i++) {
            total += this.samples[i];
        }
        return (double) total / (double) this.count;
    }

    public synchronized double averageFrameMs() {
        return this.averageNanos() / 1_000_000.0;
    }

    public synchronized double averageFps() {
        double avg = this.averageNanos();
        return avg <= 0.0 ? 0.0 : 1_000_000_000.0 / avg;
    }

    /** 1% low FPS: FPS derived from the 99th percentile (slowest) frame time in the window. */
    public synchronized double lowOnePercentFps() {
        double slow = this.percentileNanos(0.99);
        return slow <= 0.0 ? 0.0 : 1_000_000_000.0 / slow;
    }

    public synchronized double percentileFrameMs(double quantile) {
        return this.percentileNanos(quantile) / 1_000_000.0;
    }

    public synchronized double maxFrameMs() {
        long max = 0L;
        for (int i = 0; i < this.count; i++) {
            if (this.samples[i] > max) {
                max = this.samples[i];
            }
        }
        return max / 1_000_000.0;
    }

    public synchronized void reset() {
        Arrays.fill(this.samples, 0L);
        this.next = 0;
        this.count = 0;
    }

    private double percentileNanos(double quantile) {
        if (this.count == 0) {
            return 0.0;
        }
        long[] sorted = Arrays.copyOf(this.samples, this.count);
        Arrays.sort(sorted);
        double clamped = Math.max(0.0, Math.min(1.0, quantile));
        int index = (int) Math.min(sorted.length - 1L, Math.floor(clamped * sorted.length));
        return sorted[index];
    }
}
