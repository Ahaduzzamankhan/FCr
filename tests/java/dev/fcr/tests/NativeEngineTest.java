package dev.fcr.tests;

import dev.fcr.benchmark.reference.ReferenceVisGraph;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.visibility.VisibilityMaskFlood;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeEngineTest {
    private static final int CELLS = VisibilityMaskFlood.CELLS;

    @AfterAll
    static void shutdown() {
        NativeEngine.shutdown();
    }

    private static long[] randomWords(Random random, int density, int[] openOut) {
        long[] words = new long[CELLS / 64];
        int open = 0;
        for (int i = 0; i < CELLS; i++) {
            if (random.nextInt(100) >= density) {
                open++;
            } else {
                words[i >> 6] |= 1L << (i & 63);
            }
        }
        openOut[0] = open;
        return words;
    }

    /**
     * Native libraries are extracted next to the config directory and stay loaded by the JVM on
     * Windows, so a JUnit TempDir cannot be deleted afterwards. Loaded tests use a persistent
     * build directory instead.
     */
    private static Path nativeDir() {
        return Path.of("build", "test-native");
    }

    @Test
    void disabledOrMissingNativeFallsBackToJavaWithSameResult(@TempDir Path dir) {
        NativeEngine.initialize(dir, false, 2, 0, 8);
        assertFalse(NativeEngine.loaded());
        assertEquals(NativeEngine.Status.FALLBACK_JAVA, NativeEngine.status());
        assertTrue(NativeEngine.detail().contains("disabled"), NativeEngine.detail());

        VisibilityMaskFlood.Scratch scratch = new VisibilityMaskFlood.Scratch();
        Random random = new Random(4242L);
        int[] open = new int[1];
        long[] words = randomWords(random, 40, open);
        long expected = scratch.resolve(words, open[0]);
        assertEquals(expected, NativeEngine.resolveVisibility(words, open[0], scratch));
        assertEquals(-1L, NativeEngine.resolveNativeOnly(words, open[0]));
        assertEquals(-1, NativeEngine.resolveVisibilityBatch(new long[CELLS / 64], new int[]{0}, new long[1], 1));
        assertEquals(0L, NativeEngine.nativeBytes());
    }

    @Test
    void nativeEngineMatchesJavaAndBatchPathWhenLoaded() {
        Path dir = nativeDir();
        NativeEngine.initialize(dir, true, 2, 0, 8);
        Assumptions.assumeTrue(NativeEngine.loaded(), "native library is not bundled for this platform: " + NativeEngine.detail());
        assertEquals(NativeEngine.Status.LOADED, NativeEngine.status());
        assertTrue(NativeEngine.maxWorkers() >= 1);
        assertTrue(NativeEngine.nativeBytes() > 0);

        VisibilityMaskFlood.Scratch scratch = new VisibilityMaskFlood.Scratch();
        Random random = new Random(1337L);
        int count = 12;
        long[] batchInput = new long[count * (CELLS / 64)];
        int[] open = new int[count];
        long[] expected = new long[count];
        for (int i = 0; i < count; i++) {
            int[] openOne = new int[1];
            long[] words = randomWords(random, 5 + (i * 7) % 90, openOne);
            System.arraycopy(words, 0, batchInput, i * (CELLS / 64), CELLS / 64);
            open[i] = openOne[0];
            boolean[] opaque = new boolean[CELLS];
            for (int cell = 0; cell < CELLS; cell++) {
                opaque[cell] = (words[cell >> 6] & (1L << (cell & 63))) != 0L;
            }
            expected[i] = ReferenceVisGraph.resolve(opaque);
            assertEquals(expected[i], scratch.resolve(words, open[i]));
            assertEquals(expected[i], NativeEngine.resolveNativeOnly(words, open[i]), "native single " + i);
        }

        long[] out = new long[count];
        int processed = NativeEngine.resolveVisibilityBatch(batchInput, open, out, count);
        assertEquals(count, processed, "batch processed");
        for (int i = 0; i < count; i++) {
            assertEquals(expected[i], out[i], "batch output " + i);
        }
        assertTrue(NativeEngine.completedSections() >= count);
        assertTrue(NativeEngine.completedBatches() >= 1);
        assertTrue(NativeEngine.activeWorkers() >= 1);

        NativeEngine.setProfile(2);
        assertEquals(2, NativeEngine.profile());
        NativeEngine.onWorldChanged(dir, true, 2, 0, 8);
        assertTrue(NativeEngine.loaded(), "engine reloads on world change");
    }

    @Test
    void invalidNativeBatchIsRejectedAndFallsBack() {
        Path dir = nativeDir();
        NativeEngine.initialize(dir, true, 1, 0, 4);
        Assumptions.assumeTrue(NativeEngine.loaded(), "native library is not bundled for this platform");
        long[] input = new long[CELLS / 64];
        int[] badOpen = new int[]{CELLS + 1};
        long[] out = new long[1];
        assertEquals(-1, NativeEngine.resolveVisibilityBatch(input, badOpen, out, 1));
        assertFalse(NativeEngine.loaded(), "a rejected native call must switch to the Java fallback");
        assertEquals(NativeEngine.Status.FALLBACK_JAVA, NativeEngine.status());
        VisibilityMaskFlood.Scratch scratch = new VisibilityMaskFlood.Scratch();
        assertEquals(VisibilityMaskFlood.ALL_PAIRS, NativeEngine.resolveVisibility(input, CELLS, scratch));
    }
}
