package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.compatibility.vanilla.SectionTaskAccess;
import dev.fcr.compatibility.vanilla.VanillaTaskView;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.scheduler.TaskScheduler;
import dev.fcr.integration.renderer.FcrNativeRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask;
import net.minecraft.client.renderer.chunk.SectionTaskDynamicQueue;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Unique;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;

/**
 * Replaces the linear chunk task scan. In ABI 3 native mode the task queue, deduplication,
 * priority ordering, recompile quota and camera re-keying are owned by the Rust scheduler. The
 * Java heap scheduler and the linear vanilla algorithm remain only as safe paths outside primary
 * mode when the native scheduler is unavailable.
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

    // Native scheduler handle mapping. Task ids stay stable for the queued lifetime.
    @Unique
    private final Map<Long, SectionTask> fcr$nativeTasks = new HashMap<>();
    @Unique
    private final IdentityHashMap<SectionTask, Long> fcr$nativeIds = new IdentityHashMap<>();
    @Unique
    private long fcr$nextNativeId = 1L;

    @Overwrite
    public synchronized void add(SectionTask task) {
        FcrRuntime.counters().increment(Counter.TASKS_ADDED);
        if (task == null) {
            return;
        }
        if (this.fcr$linearFallback != null) {
            this.fcr$linearFallback.add(task);
            return;
        }
        if (NativeEngine.supportsRenderer()) {
            Long existing = this.fcr$nativeIds.get(task);
            long id = existing != null ? existing : this.fcr$nextNativeId++;
            try {
                var origin = task.getRenderOrigin();
                int rc = NativeEngine.schedAdd(id, origin.getX(), origin.getY(), origin.getZ(),
                        task.isRecompile());
                if (rc == 1 && existing == null) {
                    this.fcr$nativeIds.put(task, id);
                    this.fcr$nativeTasks.put(id, task);
                } else if (rc < 0) {
                    this.fcr$nativeAddFailed(task, "scheduler unavailable");
                }
                return;
            } catch (Throwable error) {
                this.fcr$nativeAddFailed(task, String.valueOf(error));
                return;
            }
        }
        this.fcr$scheduler.add(task);
    }

    @Unique
    private void fcr$nativeAddFailed(SectionTask task, String reason) {
        if (FcrNativeRenderer.primaryActive()) {
            System.err.println("[FCR] native scheduler add failed in primary mode: " + reason);
            return;
        }
        this.fcr$drainNativeToJava();
        if (this.fcr$linearFallback != null) {
            this.fcr$linearFallback.add(task);
        } else {
            this.fcr$scheduler.add(task);
        }
    }

    @Overwrite
    public synchronized @Nullable SectionTask poll(Vec3 cameraPos) {
        if (this.fcr$linearFallback != null) {
            return this.fcr$linearPoll(cameraPos);
        }
        if (NativeEngine.supportsRenderer()) {
            try {
                NativeEngine.schedSetCamera(cameraPos.x, cameraPos.y, cameraPos.z);
                while (true) {
                    long id = NativeEngine.schedPoll();
                    if (id < 0L) {
                        return null;
                    }
                    SectionTask task = this.fcr$nativeTasks.remove(id);
                    if (task == null) {
                        continue;
                    }
                    this.fcr$nativeIds.remove(task);
                    if (VanillaTaskView.INSTANCE.isCancelled(task)) {
                        continue;
                    }
                    FcrRuntime.counters().increment(Counter.TASKS_POLLED);
                    if (task.isRecompile()) {
                        FcrRuntime.counters().increment(Counter.RECOMPILE_TASKS);
                    }
                    return task;
                }
            } catch (Throwable error) {
                if (FcrNativeRenderer.primaryActive()) {
                    System.err.println("[FCR] native scheduler poll failed in primary mode: " + error);
                    return null;
                }
                this.fcr$enableLinearFallback();
                FcrRuntime.onError(OptimizationModule.SCHEDULER_QUEUE, error);
                return this.fcr$linearPoll(cameraPos);
            }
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
        if (NativeEngine.supportsRenderer()) {
            try {
                return NativeEngine.schedSize();
            } catch (Throwable error) {
                if (FcrNativeRenderer.primaryActive()) {
                    return 0;
                }
                this.fcr$enableLinearFallback();
                FcrRuntime.onError(OptimizationModule.SCHEDULER_QUEUE, error);
                return this.fcr$linearFallback == null ? 0 : this.fcr$linearFallback.size();
            }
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
        if (NativeEngine.supportsRenderer()) {
            for (SectionTask task : this.fcr$nativeTasks.values()) {
                task.cancel();
            }
            this.fcr$nativeTasks.clear();
            this.fcr$nativeIds.clear();
            try {
                NativeEngine.schedClear();
            } catch (Throwable error) {
                if (!FcrNativeRenderer.primaryActive()) {
                    FcrRuntime.onError(OptimizationModule.SCHEDULER_QUEUE, error);
                }
            }
            return;
        }
        this.fcr$scheduler.clear(SectionTask::cancel);
    }

    @Unique
    private void fcr$drainNativeToJava() {
        if (this.fcr$nativeTasks.isEmpty()) {
            return;
        }
        List<SectionTask> tasks = new ArrayList<>(this.fcr$nativeTasks.values());
        this.fcr$nativeTasks.clear();
        this.fcr$nativeIds.clear();
        try {
            NativeEngine.schedClear();
        } catch (Throwable ignored) {
            // native scheduler already gone
        }
        for (SectionTask task : tasks) {
            if (VanillaTaskView.INSTANCE.isCancelled(task)) {
                continue;
            }
            if (this.fcr$linearFallback != null) {
                this.fcr$linearFallback.add(task);
            } else {
                this.fcr$scheduler.add(task);
            }
        }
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
        this.fcr$drainNativeToJava();
    }

    /** Vanilla algorithm (linear scan, quota) kept as a safe fallback outside primary mode. */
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
