package dev.fcr.tests;

import dev.fcr.benchmark.reference.ReferenceVisGraph;
import dev.fcr.core.visibility.VisibilityMaskFlood;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VisibilityMaskFloodTest {
    private static final int CELLS = VisibilityMaskFlood.CELLS;

    @Test
    void matchesVanillaReferenceForRandomDensities() {
        VisibilityMaskFlood.Scratch scratch = new VisibilityMaskFlood.Scratch();
        int[] densities = {0, 1, 5, 20, 40, 60, 80, 95, 99, 100};
        for (int density : densities) {
            Random random = new Random(9000L + density);
            for (int pattern = 0; pattern < 30; pattern++) {
                boolean[] opaque = new boolean[CELLS];
                long[] words = new long[CELLS / 64];
                int open = 0;
                for (int i = 0; i < CELLS; i++) {
                    boolean isOpaque = random.nextInt(100) < density;
                    opaque[i] = isOpaque;
                    if (isOpaque) {
                        words[i >> 6] |= 1L << (i & 63);
                    } else {
                        open++;
                    }
                }
                long expected = ReferenceVisGraph.resolve(opaque);
                long actual = scratch.resolve(words, open);
                assertEquals(expected, actual, "density " + density + " pattern " + pattern);
                assertSymmetric(actual);
            }
        }
    }

    @Test
    void structuredTerrainPatternsMatchReference() {
        VisibilityMaskFlood.Scratch scratch = new VisibilityMaskFlood.Scratch();
        // 1. Solid ground with a horizontal tunnel through the middle.
        assertPattern(scratch, (x, y, z) -> y < 8 && !(y == 4 || y == 5));
        // 2. Hollow room: opaque walls, open inside.
        assertPattern(scratch, (x, y, z) -> x == 0 || x == 15 || y == 0 || y == 15 || z == 0 || z == 15);
        // 3. Open top box (only four walls) with a pillar in the center.
        assertPattern(scratch, (x, y, z) -> x == 0 || x == 15 || z == 0 || z == 15 || (x == 8 && z == 8));
        // 4. Checkerboard of opaque blocks.
        assertPattern(scratch, (x, y, z) -> ((x + y + z) & 1) == 0);
        // 5. Single open cell in a solid block (only sees nothing).
        assertPattern(scratch, (x, y, z) -> !(x == 7 && y == 7 && z == 7));
    }

    private static void assertPattern(VisibilityMaskFlood.Scratch scratch, CellTest test) {
        boolean[] opaque = new boolean[CELLS];
        long[] words = new long[CELLS / 64];
        int open = 0;
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    int cell = VisibilityMaskFlood.index(x, y, z);
                    boolean isOpaque = test.opaque(x, y, z);
                    opaque[cell] = isOpaque;
                    if (isOpaque) {
                        words[cell >> 6] |= 1L << (cell & 63);
                    } else {
                        open++;
                    }
                }
            }
        }
        long expected = ReferenceVisGraph.resolve(opaque);
        long actual = scratch.resolve(words, open);
        assertEquals(expected, actual);
        assertSymmetric(actual);
    }

    private static void assertSymmetric(long mask) {
        for (int a = 0; a < 6; a++) {
            for (int b = 0; b < 6; b++) {
                boolean ab = (mask & 1L << (a + b * 6)) != 0L;
                boolean ba = (mask & 1L << (b + a * 6)) != 0L;
                assertEquals(ab, ba, "mask not symmetric at " + a + "," + b);
            }
        }
    }

    @FunctionalInterface
    private interface CellTest {
        boolean opaque(int x, int y, int z);
    }
}
