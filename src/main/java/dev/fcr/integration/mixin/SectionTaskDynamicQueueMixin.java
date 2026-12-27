package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.vanilla.SectionTaskAccess;
import dev.fcr.compatibility.vanilla.VanillaTaskView;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.scheduler.TaskScheduler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask;
import net.minecraft.client.renderer.chunk.SectionTaskDynamicQueue;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Unique;

import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;

/**
 * Replaces the linear chunk task scan (O(n) per poll, synchronized) with a binary heap queue that
 * keeps the vanilla selection rules: nearest initial compile first, recompiles limited by a quota,
 * ties resolved by insertion order. A linear fallback that matches the vanilla algorithm is kept
 * for the case where the heap path throws.
 */
@Mixin(SectionTaskDynamicQueue.class)
public abstract class SectionTaskDynamicQueueMixin {
    @Unique
    private final int fcr$maxRecompileQuota = FcrRuntime.config().recompileQuota();
    @Unique
    private final TaskScheduler<SectionTask> fcr$scheduler = new TaskScheduler<>(VanillaTaskView.INSTANCE,
            this.fcr$maxRecompileQuota, FcrRuntime.config().rekeyDistanceBlocks(), FcrRuntime.queueLatencies()::record);
    @Unique
    private @Nullable List<SectionTask> fcr$linearFallback;
    @Unique
    private int fcr$linearQuota = this.fcr$maxRecompileQuota;

    @Overwrite
    public synchronized void add(SectionTask task) {
        FcrRuntime.counters().increment(Counter.TASKS_ADDED);
        if (this.fcr$linearFallback != null) {
            this.fcr$linearFallback.add(task);
            return;
        }
        this.fcr$scheduler.add(task);
    }

    @Overwrite
    public synchronized @Nullable SectionTask poll(Vec3 cameraPos) {
        if (this.fcr$linearFallback != null) {
            return this.fcr$linearPoll(cameraPos);
        }
        SectionTask task;
        try {
            this.fcr$scheduler.setCamera(cameraPos.x, cameraPos.y, cameraPos.z);
            task = this.fcr$scheduler.poll();
        } catch (Throwable error) {
            this.fcr$enableLinearFallback();
            FcrRuntime.onError(OptimizationModule.SCHEDULER_QUEUE, error);
            return this.fcr$linearPoll(cameraPos);
        }
        if (task != null) {
            FcrRuntime.counters().increment(Counter.TASKS_POLLED);
            if (task.isRecompile()) {
                FcrRuntime.counters().increment(Counter.RECOMPILE_TASKS);
            }
        }
        return task;
    }

    @Overwrite
    public synchronized int size() {
        if (this.fcr$linearFallback != null) {
            return this.fcr$linearFallback.size();
        }
        return this.fcr$scheduler.size();
    }

    @Overwrite
    public synchronized void clear() {
        if (this.fcr$linearFallback != null) {
            for (SectionTask task : this.fcr$linearFallback) {
                task.cancel();
            }
            this.fcr$linearFallback.clear();
            return;
        }
        this.fcr$scheduler.clear(SectionTask::cancel);
    }

    @Unique
    private void fcr$enableLinearFallback() {
        if (this.fcr$linearFallback != null) {
            return;
        }
        List<SectionTask> linear = new ArrayList<>();
        this.fcr$scheduler.drain(linear::add);
        this.fcr$linearFallback = linear;
        this.fcr$linearQuota = this.fcr$maxRecompileQuota;
    }

    /** Vanilla algorithm (linear scan, quota) kept as a safe fallback. */
    @Unique
    private @Nullable SectionTask fcr$linearPoll(Vec3 cameraPos) {
        List<SectionTask> tasks = this.fcr$linearFallback;
        if (tasks == null) {
            return null;
        }
        int bestInitialIndex = -1;
        int bestRecompileIndex = -1;
        double bestInitialDistance = Double.MAX_VALUE;
        double bestRecompileDistance = Double.MAX_VALUE;
        ListIterator<SectionTask> iterator = tasks.listIterator();
        while (iterator.hasNext()) {
            int index = iterator.nextIndex();
            SectionTask task = iterator.next();
            if (task instanceof SectionTaskAccess access && access.fcr$isCancelled()) {
                iterator.remove();
                continue;
            }
            double distance = task.getRenderOrigin().distToCenterSqr(cameraPos);
            if (!task.isRecompile() && distance < bestInitialDistance) {
                bestInitialDistance = distance;
                bestInitialIndex = index;
            }
            if (task.isRecompile() && distance < bestRecompileDistance) {
                bestRecompileDistance = distance;
                bestRecompileIndex = index;
            }
        }
        boolean hasRecompile = bestRecompileIndex >= 0;
        boolean hasInitial = bestInitialIndex >= 0;
        if (hasRecompile && (!hasInitial || (this.fcr$linearQuota > 0 && bestRecompileDistance < bestInitialDistance))) {
            this.fcr$linearQuota--;
            return tasks.remove(bestRecompileIndex);
        }
        this.fcr$linearQuota = this.fcr$maxRecompileQuota;
        return hasInitial ? tasks.remove(bestInitialIndex) : null;
    }
}
