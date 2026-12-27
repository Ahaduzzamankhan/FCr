package dev.fcr.tests;

import dev.fcr.core.profiling.BenchmarkRecorder;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.profiling.Counters;
import dev.fcr.core.profiling.FrameStats;
import dev.fcr.core.profiling.GcStats;
import dev.fcr.core.profiling.LatencyWindow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkExtrasTest {

    @Test
    void writesPreparationLatencyCpuNativeAndGpuColumns(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("extras.csv");
        BenchmarkRecorder recorder = new BenchmarkRecorder();
        FrameStats stats = new FrameStats(64);
        GcStats gc = new GcStats();
        Counters counters = new Counters();
        LatencyWindow prep = new LatencyWindow(64);
        LatencyWindow queue = new LatencyWindow(64);
        AtomicLong cpu = new AtomicLong(1_000_000_000L);
        assertTrue(recorder.start(file, 5));
        BenchmarkRecorder.SampleExtras extras = new BenchmarkRecorder.SampleExtras(
                prep, queue, cpu::get, () -> 4L * 1024L * 1024L, null);
        for (int i = 0; i < 10; i++) {
            if (i == 1) {
                counters.increment(Counter.COMPILE_TASKS);
                counters.add(Counter.COMPILE_NANOS, 10_000_000L);
                prep.record(2_000_000L);
                prep.record(10_000_000L);
                queue.record(1_000_000L);
            }
            cpu.addAndGet(50_000_000L);
            long frame = 16_000_000L;
            stats.addFrame(frame);
            recorder.onFrame(frame, stats, gc, counters, extras);
        }
        recorder.close();

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(3, lines.size());
        String[] header = lines.get(0).split(",", -1);
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < header.length; i++) {
            index.put(header[i], i);
        }
        for (String column : List.of("prep_p50_ms", "prep_p95_ms", "prep_p99_ms", "prep_throughput_per_s",
                "cpu_percent", "cpu_ms_per_chunk", "queue_p50_ms", "queue_p95_ms", "native_memory_mb", "gpu_upload_ms")) {
            assertTrue(index.containsKey(column), "missing column " + column);
        }
        String[] row1 = lines.get(1).split(",", -1);
        String[] row2 = lines.get(2).split(",", -1);
        assertEquals(header.length, row1.length);
        assertEquals(header.length, row2.length);
        assertEquals("1", row1[index.get("compiles")]);
        // Two samples [2 ms, 10 ms]: floor(0.50*2)=1 -> 10 ms, floor(0.95*2)=1 -> 10 ms.
        assertEquals(10.0, Double.parseDouble(row1[index.get("prep_p50_ms")]), 0.001);
        assertEquals(10.0, Double.parseDouble(row1[index.get("prep_p95_ms")]), 0.001);
        assertEquals(10.0, Double.parseDouble(row1[index.get("prep_p99_ms")]), 0.001);
        assertTrue(Double.parseDouble(row1[index.get("prep_throughput_per_s")]) > 0.0);
        assertEquals(1.0, Double.parseDouble(row1[index.get("queue_p50_ms")]), 0.001);
        assertEquals(4.0, Double.parseDouble(row1[index.get("native_memory_mb")]), 0.001);
        assertEquals(-1.0, Double.parseDouble(row1[index.get("gpu_upload_ms")]), 0.001);
        assertTrue(Double.parseDouble(row2[index.get("cpu_percent")]) > 0.0, "cpu percent in second window");
        assertTrue(Double.parseDouble(row2[index.get("cpu_ms_per_chunk")]) >= 0.0);
        assertEquals(0.0, Double.parseDouble(row2[index.get("prep_p50_ms")]), 0.001, "window drained");
    }
}
