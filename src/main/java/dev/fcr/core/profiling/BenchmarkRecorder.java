package dev.fcr.core.profiling;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Writes one CSV row every N rendered frames: frame timing, heap, GC deltas and FCR counters.
 * All work happens on the caller's thread and only once per sample window. Does nothing when
 * not started.
 */
public final class BenchmarkRecorder implements AutoCloseable {
    public static final String HEADER = "time_ms,window_frames,avg_fps,low_1pct_fps,avg_frame_ms,max_frame_ms,"
            + "heap_used_mb,heap_delta_mb,gc_count,gc_time_ms,tasks_added,tasks_polled,tasks_dropped,"
            + "compiles,recompiles,compile_avg_ms,visgraph_resolves,snapshot_reused,snapshot_copies,"
            + "frustum_reused,spin_parks";

    private BufferedWriter writer;
    private Path path;
    private boolean active;
    private int sampleFrames = 10;

    private long startNanos;
    private int windowFrames;
    private long windowNanos;
    private long windowMaxNanos;
    private long prevHeap;
    private long prevGcCount;
    private long prevGcTimeMs;
    private long prevTasksAdded;
    private long prevTasksPolled;
    private long prevTasksDropped;
    private long prevCompiles;
    private long prevRecompiles;
    private long prevCompileNanos;
    private long prevVisgraph;
    private long prevSnapshotReused;
    private long prevSnapshotCopies;
    private long prevFrustumReused;
    private long prevSpinParks;

    public synchronized boolean start(Path file, int framesPerSample) {
        this.close();
        if (file == null) {
            return false;
        }
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            this.writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
            this.writer.write(HEADER);
            this.writer.newLine();
            this.writer.flush();
            this.path = file;
            this.sampleFrames = Math.max(1, framesPerSample);
            this.windowFrames = 0;
            this.windowNanos = 0L;
            this.windowMaxNanos = 0L;
            this.startNanos = System.nanoTime();
            this.active = true;
            return true;
        } catch (IOException e) {
            System.err.println("[FCR] Could not start benchmark file " + file + ": " + e.getMessage());
            this.writer = null;
            this.path = null;
            this.active = false;
            return false;
        }
    }

    public synchronized boolean isActive() {
        return this.active;
    }

    public synchronized Path path() {
        return this.path;
    }

    public void onFrame(long frameNanos, FrameStats stats, GcStats gcStats, Counters counters) {
        if (!this.active || frameNanos <= 0L) {
            return;
        }
        this.windowFrames++;
        this.windowNanos += frameNanos;
        if (frameNanos > this.windowMaxNanos) {
            this.windowMaxNanos = frameNanos;
        }
        if (this.windowFrames < this.sampleFrames) {
            return;
        }
        synchronized (this) {
            this.writeRow(stats, gcStats, counters);
        }
    }

    private void writeRow(FrameStats stats, GcStats gcStats, Counters counters) {
        if (this.writer == null) {
            this.active = false;
            return;
        }
        try {
            int frames = this.windowFrames;
            double avgMs = this.windowNanos / (double) frames / 1_000_000.0;
            double avgFps = avgMs <= 0.0 ? 0.0 : 1000.0 / avgMs;
            double maxMs = this.windowMaxNanos / 1_000_000.0;
            GcStats.Snapshot gc = gcStats.snapshot();
            long now = System.nanoTime();

            long tasksAdded = counters.get(Counter.TASKS_ADDED);
            long tasksPolled = counters.get(Counter.TASKS_POLLED);
            long tasksDropped = counters.get(Counter.TASKS_CANCELLED_DROPPED);
            long compiles = counters.get(Counter.COMPILE_TASKS);
            long recompiles = counters.get(Counter.RECOMPILE_TASKS);
            long compileNanos = counters.get(Counter.COMPILE_NANOS);
            long visgraph = counters.get(Counter.VISGRAPH_RESOLVES);
            long snapshotReused = counters.get(Counter.SNAPSHOT_REUSED);
            long snapshotCopies = counters.get(Counter.SNAPSHOT_COPIES);
            long frustumReused = counters.get(Counter.FRUSTUM_REUSED);
            long spinParks = counters.get(Counter.SPIN_PARKS);

            long compileDeltaCount = compiles - this.prevCompiles;
            double compileAvgMs = compileDeltaCount > 0 ? (compileNanos - this.prevCompileNanos) / (double) compileDeltaCount / 1_000_000.0 : 0.0;

            String row = String.format(Locale.ROOT,
                    "%d,%d,%.2f,%.2f,%.3f,%.3f,%.1f,%.1f,%d,%d,%d,%d,%d,%d,%d,%.3f,%d,%d,%d,%d,%d",
                    (now - this.startNanos) / 1_000_000L,
                    frames,
                    avgFps,
                    stats.lowOnePercentFps(),
                    avgMs,
                    maxMs,
                    gc.heapUsedBytes() / (1024.0 * 1024.0),
                    (gc.heapUsedBytes() - this.prevHeap) / (1024.0 * 1024.0),
                    gc.gcCount() - this.prevGcCount,
                    gc.gcTimeMs() - this.prevGcTimeMs,
                    tasksAdded - this.prevTasksAdded,
                    tasksPolled - this.prevTasksPolled,
                    tasksDropped - this.prevTasksDropped,
                    compiles - this.prevCompiles,
                    recompiles - this.prevRecompiles,
                    compileAvgMs,
                    visgraph - this.prevVisgraph,
                    snapshotReused - this.prevSnapshotReused,
                    snapshotCopies - this.prevSnapshotCopies,
                    frustumReused - this.prevFrustumReused,
                    spinParks - this.prevSpinParks);
            this.writer.write(row);
            this.writer.newLine();
            this.writer.flush();

            this.prevHeap = gc.heapUsedBytes();
            this.prevGcCount = gc.gcCount();
            this.prevGcTimeMs = gc.gcTimeMs();
            this.prevTasksAdded = tasksAdded;
            this.prevTasksPolled = tasksPolled;
            this.prevTasksDropped = tasksDropped;
            this.prevCompiles = compiles;
            this.prevRecompiles = recompiles;
            this.prevCompileNanos = compileNanos;
            this.prevVisgraph = visgraph;
            this.prevSnapshotReused = snapshotReused;
            this.prevSnapshotCopies = snapshotCopies;
            this.prevFrustumReused = frustumReused;
            this.prevSpinParks = spinParks;
            this.windowFrames = 0;
            this.windowNanos = 0L;
            this.windowMaxNanos = 0L;
        } catch (IOException e) {
            System.err.println("[FCR] Benchmark write failed: " + e.getMessage());
            this.active = false;
        }
    }

    @Override
    public synchronized void close() {
        this.active = false;
        if (this.writer != null) {
            try {
                this.writer.flush();
                this.writer.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
        this.writer = null;
    }
}
