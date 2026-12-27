package dev.fcr.tests;

import dev.fcr.core.profiling.LatencyWindow;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LatencyWindowTest {

    @Test
    void percentilesAndAverageUseMilliseconds() {
        LatencyWindow window = new LatencyWindow(256);
        for (int i = 1; i <= 100; i++) {
            window.record(i * 1_000_000L); // 1 ms .. 100 ms
        }
        long[] drained = window.drain();
        assertEquals(100, drained.length);
        assertEquals(0, window.size());
        assertEquals(50.5, LatencyWindow.averageMs(drained), 0.001);
        // Index is floor(quantile * count): q50 -> sorted[50] = 51 ms, q95 -> sorted[95] = 96 ms, q99 -> sorted[99] = 100 ms.
        assertEquals(51.0, LatencyWindow.percentileMs(drained, 0.50), 0.001);
        assertEquals(96.0, LatencyWindow.percentileMs(drained, 0.95), 0.001);
        assertEquals(100.0, LatencyWindow.percentileMs(drained, 0.99), 0.001);
        assertEquals(0.0, LatencyWindow.percentileMs(new long[0], 0.95));
    }

    @Test
    void windowIsBoundedAndDropsOldestSamples() {
        LatencyWindow window = new LatencyWindow(16);
        for (int i = 0; i < 1000; i++) {
            window.record(5_000_000L);
        }
        assertTrue(window.size() <= 16, "size must stay bounded: " + window.size());
        long[] drained = window.drain();
        assertTrue(drained.length <= 16);
        assertEquals(0, window.size());
        window.record(-1L);
        window.record(0L);
        assertEquals(0, window.size());
    }
}
