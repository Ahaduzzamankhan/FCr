package dev.fcr.core.scheduler;

import java.util.concurrent.atomic.LongAdder;

/**
 * Lightweight frame-budgeted chunk pacer for Sodium integration.
 * Tracks EWMA frame time, dynamically clamps per-frame task and upload budgets
 * to protect 1% low FPS, and records coalescing, skip, and time-to-visible metrics
 * with zero per-frame heap allocation.
 */
public final class SodiumChunkPacer {
    private static final int MIN_TASKS_PER_FRAME = 1;
    private static final int MIN_UPLOAD_BUDGET_BYTES = 16 * 1024;

    private volatile double targetFrameMs = 16.0;
    private volatile double ewmaFrameMs = 8.0;
    private volatile int maxTasksPerFrame = 16;
    private volatile int currentTasksPerFrame = 16;
    private volatile int maxUploadBudgetBytes = 2 * 1024 * 1024;
    private volatile int currentUploadBudgetBytes = 2 * 1024 * 1024;
    private volatile double ewmaTimeToVisibleMs = 0.0;

    private final LongAdder skippedEmpty = new LongAdder();
    private final LongAdder skippedOpaque = new LongAdder();
    private final LongAdder coalescedUpdates = new LongAdder();

    public void configure(double targetFrameMs, int maxTasksPerFrame, int maxUploadBudgetBytes) {
        if (Double.isFinite(targetFrameMs) && targetFrameMs >= 2.0) {
            this.targetFrameMs = targetFrameMs;
        }
        this.maxTasksPerFrame = Math.max(MIN_TASKS_PER_FRAME, maxTasksPerFrame);
        this.maxUploadBudgetBytes = Math.max(MIN_UPLOAD_BUDGET_BYTES, maxUploadBudgetBytes);
        this.currentTasksPerFrame = Math.min(this.currentTasksPerFrame, this.maxTasksPerFrame);
        this.currentUploadBudgetBytes = Math.min(this.currentUploadBudgetBytes, this.maxUploadBudgetBytes);
    }

    /**
     * Call once per frame with the measured frame duration in milliseconds.
     * Fast-attacks spikes to immediately relieve render-thread pressure.
     */
    public void onFrameEnd(double frameMs) {
        if (!Double.isFinite(frameMs) || frameMs <= 0.0) {
            return;
        }
        double current = this.ewmaFrameMs;
        double alpha = frameMs > current ? 0.35 : 0.12;
        double next = current + alpha * (frameMs - current);
        this.ewmaFrameMs = next;

        double ratio = next / this.targetFrameMs;
        if (ratio >= 1.15) {
            this.currentTasksPerFrame = MIN_TASKS_PER_FRAME;
            this.currentUploadBudgetBytes = Math.max(MIN_UPLOAD_BUDGET_BYTES, this.maxUploadBudgetBytes / 8);
        } else if (ratio >= 0.85) {
            this.currentTasksPerFrame = Math.max(MIN_TASKS_PER_FRAME, this.maxTasksPerFrame / 2);
            this.currentUploadBudgetBytes = Math.max(MIN_UPLOAD_BUDGET_BYTES, this.maxUploadBudgetBytes / 3);
        } else if (ratio >= 0.65) {
            this.currentTasksPerFrame = Math.max(MIN_TASKS_PER_FRAME, (this.maxTasksPerFrame * 3) / 4);
            this.currentUploadBudgetBytes = Math.max(MIN_UPLOAD_BUDGET_BYTES, (this.maxUploadBudgetBytes * 2) / 3);
        } else {
            this.currentTasksPerFrame = this.maxTasksPerFrame;
            this.currentUploadBudgetBytes = this.maxUploadBudgetBytes;
        }
    }

    public int allowedTasksThisFrame() {
        return this.currentTasksPerFrame;
    }

    public int uploadBudgetBytesThisFrame() {
        return this.currentUploadBudgetBytes;
    }

    public void recordSkippedEmpty() {
        this.skippedEmpty.increment();
    }

    public void recordSkippedOpaque() {
        this.skippedOpaque.increment();
    }

    public void recordCoalesced() {
        this.coalescedUpdates.increment();
    }

    public void recordTimeToVisibleMs(double latencyMs) {
        if (!Double.isFinite(latencyMs) || latencyMs < 0.0) {
            return;
        }
        double prev = this.ewmaTimeToVisibleMs;
        this.ewmaTimeToVisibleMs = prev == 0.0 ? latencyMs : prev + 0.15 * (latencyMs - prev);
    }

    public double ewmaFrameMs() {
        return this.ewmaFrameMs;
    }

    public double ewmaTimeToVisibleMs() {
        return this.ewmaTimeToVisibleMs;
    }

    public long skippedEmptyCount() {
        return this.skippedEmpty.sum();
    }

    public long skippedOpaqueCount() {
        return this.skippedOpaque.sum();
    }

    public long coalescedCount() {
        return this.coalescedUpdates.sum();
    }

    public void resetCounters() {
        this.skippedEmpty.reset();
        this.skippedOpaque.reset();
        this.coalescedUpdates.reset();
        this.ewmaTimeToVisibleMs = 0.0;
    }
}
