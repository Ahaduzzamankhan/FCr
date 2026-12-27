package dev.fcr.core.profiling;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;

/** GC frequency, GC time, heap usage and a heap-based allocation estimate. */
public final class GcStats {
    public record Snapshot(long gcCount, long gcTimeMs, long heapUsedBytes, long heapMaxBytes, long timestampNanos) {
    }

    private final List<GarbageCollectorMXBean> collectors;

    public GcStats() {
        this.collectors = ManagementFactory.getGarbageCollectorMXBeans();
    }

    public long gcCount() {
        long total = 0L;
        for (GarbageCollectorMXBean collector : this.collectors) {
            long count = collector.getCollectionCount();
            if (count > 0L) {
                total += count;
            }
        }
        return total;
    }

    public long gcTimeMs() {
        long total = 0L;
        for (GarbageCollectorMXBean collector : this.collectors) {
            long time = collector.getCollectionTime();
            if (time > 0L) {
                total += time;
            }
        }
        return total;
    }

    public Snapshot snapshot() {
        Runtime runtime = Runtime.getRuntime();
        long used = runtime.totalMemory() - runtime.freeMemory();
        return new Snapshot(this.gcCount(), this.gcTimeMs(), used, runtime.maxMemory(), System.nanoTime());
    }
}
