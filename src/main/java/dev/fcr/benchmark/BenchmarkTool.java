package dev.fcr.benchmark;

import dev.fcr.benchmark.reference.ReferenceTaskQueue;
import dev.fcr.benchmark.reference.ReferenceVisGraph;
import dev.fcr.benchmark.synthetic.SyntheticTask;
import dev.fcr.benchmark.synthetic.SyntheticTaskView;
import dev.fcr.core.memory.FrameSnapshotCache;
import dev.fcr.core.scheduler.TaskScheduler;
import dev.fcr.core.visibility.VisibilityMaskFlood;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Reproducible pure-Java micro benchmarks for the FCR core. Compares each optimized algorithm with
 * a reference implementation of the vanilla logic and verifies both produce identical results.
 *
 * <p>Usage: {@code BenchmarkTool [outputDir]} (default: build/fcr-benchmarks).</p>
 */
public final class BenchmarkTool {
    private static final List<String> CSV_ROWS = new ArrayList<>();

    private BenchmarkTool() {
    }

    public static void main(String[] args) {
        Path outputDir = Path.of(args.length > 0 ? args[0] : "build/fcr-benchmarks");
        System.out.println("FCR micro benchmark");
        System.out.println("Java " + System.getProperty("java.version") + ", processors: "
                + Runtime.getRuntime().availableProcessors() + ", max heap: "
                + Runtime.getRuntime().maxMemory() / (1024 * 1024) + " MB");

        benchmarkQueue();
        benchmarkVisibility();
        benchmarkSnapshots();
        writeCsv(outputDir);
    }

    // ------------------------------------------------------------------ queue

    private static void benchmarkQueue() {
        int batchTasks = 600;
        int batches = 120;
        int rounds = 5;
        Random random = new Random(424242L);
        List<Workload> workloads = new ArrayList<>(batches);
        for (int b = 0; b < batches; b++) {
            Workload workload = new Workload();
            workload.camX = random.nextInt(4000) - 2000 + 0.5;
            workload.camY = random.nextInt(256) - 64 + 0.5;
            workload.camZ = random.nextInt(4000) - 2000 + 0.5;
            for (int i = 0; i < batchTasks; i++) {
                int x = (int) workload.camX + random.nextInt(400) - 200;
                int y = (int) workload.camY + random.nextInt(160) - 80;
                int z = (int) workload.camZ + random.nextInt(400) - 200;
                boolean recompile = random.nextInt(100) < 35;
                workload.tasks.add(new SyntheticTask(i, x, y, z, recompile));
            }
            workloads.add(workload);
        }

        // Verify identical poll order first (camera is fixed while a batch is drained).
        for (Workload workload : workloads) {
            List<Integer> expected = runReference(workload);
            List<Integer> actual = runScheduler(workload, true);
            if (!expected.equals(actual)) {
                throw new IllegalStateException("Queue order mismatch: reference and scheduler differ");
            }
        }

        long[] referenceTimes = new long[rounds];
        long[] schedulerTimes = new long[rounds];
        int totalTasks = batches * batchTasks;
        for (int round = 0; round < rounds; round++) {
            long start = System.nanoTime();
            for (Workload workload : workloads) {
                runReference(workload);
            }
            referenceTimes[round] = System.nanoTime() - start;

            start = System.nanoTime();
            for (Workload workload : workloads) {
                runScheduler(workload, true);
            }
            schedulerTimes[round] = System.nanoTime() - start;
        }
        long referenceMedian = median(referenceTimes);
        long schedulerMedian = median(schedulerTimes);
        double refNs = referenceMedian / (double) totalTasks;
        double optNs = schedulerMedian / (double) totalTasks;
        double speedup = refNs / Math.max(1.0, optNs);
        System.out.println(String.format(Locale.ROOT,
                "queue       : reference %.0f ns/task, FCR heap %.0f ns/task, speedup %.1fx (%d tasks x %d rounds, 35%% recompiles)",
                refNs, optNs, speedup, totalTasks, rounds));
        addRow("queue", "vanilla_linear_scan", "ns_per_task", refNs, 1.0);
        addRow("queue", "fcr_heap_scheduler", "ns_per_task", optNs, speedup);
    }

    private static List<Integer> runReference(Workload workload) {
        ReferenceTaskQueue<SyntheticTask> queue = new ReferenceTaskQueue<>(SyntheticTaskView.INSTANCE, 2);
        for (SyntheticTask task : workload.tasks) {
            queue.add(task);
        }
        List<Integer> order = new ArrayList<>(workload.tasks.size());
        SyntheticTask task;
        while ((task = queue.poll(workload.camX, workload.camY, workload.camZ)) != null) {
            order.add(task.id);
        }
        return order;
    }

