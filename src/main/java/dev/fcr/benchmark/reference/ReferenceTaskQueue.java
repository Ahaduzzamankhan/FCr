package dev.fcr.benchmark.reference;

import dev.fcr.core.scheduler.TaskScheduler;

import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;

/**
 * Reference implementation of the vanilla section task selection: a synchronized linear scan over
 * an array list for every poll, with a recompile quota. Used by tests and the benchmark tool as the
 * ground truth for {@link TaskScheduler}.
 */
public final class ReferenceTaskQueue<T> {
    private final TaskScheduler.TaskView<T> view;
    private final int maxQuota;
    private int quota;
    private final List<T> tasks = new ArrayList<>();

    public ReferenceTaskQueue(TaskScheduler.TaskView<T> view, int recompileQuota) {
        this.view = view;
        this.maxQuota = Math.max(0, recompileQuota);
        this.quota = this.maxQuota;
    }

    public void add(T task) {
        this.tasks.add(task);
    }

    public T poll(double camX, double camY, double camZ) {
        int bestInitialIndex = -1;
        int bestRecompileIndex = -1;
        double bestInitialDistance = Double.MAX_VALUE;
        double bestRecompileDistance = Double.MAX_VALUE;
        ListIterator<T> iterator = this.tasks.listIterator();
        while (iterator.hasNext()) {
            int index = iterator.nextIndex();
            T task = iterator.next();
            if (this.view.isCancelled(task)) {
                iterator.remove();
                continue;
            }
            double dx = this.view.originX(task) + 0.5 - camX;
            double dy = this.view.originY(task) + 0.5 - camY;
            double dz = this.view.originZ(task) + 0.5 - camZ;
            double distance = dx * dx + dy * dy + dz * dz;
            if (!this.view.isRecompile(task) && distance < bestInitialDistance) {
                bestInitialDistance = distance;
                bestInitialIndex = index;
            }
            if (this.view.isRecompile(task) && distance < bestRecompileDistance) {
                bestRecompileDistance = distance;
                bestRecompileIndex = index;
            }
        }
        boolean hasRecompile = bestRecompileIndex >= 0;
        boolean hasInitial = bestInitialIndex >= 0;
        if (hasRecompile && (!hasInitial || (this.quota > 0 && bestRecompileDistance < bestInitialDistance))) {
            this.quota--;
            return this.tasks.remove(bestRecompileIndex);
        }
        this.quota = this.maxQuota;
        return hasInitial ? this.tasks.remove(bestInitialIndex) : null;
    }

    public int size() {
        return this.tasks.size();
    }

    public void clear() {
        this.tasks.clear();
    }
}
