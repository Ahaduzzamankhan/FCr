package dev.fcr.tests;

import dev.fcr.core.profiling.BenchmarkRecorder;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.profiling.Counters;
import dev.fcr.core.profiling.FrameStats;
import dev.fcr.core.profiling.GcStats;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkRecorderTest {

    @Test
    void writesOneRowPerSampleWindowWithMatchingColumns(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("nested").resolve("bench.csv");
        BenchmarkRecorder recorder = new BenchmarkRecorder();
        FrameStats stats = new FrameStats(64);
        GcStats gc = new GcStats();
        Counters counters = new Counters();
        assertTrue(recorder.start(file, 10, counters, gc));
        assertTrue(recorder.isActive());
        assertEquals(file, recorder.path());
        for (int i = 0; i < 25; i++) {
            long frame = 16_000_000L + (i % 3 == 0 ? 4_000_000L : 0L);
            counters.increment(Counter.TASKS_POLLED);
            counters.increment(Counter.FRUSTUM_REUSED);
            stats.addFrame(frame);
            recorder.onFrame(frame, stats, gc, counters);
        }
        recorder.close();
        assertFalse(recorder.isActive());

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(3, lines.size(), "header plus two full sample windows");
        assertEquals(BenchmarkRecorder.HEADER, lines.get(0));
        int columns = BenchmarkRecorder.HEADER.split(",", -1).length;
        for (int i = 1; i < lines.size(); i++) {
            assertEquals(columns, lines.get(i).split(",", -1).length, "row " + i + " must match header");
        }
        String[] firstRow = lines.get(1).split(",", -1);
        assertEquals("10", firstRow[1], "window_frames column");
        assertTrue(Double.parseDouble(firstRow[2]) > 0.0, "avg_fps column");
        assertEquals("10", firstRow[11], "tasks_polled delta over the first window");
        assertEquals("10", firstRow[19], "frustum_reused delta over the first window");
    }

    @Test
    void doesNothingWhenNotStarted(@TempDir Path dir) {
        BenchmarkRecorder recorder = new BenchmarkRecorder();
        assertFalse(recorder.isActive());
        FrameStats stats = new FrameStats(8);
        recorder.onFrame(16_000_000L, stats, new GcStats(), new Counters());
        assertNull(recorder.path());
        assertFalse(recorder.start(null, 10));
    }
}
