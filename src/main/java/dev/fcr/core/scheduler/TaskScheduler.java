package dev.fcr.core.scheduler;

import dev.fcr.compatibility.nativebridge.NativeEngine;

import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/**
 * Pure-Java nearest-first task scheduler with the same selection rules as the vanilla chunk queue
 * (initial compiles first, recompiles limited by a quota), but with O(log n) insert and poll.
 *
 * <p>Tasks that are already queued are ignored (identity deduplication), cancelled tasks are
 * dropped lazily on poll, and the wait time from add to poll can be reported to a latency
 * sink for the benchmark CSV.</p>
 *
 * <p>The scheduler is not thread-safe on its own; the caller guards it (the vanilla queue methods
 * are synchronized on the queue instance).</p>
 */
public final class TaskScheduler<T> {

    /** Adapter that gives the scheduler read access to a task without depending on game classes. */
    public interface TaskView<T> {
        boolean isCancelled(T task);

        boolean isRecompile(T task);

        int originX(T task);

        int originY(T task);

        int originZ(T task);
    }

    private static final class Entry<T> {
        final T task;
        final double distance;
        final long sequence;
        final long enqueuedNanos;

        Entry(T task, double distance, long sequence, long enqueuedNanos) {
            this.task = task;
            this.distance = distance;
            this.sequence = sequence;
            this.enqueuedNanos = enqueuedNanos;
        }
    }

    /** Orders by distance, then insertion order so ties keep the vanilla list order. */
    private static final Comparator<Entry<?>> ORDER = (a, b) -> {
        int byDistance = Double.compare(a.distance, b.distance);
        return byDistance != 0 ? byDistance : Long.compare(a.sequence, b.sequence);
    };

    private final TaskView<T> view;
    private final PriorityQueue<Entry<T>> initialQueue = new PriorityQueue<>(ORDER);
    private final PriorityQueue<Entry<T>> recompileQueue = new PriorityQueue<>(ORDER);
    private final Set<T> queued = Collections.newSetFromMap(new IdentityHashMap<>());
    private final int maxQuota;
    private final double rekeyDistanceSqr;
    private LongConsumer waitSink;

    private int recompileQuota;
    private long nextSequence;
    private double camX;
    private double camY;
    private double camZ;
    private boolean cameraKnown;
    private long cancelledDropped;
    private long deduplicated;

    public TaskScheduler(TaskView<T> view, int recompileQuota, double rekeyDistanceBlocks) {
        this(view, recompileQuota, rekeyDistanceBlocks, null);
    }

    public TaskScheduler(TaskView<T> view, int recompileQuota, double rekeyDistanceBlocks, LongConsumer waitSink) {
        if (view == null) {
            throw new NullPointerException("view");
        }
        this.view = view;
        this.maxQuota = Math.max(0, recompileQuota);
        this.recompileQuota = Math.max(0, recompileQuota);
        double blocks = Double.isFinite(rekeyDistanceBlocks) && rekeyDistanceBlocks > 0.0 ? rekeyDistanceBlocks : 0.0;
        this.rekeyDistanceSqr = blocks * blocks;
        this.waitSink = waitSink;
    }

    /** Receives the queue wait time in nanoseconds for each task handed out by {@link #poll()}. */
    public void setWaitSink(LongConsumer sink) {
        this.waitSink = sink;
    }

    public void add(T task) {
        if (task == null || this.view.isCancelled(task)) {
            return;
        }
        if (!this.queued.add(task)) {
            // Task deduplication: the same task object is already waiting.
            this.deduplicated++;
            return;
        }
        long enqueued = this.waitSink == null ? 0L : System.nanoTime();
        Entry<T> entry = new Entry<>(task, this.cameraKnown ? this.distanceTo(task) : 0.0, this.nextSequence++, enqueued);
        this.queueFor(task).add(entry);
    }

    /**
     * Updates the camera used for distance keys. Entries are re-keyed when the camera moved by at
     * least the configured re-key distance (or when the camera becomes known for the first time).
     */
    public void setCamera(double x, double y, double z) {
        if (!this.cameraKnown) {
            this.camX = x;
            this.camY = y;
            this.camZ = z;
            this.cameraKnown = true;
            this.rekeyAll();
            return;
        }
        double dx = x - this.camX;
        double dy = y - this.camY;
        double dz = z - this.camZ;
        if (this.rekeyDistanceSqr <= 0.0 || dx * dx + dy * dy + dz * dz >= this.rekeyDistanceSqr) {
            this.camX = x;
            this.camY = y;
            this.camZ = z;
            this.rekeyAll();
        }
    }

