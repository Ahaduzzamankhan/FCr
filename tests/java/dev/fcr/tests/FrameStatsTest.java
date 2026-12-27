package dev.fcr.tests;

import dev.fcr.core.profiling.FrameStats;
import dev.fcr.core.scheduler.Backoff;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameStatsTest {

    @Test
    void computesAverageFpsAndFrameTime() {
        FrameStats stats = new FrameStats(16);
        for (int i = 0; i < 100; i++) {
            stats.addFrame(16_666_667L); // 60 FPS
        }
        assertEquals(16, stats.sampleCount(), "ring buffer must cap samples");
        assertEquals(60.0, stats.averageFps(), 0.01);
        assertEquals(16.667, stats.averageFrameMs(), 0.01);
        assertEquals(60.0, stats.lowOnePercentFps(), 0.01);
    }

    @Test
    void onePercentLowUsesSlowestFrames() {
        FrameStats stats = new FrameStats(100);
        for (int i = 0; i < 99; i++) {
            stats.addFrame(10_000_000L); // 100 FPS
        }
        stats.addFrame(50_000_000L); // one 20 FPS frame
        assertEquals(20.0, stats.lowOnePercentFps(), 0.01);
        assertEquals(50.0, stats.maxFrameMs(), 0.01);
        assertTrue(stats.averageFps() > 90.0);
    }

    @Test
    void ignoresInvalidFramesAndResets() {
        FrameStats stats = new FrameStats(4);
        stats.addFrame(0L);
        stats.addFrame(-5L);
        assertEquals(0, stats.sampleCount());
        assertEquals(0.0, stats.averageFps());
        stats.addFrame(10_000_000L);
        stats.reset();
        assertEquals(0, stats.sampleCount());
        assertEquals(0.0, stats.averageNanos());
    }

    @Test
    void backoffParksOnlyAfterBoundedSpinAndOnlyWhenAllowed() {
        assertFalse(Backoff.shouldPark(Backoff.SPIN_BEFORE_PARK - 1, true));
        assertTrue(Backoff.shouldPark(Backoff.SPIN_BEFORE_PARK, true));
        assertFalse(Backoff.shouldPark(10_000, false), "must never park on the render thread");
        assertEquals(50_000L, Backoff.parkNanos(50));
        assertEquals(Backoff.MAX_PARK_NANOS, Backoff.parkNanos(99_999));
        assertEquals(1_000L, Backoff.parkNanos(0), "minimum park is one microsecond");
    }
}