    private static List<Integer> runScheduler(Workload workload, boolean record) {
        // 0 re-key distance: re-key on every camera update so the benchmark compares like with like.
        TaskScheduler<SyntheticTask> scheduler = new TaskScheduler<>(SyntheticTaskView.INSTANCE, 2, 0.0);
        for (SyntheticTask task : workload.tasks) {
            scheduler.add(task);
        }
        scheduler.setCamera(workload.camX, workload.camY, workload.camZ);
        List<Integer> order = record ? new ArrayList<>(workload.tasks.size()) : null;
        SyntheticTask task;
        while ((task = scheduler.poll()) != null) {
            if (order != null) {
                order.add(task.id);
            }
        }
        return order;
    }

    private static final class Workload {
        double camX;
        double camY;
        double camZ;
        final List<SyntheticTask> tasks = new ArrayList<>();
    }

    // ------------------------------------------------------------- visibility

    private static void benchmarkVisibility() {
        int[] densities = {5, 20, 50, 80};
        int patterns = 8;
        int rounds = 5;
        int iterationsPerRound = 400;
        VisibilityMaskFlood.Scratch scratch = new VisibilityMaskFlood.Scratch();
        double totalRefNs = 0;
        double totalFastNs = 0;
        int measured = 0;
        for (int density : densities) {
            boolean[][] opaque = new boolean[patterns][VisibilityMaskFlood.CELLS];
            long[][] words = new long[patterns][VisibilityMaskFlood.CELLS / 64];
            int[] open = new int[patterns];
            Random random = new Random(1000L + density);
            for (int p = 0; p < patterns; p++) {
                int openCells = 0;
                for (int i = 0; i < VisibilityMaskFlood.CELLS; i++) {
                    boolean isOpaque = random.nextInt(100) < density;
                    opaque[p][i] = isOpaque;
                    if (isOpaque) {
                        words[p][i >> 6] |= 1L << (i & 63);
                    } else {
                        openCells++;
                    }
                }
                open[p] = openCells;
                // correctness check: both implementations must agree
                long expected = ReferenceVisGraph.resolve(opaque[p]);
                long actual = scratch.resolve(words[p], openCells);
                if (expected != actual) {
                    throw new IllegalStateException("Visibility mismatch at density " + density + " pattern " + p
                            + ": expected " + Long.toHexString(expected) + ", got " + Long.toHexString(actual));
                }
            }
            for (int i = 0; i < 200; i++) {
                ReferenceVisGraph.resolve(opaque[i % patterns]);
                scratch.resolve(words[i % patterns], open[i % patterns]);
            }
            long[] refTimes = new long[rounds];
            long[] fastTimes = new long[rounds];
            for (int round = 0; round < rounds; round++) {
                long start = System.nanoTime();
                for (int i = 0; i < iterationsPerRound; i++) {
                    ReferenceVisGraph.resolve(opaque[i % patterns]);
                }
                refTimes[round] = System.nanoTime() - start;

                start = System.nanoTime();
                for (int i = 0; i < iterationsPerRound; i++) {
                    scratch.resolve(words[i % patterns], open[i % patterns]);
                }
                fastTimes[round] = System.nanoTime() - start;
            }
            double refNs = median(refTimes) / (double) iterationsPerRound;
            double fastNs = median(fastTimes) / (double) iterationsPerRound;
            totalRefNs += refNs;
            totalFastNs += fastNs;
            measured++;
            System.out.println(String.format(Locale.ROOT,
                    "visibility  : density %2d%% opaque -> reference %.0f ns, FCR bitmask %.0f ns, speedup %.1fx",
                    density, refNs, fastNs, refNs / Math.max(1.0, fastNs)));
            addRow("visibility_density_" + density, "vanilla_flood_fill", "ns_per_resolve", refNs, 1.0);
            addRow("visibility_density_" + density, "fcr_bitmask_flood", "ns_per_resolve", fastNs,
                    refNs / Math.max(1.0, fastNs));
        }
        double avgRef = totalRefNs / measured;
        double avgFast = totalFastNs / measured;
        System.out.println(String.format(Locale.ROOT,
                "visibility  : average reference %.0f ns/resolve, FCR %.0f ns/resolve, speedup %.1fx",
                avgRef, avgFast, avgRef / Math.max(1.0, avgFast)));
    }

    // -------------------------------------------------------------- snapshots

