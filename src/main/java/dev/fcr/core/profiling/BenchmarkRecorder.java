package dev.fcr.core.profiling;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.LongSupplier;

/**
 * Writes one CSV row every N rendered frames: frame timing, heap, GC deltas, FCR counters and the
 * extended preparation metrics (latency percentiles, throughput, process CPU time per prepared
 * chunk, queue wait, native memory and GPU upload time when a caller supplies it).
 *
 * <p>All work happens on the caller's thread and only once per sample window. Does nothing when
 * not started.</p>
 */
public final class BenchmarkRecorder implements AutoCloseable {
    public static final String HEADER = "time_ms,window_frames,avg_fps,low_1pct_fps,avg_frame_ms,max_frame_ms,"
            + "heap_used_mb,heap_delta_mb,gc_count,gc_time_ms,tasks_added,tasks_polled,tasks_dropped,"
            + "compiles,recompiles,compile_avg_ms,visgraph_resolves,snapshot_reused,snapshot_copies,"
            + "frustum_reused,spin_parks,"
            + "prep_p50_ms,prep_p95_ms,prep_p99_ms,prep_throughput_per_s,cpu_percent,cpu_ms_per_chunk,"
            + "queue_p50_ms,queue_p95_ms,native_memory_mb,gpu_upload_ms";

    /**
     * Extra per-frame data sources for the extended columns. A null field writes 0, or -1 for
     * {@code gpuUploadNanos} when the platform does not expose a measurement.
     */
    public record SampleExtras(LatencyWindow prepLatency, LatencyWindow queueLatency,
                               LongSupplier cpuNanos, LongSupplier nativeBytes, LongSupplier gpuUploadNanos) {
        public static final SampleExtras EMPTY = new SampleExtras(null, null, null, null, null);
    }

    private BufferedWriter writer;
    private Path path;
    private boolean active;
    private int sampleFrames = 10;

    private long startNanos;
    private long windowStartNanos;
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
    private long prevCpuNanos;
    private boolean prevCpuValid;
    private boolean baselinesValid;

    public synchronized boolean start(Path file, int framesPerSample) {
        return this.start(file, framesPerSample, null, null);
    }

    /**
     * Starts recording with counter baselines snapshotted immediately, so every delta in the
     * CSV covers only activity after this call (a restarted recording never inherits
     * inter-session counts). Null counters/GC fall back to first-frame snapshotting.
     */
    public synchronized boolean start(Path file, int framesPerSample, Counters counters, GcStats gcStats) {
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
            this.windowStartNanos = this.startNanos;
            this.prevCpuValid = false;
            // Baselines snapshot now (or on the first frame when no counters were supplied),
            // so a restarted recording never includes activity from before it started (and
            // the first row's heap delta is not the whole heap when prevHeap was 0).
            this.baselinesValid = false;
            if (counters != null && gcStats != null) {
                GcStats.Snapshot gc = gcStats.snapshot();
                this.prevHeap = gc.heapUsedBytes();
                this.prevGcCount = gc.gcCount();
                this.prevGcTimeMs = gc.gcTimeMs();
                this.prevTasksAdded = counters.get(Counter.TASKS_ADDED);
                this.prevTasksPolled = counters.get(Counter.TASKS_POLLED);
                this.prevTasksDropped = counters.get(Counter.TASKS_CANCELLED_DROPPED);
                this.prevCompiles = counters.get(Counter.COMPILE_TASKS);
                this.prevRecompiles = counters.get(Counter.RECOMPILE_TASKS);
                this.prevCompileNanos = counters.get(Counter.COMPILE_NANOS);
                this.prevVisgraph = counters.get(Counter.VISGRAPH_RESOLVES);
                this.prevSnapshotReused = counters.get(Counter.SNAPSHOT_REUSED);
                this.prevSnapshotCopies = counters.get(Counter.SNAPSHOT_COPIES);
                this.prevFrustumReused = counters.get(Counter.FRUSTUM_REUSED);
                this.prevSpinParks = counters.get(Counter.SPIN_PARKS);
                this.baselinesValid = true;
            }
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
        this.onFrame(frameNanos, stats, gcStats, counters, SampleExtras.EMPTY);
    }

