package dev.fcr.tests;

import dev.fcr.benchmark.reference.ReferenceVisGraph;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.nativeengine.NativeBindings;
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
        assertEquals(Integer.MIN_VALUE, NativeEngine.frustumTestAabb(new float[16], 0, 0, 0, 1, 1, 1, 0, 0, 0));
        assertEquals(-1, NativeEngine.taskDistances(new int[]{0, 0, 0}, 1, 0, 0, 0, new double[1]));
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

        if (NativeEngine.abiVersion() >= 2) {
            float[] identity = {
                    1, 0, 0, 0,
                    0, 1, 0, 0,
                    0, 0, 1, 0,
                    0, 0, 0, 1
            };
            assertEquals(-2, NativeEngine.frustumTestAabb(identity, -0.5, -0.5, -0.5, 0.5, 0.5, 0.5, 0, 0, 0));
            assertEquals(-1, NativeEngine.frustumTestAabb(identity, 0.5, -0.5, -0.5, 1.5, 0.5, 0.5, 0, 0, 0));
            assertEquals(0, NativeEngine.frustumTestAabb(identity, 2, 2, 2, 3, 3, 3, 0, 0, 0));
            assertEquals(-2, NativeEngine.frustumTestAabb(identity, 9.5, -0.5, -0.5, 10.5, 0.5, 0.5, 10, 0, 0));

            int[] origins = {0, 0, 0, 16, 32, -16, -5, 100, 7};
            double[] keys = new double[3];
            assertEquals(3, NativeEngine.taskDistances(origins, 3, 1.5, 2.5, 3.5, keys));
            double[] expectedKeys = {
                    sq(0.5 - 1.5) + sq(0.5 - 2.5) + sq(0.5 - 3.5),
                    sq(16.5 - 1.5) + sq(32.5 - 2.5) + sq(-15.5 - 3.5),
                    sq(-4.5 - 1.5) + sq(100.5 - 2.5) + sq(7.5 - 3.5)
            };
            for (int i = 0; i < expectedKeys.length; i++) {
                assertEquals(expectedKeys[i], keys[i], 1e-9, "task key " + i);
            }
        }

        if (NativeEngine.abiVersion() >= 3) {
            assertTrue(NativeEngine.supportsRenderer(), NativeEngine.detail());

            // Native chunk scheduler: deduplication, priority order, camera and clear.
            NativeEngine.schedConfigure(2, 32.0);
            assertEquals(1, NativeEngine.schedAdd(11L, 160, 0, 0, false));
            assertEquals(0, NativeEngine.schedAdd(11L, 160, 0, 0, false));
            assertEquals(1, NativeEngine.schedAdd(12L, 0, 0, 0, false));
            NativeEngine.schedSetCamera(0.0, 0.0, 0.0);
            assertEquals(2, NativeEngine.schedSize());
            assertEquals(12L, NativeEngine.schedPoll());
            assertEquals(11L, NativeEngine.schedPoll());
            assertEquals(-1L, NativeEngine.schedPoll());
            assertEquals(1, NativeEngine.schedAdd(13L, 0, 0, 0, true));
            assertEquals(1, NativeEngine.schedClear());

            // Native mesher and renderer: model register -> compile -> mesh storage -> GPU
            // command lifecycle -> draw list. This validates the ABI 3 FFM signatures and layout.
            float[] positions = {0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0};
            long[] uvs = new long[4];
            int[] meta = {1, 0, -1, 0, 1};
            assertEquals(1, NativeEngine.modelRegister(9, positions, uvs, meta));
            int[] modelIds = new int[4096];
            modelIds[0] = 9;
            int[] fluidIds = new int[4096];
            int[] fluidColors = new int[4096];
            byte[] heights = new byte[4096];
            byte[] solid = new byte[18 * 18 * 18];
            short[] light = new short[18 * 18 * 18];
            int[] tints = new int[4096 * 3];
            java.util.Arrays.fill(tints, 0xFFFFFFFF);
            long mesh = NativeEngine.compileSection(0, 0, 0, modelIds, fluidIds, fluidColors,
                    heights, solid, light, tints);
            assertTrue(mesh > 0L, "native section compile returns a mesh handle");
            assertEquals(1, NativeEngine.meshQuadCount(mesh, 0));
            byte[] layerBytes = NativeEngine.meshLayerBytes(mesh, 0);
            assertEquals(32 + 128, layerBytes.length);
            assertTrue(NativeEngine.meshVisibility(mesh) != 0L);

            float[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
            assertEquals(1, NativeEngine.rendererBeginFrame(identity, 0.0, 0.0, 0.0));
            assertEquals(1, NativeEngine.rendererAttach(mesh, 0, 0, 0));
            long[] command = new long[5];
            assertEquals(1, NativeEngine.rendererGpuCommand(command));
            assertEquals(1L, command[0]);
            assertEquals(mesh, command[3]);
            assertEquals(32 + 128, (int) command[4]);
            assertEquals(0, NativeEngine.rendererBuildLayer(0), "draw waits for GPU readiness");
            assertEquals(1, NativeEngine.rendererGpuReady(command[2], true));
            assertEquals(1, NativeEngine.rendererBuildLayer(0));
            NativeBindings.DrawData draw = new NativeBindings.DrawData();
            assertTrue(NativeEngine.rendererDraw(0, draw));
            assertEquals(6, draw.indexCount);
            assertEquals(1, draw.quadCount);
            assertEquals(2, draw.bakedBufferOffset);
            assertEquals(0, draw.bufferStartOffset);
            assertEquals(1, NativeEngine.rendererShutdown());
            assertEquals(2, NativeEngine.rendererGpuCommand(command));
            assertEquals(2L, command[0]);
            assertEquals(1, NativeEngine.meshDestroy(mesh));
        }

        NativeEngine.setProfile(2);
        assertEquals(2, NativeEngine.profile());
        NativeEngine.onWorldChanged(dir, true, 2, 0, 8);
        assertTrue(NativeEngine.loaded(), "engine reloads on world change");
    }

    private static double sq(double value) {
        return value * value;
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
