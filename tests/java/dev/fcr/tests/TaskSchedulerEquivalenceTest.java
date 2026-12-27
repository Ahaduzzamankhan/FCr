package dev.fcr.tests;

import dev.fcr.benchmark.reference.ReferenceTaskQueue;
import dev.fcr.benchmark.synthetic.SyntheticTask;
import dev.fcr.benchmark.synthetic.SyntheticTaskView;
import dev.fcr.core.scheduler.TaskScheduler;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskSchedulerEquivalenceTest {

    @Test
    void matchesReferenceSelectionAcrossRandomOperations() {
        for (long seed = 0; seed < 25; seed++) {
            Random random = new Random(seed);
            for (int quota : new int[]{0, 1, 2, 4}) {
                TaskScheduler<SyntheticTask> scheduler = new TaskScheduler<>(SyntheticTaskView.INSTANCE, quota, 0.0);
                ReferenceTaskQueue<SyntheticTask> reference = new ReferenceTaskQueue<>(SyntheticTaskView.INSTANCE, quota);
                List<SyntheticTask> created = new ArrayList<>();
                double camX = 0.5;
                double camY = 64.5;
                double camZ = 0.5;
                int nextId = 0;
                for (int step = 0; step < 400; step++) {
                    int operation = random.nextInt(100);
                    if (operation < 55 || created.isEmpty()) {
                        int x = (int) Math.round(camX) + random.nextInt(200) - 100;
                        int y = 32 + random.nextInt(64);
                        int z = (int) Math.round(camZ) + random.nextInt(200) - 100;
                        boolean recompile = random.nextInt(100) < 40;
                        SyntheticTask task = new SyntheticTask(nextId++, x, y, z, recompile);
                        created.add(task);
                        scheduler.add(task);
                        reference.add(task);
                    } else if (operation < 68) {
                        created.get(random.nextInt(created.size())).cancelled = true;
                    } else if (operation < 75) {
                        camX += random.nextInt(40) - 20 + 0.25;
                        camY += random.nextInt(10) - 5;
                        camZ += random.nextInt(40) - 20 - 0.25;
                    } else {
                        scheduler.setCamera(camX, camY, camZ);
                        SyntheticTask expected = reference.poll(camX, camY, camZ);
                        SyntheticTask actual = scheduler.poll();
                        assertEquals(expected == null ? null : expected.id, actual == null ? null : actual.id,
                                "seed " + seed + " quota " + quota + " step " + step);
                    }
                }
                // Drain both completely and compare the remaining poll order.
                scheduler.setCamera(camX, camY, camZ);
                while (true) {
                    SyntheticTask expected = reference.poll(camX, camY, camZ);
                    SyntheticTask actual = scheduler.poll();
                    if (expected == null || actual == null) {
                        assertNull(expected, "scheduler returned a task the reference did not");
                        assertNull(actual, "reference returned a task the scheduler did not");
                        break;
                    }
                    assertEquals(expected.id, actual.id, "drain order seed " + seed + " quota " + quota);
                }
                assertEquals(0, scheduler.size());
                assertEquals(0, reference.size());
            }
        }
    }

    @Test
    void rekeyUsesNearestTaskAfterCameraMove() {
        TaskScheduler<SyntheticTask> scheduler = new TaskScheduler<>(SyntheticTaskView.INSTANCE, 2, 8.0);
        SyntheticTask near = new SyntheticTask(1, 100, 64, 0, false);
        SyntheticTask far = new SyntheticTask(2, 0, 64, 0, false);
        scheduler.setCamera(0.5, 64.5, 0.5);
        scheduler.add(near);
        scheduler.add(far);
        assertEquals(2, scheduler.poll().id);
        // Add another task after a big camera move; re-key must make the new nearest task win.
        SyntheticTask other = new SyntheticTask(3, -200, 64, 0, false);
        scheduler.add(other);
        scheduler.setCamera(-199.5, 64.5, 0.5);
        assertEquals(3, scheduler.poll().id);
    }

    @Test
    void cancelledTasksAreNeverReturnedAndArePruned() {
        TaskScheduler<SyntheticTask> scheduler = new TaskScheduler<>(SyntheticTaskView.INSTANCE, 2, 8.0);
        SyntheticTask first = new SyntheticTask(1, 0, 64, 0, false);
        SyntheticTask second = new SyntheticTask(2, 5, 64, 0, false);
        scheduler.setCamera(0.5, 64.5, 0.5);
        scheduler.add(first);
        scheduler.add(second);
        first.cancelled = true;
        assertEquals(second.id, scheduler.poll().id);
        assertEquals(0, scheduler.size());
        assertTrue(scheduler.cancelledDropped() >= 1);
    }

    @Test
    void clearCancelsEveryQueuedTask() {
        TaskScheduler<SyntheticTask> scheduler = new TaskScheduler<>(SyntheticTaskView.INSTANCE, 2, 8.0);
        List<SyntheticTask> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            SyntheticTask task = new SyntheticTask(i, i * 16, 64, 0, i % 2 == 0);
            tasks.add(task);
            scheduler.add(task);
        }
        scheduler.clear(task -> task.cancelled = true);
        assertEquals(0, scheduler.size());
        for (SyntheticTask task : tasks) {
            assertTrue(task.cancelled);
        }
        assertNull(scheduler.poll());
    }
}