    public synchronized void onFrame(long frameNanos, FrameStats stats, GcStats gcStats, Counters counters,
                        SampleExtras extras) {
        if (!this.active || frameNanos <= 0L) {
            return;
        }
        if (!this.baselinesValid && counters != null && gcStats != null) {
            GcStats.Snapshot gc = gcStats.snapshot();
            this.prevHeap = gc.heapUsedBytes();
            this.prevGcCount = gc.gcCount();
            this.prevGcTimeMs = gc.gcTimeMs();
            this.prevTasksAdded = counters.get(Counter.TASKS_ADDED);
            this.prevTasksPolled = counters.get(Counter.TASKS_POLLED);
            this.prevTasksDropped = counters.get(Counter.TASKS_CANCELLED_DROPPED);
            this.prevCompiles = counters.get(Counter.COMPILE_TASKS);
            this.prevRecompiles = counters.get(Counter.RECOMPILE_TASKS);
            this.prevCompileNanos = counters.get(Counter.COMPILE_NANOS);
            this.prevVisgraph = counters.get(Counter.VISGRAPH_RESOLVES);
            this.prevSnapshotReused = counters.get(Counter.SNAPSHOT_REUSED);
            this.prevSnapshotCopies = counters.get(Counter.SNAPSHOT_COPIES);
            this.prevFrustumReused = counters.get(Counter.FRUSTUM_REUSED);
            this.prevSpinParks = counters.get(Counter.SPIN_PARKS);
            this.baselinesValid = true;
        }
        this.windowFrames++;
        this.windowNanos += frameNanos;
        if (frameNanos > this.windowMaxNanos) {
            this.windowMaxNanos = frameNanos;
        }
        if (this.windowFrames < this.sampleFrames) {
            return;
        }
        this.writeRow(stats, gcStats, counters, extras == null ? SampleExtras.EMPTY : extras);
    }

    private void writeRow(FrameStats stats, GcStats gcStats, Counters counters, SampleExtras extras) {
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
            double windowSeconds = Math.max(1.0e-9, (now - this.windowStartNanos) / 1_000_000_000.0);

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

            long[] prepSamples = extras.prepLatency() == null ? null : extras.prepLatency().drain();
            long[] queueSamples = extras.queueLatency() == null ? null : extras.queueLatency().drain();
            double prepP50 = LatencyWindow.percentileMs(prepSamples, 0.50);
            double prepP95 = LatencyWindow.percentileMs(prepSamples, 0.95);
            double prepP99 = LatencyWindow.percentileMs(prepSamples, 0.99);
            double queueP50 = LatencyWindow.percentileMs(queueSamples, 0.50);
            double queueP95 = LatencyWindow.percentileMs(queueSamples, 0.95);
            double throughput = compileDeltaCount > 0 ? compileDeltaCount / windowSeconds : 0.0;

            double cpuPercent = 0.0;
            double cpuMsPerChunk = 0.0;
            if (extras.cpuNanos() != null) {
                long cpuNanos = extras.cpuNanos().getAsLong();
                if (this.prevCpuValid && cpuNanos >= this.prevCpuNanos) {
                    long cpuDelta = cpuNanos - this.prevCpuNanos;
                    cpuPercent = cpuDelta / (windowSeconds * 1_000_000_000.0) * 100.0;
                    if (compileDeltaCount > 0) {
                        cpuMsPerChunk = cpuDelta / 1_000_000.0 / compileDeltaCount;
                    }
                }
                this.prevCpuNanos = cpuNanos;
                this.prevCpuValid = true;
            }

            double nativeMb = extras.nativeBytes() == null ? 0.0 : extras.nativeBytes().getAsLong() / (1024.0 * 1024.0);
            double gpuUploadMs = extras.gpuUploadNanos() == null ? -1.0 : extras.gpuUploadNanos().getAsLong() / 1_000_000.0;

            String row = String.format(Locale.ROOT,
                    "%d,%d,%.2f,%.2f,%.3f,%.3f,%.1f,%.1f,%d,%d,%d,%d,%d,%d,%d,%.3f,%d,%d,%d,%d,%d,"
                            + "%.3f,%.3f,%.3f,%.2f,%.1f,%.3f,%.3f,%.3f,%.2f,%.3f",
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
                    spinParks - this.prevSpinParks,
                    prepP50,
                    prepP95,
                    prepP99,
                    throughput,
                    cpuPercent,
                    cpuMsPerChunk,
                    queueP50,
                    queueP95,
                    nativeMb,
                    gpuUploadMs);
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
            this.windowStartNanos = now;
        } catch (IOException e) {
            System.err.println("[FCR] Benchmark write failed: " + e.getMessage());
            this.active = false;
            try {
                this.writer.close();
            } catch (IOException ignored) {
                // best effort
            }
            this.writer = null;
            this.path = null;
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
        this.path = null;
        this.baselinesValid = false;
    }
}
