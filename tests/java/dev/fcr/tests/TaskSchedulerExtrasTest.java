package dev.fcr.tests;

import dev.fcr.core.scheduler.TaskScheduler;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskSchedulerExtrasTest {
    private static final class Task {
        final int x;
        boolean recompile;
        boolean cancelled;

        Task(int x) {
            this.x = x;
        }
    }

    private static final TaskScheduler.TaskView<Task> VIEW = new TaskScheduler.TaskView<>() {
        @Override
        public boolean isCancelled(Task task) {
            return task.cancelled;
        }

        @Override
        public boolean isRecompile(Task task) {
            return task.recompile;
        }

        @Override
        public int originX(Task task) {
            return task.x;
        }

        @Override
        public int originY(Task task) {
            return 0;
        }

        @Override
        public int originZ(Task task) {
            return 0;
        }
    };

    @Test
    void duplicateAddIsIgnoredWhileTaskIsQueued() {
        TaskScheduler<Task> scheduler = new TaskScheduler<>(VIEW, 2, 8.0);
        Task task = new Task(4);
        scheduler.add(task);
        scheduler.add(task);
        scheduler.add(task);
        assertEquals(1, scheduler.size());
        assertEquals(2, scheduler.deduplicated());
        scheduler.setCamera(0, 0, 0);
        assertSame(task, scheduler.poll());
        assertNull(scheduler.poll());
        // After polling, the same task can be queued again for a later rebuild.
        scheduler.add(task);
        assertEquals(1, scheduler.size());
        assertSame(task, scheduler.poll());
    }

    @Test
    void waitSinkSeesQueueLatencyAndCancelledTasksAreDropped() throws Exception {
        AtomicInteger samples = new AtomicInteger();
        AtomicLong totalNanos = new AtomicLong();
        TaskScheduler<Task> scheduler = new TaskScheduler<>(VIEW, 2, 8.0, nanos -> {
            samples.incrementAndGet();
            totalNanos.addAndGet(nanos);
        });
        Task cancelledBefore = new Task(1);
        cancelledBefore.cancelled = true;
        scheduler.add(cancelledBefore);
        Task task = new Task(2);
        scheduler.add(task);
        scheduler.setCamera(0, 0, 0);
        Thread.sleep(2);
        assertSame(task, scheduler.poll());
        assertEquals(1, samples.get());
        assertTrue(totalNanos.get() > 0L);

        Task cancelledLater = new Task(3);
        scheduler.add(cancelledLater);
        cancelledLater.cancelled = true;
        assertNull(scheduler.poll());
        assertEquals(1, scheduler.cancelledDropped());
    }
}
