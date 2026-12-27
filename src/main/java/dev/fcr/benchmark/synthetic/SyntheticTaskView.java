package dev.fcr.benchmark.synthetic;

import dev.fcr.core.scheduler.TaskScheduler;

public final class SyntheticTaskView implements TaskScheduler.TaskView<SyntheticTask> {
    public static final SyntheticTaskView INSTANCE = new SyntheticTaskView();

    private SyntheticTaskView() {
    }

    @Override
    public boolean isCancelled(SyntheticTask task) {
        return task.cancelled;
    }

    @Override
    public boolean isRecompile(SyntheticTask task) {
        return task.recompile;
    }

    @Override
    public int originX(SyntheticTask task) {
        return task.x;
    }

    @Override
    public int originY(SyntheticTask task) {
        return task.y;
    }

    @Override
    public int originZ(SyntheticTask task) {
        return task.z;
    }
}