    public T poll() {
        this.prune(this.initialQueue);
        this.prune(this.recompileQueue);
        Entry<T> bestInitial = this.initialQueue.peek();
        Entry<T> bestRecompile = this.recompileQueue.peek();
        Entry<T> chosen;
        if (bestRecompile != null && (bestInitial == null
                || (this.recompileQuota > 0 && bestRecompile.distance < bestInitial.distance))) {
            this.recompileQuota--;
            chosen = this.recompileQueue.poll();
        } else {
            this.recompileQuota = this.maxQuota;
            chosen = bestInitial == null ? null : this.initialQueue.poll();
        }
        if (chosen == null) {
            return null;
        }
        this.queued.remove(chosen.task);
        if (this.waitSink != null && chosen.enqueuedNanos != 0L) {
            long waited = System.nanoTime() - chosen.enqueuedNanos;
            if (waited > 0L) {
                this.waitSink.accept(waited);
            }
        }
        return chosen.task;
    }

    public int size() {
        return this.initialQueue.size() + this.recompileQueue.size();
    }

    public boolean isEmpty() {
        return this.initialQueue.isEmpty() && this.recompileQueue.isEmpty();
    }

    public long cancelledDropped() {
        return this.cancelledDropped;
    }

    public long deduplicated() {
        return this.deduplicated;
    }

    /** Moves every queued task (including not yet cancelled ones) into the sink and empties the queues. */
    public void drain(Consumer<T> sink) {
        for (Entry<T> entry : this.initialQueue) {
            sink.accept(entry.task);
        }
        for (Entry<T> entry : this.recompileQueue) {
            sink.accept(entry.task);
        }
        this.initialQueue.clear();
        this.recompileQueue.clear();
        this.queued.clear();
        this.recompileQuota = this.maxQuota;
    }

    public void clear(Consumer<T> canceller) {
        for (Entry<T> entry : this.initialQueue) {
            if (canceller != null) {
                canceller.accept(entry.task);
            }
        }
        for (Entry<T> entry : this.recompileQueue) {
            if (canceller != null) {
                canceller.accept(entry.task);
            }
        }
        this.initialQueue.clear();
        this.recompileQueue.clear();
        this.queued.clear();
        this.recompileQuota = this.maxQuota;
    }

    private PriorityQueue<Entry<T>> queueFor(T task) {
        return this.view.isRecompile(task) ? this.recompileQueue : this.initialQueue;
    }

    private void prune(PriorityQueue<Entry<T>> queue) {
        while (!queue.isEmpty() && this.view.isCancelled(queue.peek().task)) {
            Entry<T> removed = queue.poll();
            this.queued.remove(removed.task);
            this.cancelledDropped++;
        }
    }

    private double distanceTo(T task) {
        double dx = this.view.originX(task) + 0.5 - this.camX;
        double dy = this.view.originY(task) + 0.5 - this.camY;
        double dz = this.view.originZ(task) + 0.5 - this.camZ;
        return dx * dx + dy * dy + dz * dz;
    }

    private void rekeyAll() {
        int initialCount = this.initialQueue.size();
        int recompileCount = this.recompileQueue.size();
        int total = initialCount + recompileCount;
        if (total == 0) {
            return;
        }
        // Batch priority keys: one native call computes the squared distances for all queued
        // tasks when the Rust engine is loaded. Small queues and the no-native fallback use the
        // Java formula, which gives the same value.
        double[] distances = total >= 8 ? this.nativeDistances(initialCount, recompileCount, total) : null;
        PriorityQueue<Entry<T>> newInitial = new PriorityQueue<>(ORDER);
        PriorityQueue<Entry<T>> newRecompile = new PriorityQueue<>(ORDER);
        int index = 0;
        for (Entry<T> entry : this.initialQueue) {
            double distance = distances != null ? distances[index++] : this.distanceTo(entry.task);
            newInitial.add(new Entry<>(entry.task, distance, entry.sequence, entry.enqueuedNanos));
        }
        for (Entry<T> entry : this.recompileQueue) {
            double distance = distances != null ? distances[index++] : this.distanceTo(entry.task);
            newRecompile.add(new Entry<>(entry.task, distance, entry.sequence, entry.enqueuedNanos));
        }
        this.initialQueue.clear();
        this.recompileQueue.clear();
        this.initialQueue.addAll(newInitial);
        this.recompileQueue.addAll(newRecompile);
    }

    /** Returns native distance keys for every queued task, or null to use the Java formula. */
    private double[] nativeDistances(int initialCount, int recompileCount, int total) {
        if (!NativeEngine.loaded()) {
            return null;
        }
        try {
            int[] origins = new int[total * 3];
            int index = 0;
            for (Entry<T> entry : this.initialQueue) {
                origins[index++] = this.view.originX(entry.task);
                origins[index++] = this.view.originY(entry.task);
                origins[index++] = this.view.originZ(entry.task);
            }
            for (Entry<T> entry : this.recompileQueue) {
                origins[index++] = this.view.originX(entry.task);
                origins[index++] = this.view.originY(entry.task);
                origins[index++] = this.view.originZ(entry.task);
            }
            double[] out = new double[total];
            int processed = NativeEngine.taskDistances(origins, total, this.camX, this.camY, this.camZ, out);
            return processed == total ? out : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