    private static void benchmarkSnapshots() {
        int chunks = 400;
        int entriesPerChunk = 6;
        int sectionsPerChunk = 9;
        int frames = 20;
        int rounds = 5;
        List<Map<Object, Object>> sources = new ArrayList<>(chunks);
        Random random = new Random(77L);
        for (int c = 0; c < chunks; c++) {
            Map<Object, Object> source = new LinkedHashMap<>();
            for (int i = 0; i < entriesPerChunk; i++) {
                source.put(new Object(), "be-" + random.nextInt(1_000_000));
            }
            sources.add(source);
        }
        // reference: copy per section
        long checksum = 0;
        for (int round = 0; round < 1; round++) {
            for (int f = 0; f < frames; f++) {
                for (int c = 0; c < chunks; c++) {
                    for (int s = 0; s < sectionsPerChunk; s++) {
                        Map<Object, Object> copy = Map.copyOf(sources.get(c));
                        checksum += copy.size();
                    }
                }
            }
        }
        // verify shared snapshots equal per-section copies
        FrameSnapshotCache<Map<Object, Object>, Map<Object, Object>> verifyCache = new FrameSnapshotCache<>(16);
        for (int c = 0; c < chunks; c++) {
            verifyCache.beginEpoch(c + 1);
            for (int s = 0; s < sectionsPerChunk; s++) {
                Map<Object, Object> snapshot = snapshot(verifyCache, sources.get(c));
                if (!snapshot.equals(Map.copyOf(sources.get(c)))) {
                    throw new IllegalStateException("Snapshot mismatch");
                }
            }
        }

        long[] refTimes = new long[rounds];
        long[] optTimes = new long[rounds];
        long[] optCopies = new long[rounds];
        for (int round = 0; round < rounds; round++) {
            long start = System.nanoTime();
            for (int f = 0; f < frames; f++) {
                for (int c = 0; c < chunks; c++) {
                    for (int s = 0; s < sectionsPerChunk; s++) {
                        Map<Object, Object> copy = Map.copyOf(sources.get((c + f) % chunks));
                        checksum += copy.size();
                    }
                }
            }
            refTimes[round] = System.nanoTime() - start;

            FrameSnapshotCache<Map<Object, Object>, Map<Object, Object>> cache = new FrameSnapshotCache<>(16);
            long[] epoch = {0};
            start = System.nanoTime();
            for (int f = 0; f < frames; f++) {
                cache.beginEpoch(++epoch[0]);
                for (int c = 0; c < chunks; c++) {
                    for (int s = 0; s < sectionsPerChunk; s++) {
                        Map<Object, Object> snapshot = snapshot(cache, sources.get((c + f) % chunks));
                        checksum += snapshot.size();
                    }
                }
            }
            optTimes[round] = System.nanoTime() - start;
            optCopies[round] = cache.misses();
        }
        long totalLookups = (long) frames * chunks * sectionsPerChunk;
        double refNs = median(refTimes) / (double) totalLookups;
        double optNs = median(optTimes) / (double) totalLookups;
        long copiesPerFrame = optCopies[optCopies.length - 1] / frames;
        System.out.println(String.format(Locale.ROOT,
                "snapshots   : reference %.0f ns/lookup (copy each time), FCR %.0f ns/lookup (shared), speedup %.1fx; copies per frame %d vs %d (checksum %d)",
                refNs, optNs, refNs / Math.max(1.0, optNs), copiesPerFrame, chunks * sectionsPerChunk, checksum % 1000));
        addRow("snapshots", "vanilla_copy_each_section", "ns_per_lookup", refNs, 1.0);
        addRow("snapshots", "fcr_frame_snapshot_cache", "ns_per_lookup", optNs, refNs / Math.max(1.0, optNs));
    }

    private static Map<Object, Object> snapshot(FrameSnapshotCache<Map<Object, Object>, Map<Object, Object>> cache,
                                                 Map<Object, Object> source) {
        Map<Object, Object> existing = cache.get(source);
        if (existing != null) {
            return existing;
        }
        Map<Object, Object> copy = Map.copyOf(source);
        cache.put(source, copy);
        return copy;
    }

    // ------------------------------------------------------------------ utils

    private static long median(long[] values) {
        long[] sorted = values.clone();
        java.util.Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    private static void addRow(String benchmark, String variant, String metric, double value, double speedup) {
        CSV_ROWS.add(String.format(Locale.ROOT, "%s,%s,%s,%.3f,%.3f,%.3f",
                benchmark, variant, metric, value, value <= 0 ? 0.0 : 1_000_000_000.0 / value, speedup));
    }

    private static void writeCsv(Path outputDir) {
        try {
            Files.createDirectories(outputDir);
            Path file = outputDir.resolve("micro-benchmark.csv");
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                writer.write("benchmark,variant,metric,value,ops_per_second,speedup");
                writer.newLine();
                for (String row : CSV_ROWS) {
                    writer.write(row);
                    writer.newLine();
                }
            }
            System.out.println("CSV written to " + file.toAbsolutePath());
        } catch (IOException e) {
            System.err.println("Could not write benchmark CSV: " + e.getMessage());
        }
    }
}
