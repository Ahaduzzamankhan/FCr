package dev.fcr.tests;

import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.visibility.VisibilityMaskFlood;
import net.caffeinemc.mods.sodium.client.render.chunk.occlusion.VisibilityEncoding;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VisGraphParityTest {
    private static final int CELLS = VisibilityMaskFlood.CELLS;
    private static final int[] DIRECTION_SETS = {21, 22, 25, 37};
    private static final int[] JOIN_MASKS = {0x81, 0x42, 0x24, 0x18};
    private static final int[] DELTAS = {-256, 256, -16, 16, -1, 1};
    private static final Direction[] DIRECTIONS = Direction.values();

    @AfterAll
    static void shutdown() {
        NativeEngine.shutdown();
    }

    private static long[] encodeAll(VisibilitySet[] sets) {
        long[] encoded = new long[sets.length];
        for (int i = 0; i < sets.length; i++) {
            encoded[i] = VisibilityEncoding.encode(sets[i]);
        }
        return encoded;
    }

    private static long joined(long[] encoded, int mask) {
        if (encoded.length == 1) {
            return encoded[0];
        }
        long result = 0L;
        for (int i = 0; i < 4; i++) {
            if ((mask & JOIN_MASKS[i]) != 0) {
                result |= encoded[i];
            }
        }
        return result;
    }

    private static boolean outOfBounds(int cell, int direction) {
        return switch (direction) {
            case 0 -> ((cell >> 8) & 15) == 0;
            case 1 -> ((cell >> 8) & 15) == 15;
            case 2 -> ((cell >> 4) & 15) == 0;
            case 3 -> ((cell >> 4) & 15) == 15;
            case 4 -> (cell & 15) == 0;
            default -> (cell & 15) == 15;
        };
    }

    private static int faceCell(int source, int a, int b) {
        return switch (source) {
            case 0 -> a | (b << 4);
            case 1 -> a | (b << 4) | (15 << 8);
            case 2 -> a | (b << 8);
            case 3 -> a | (15 << 4) | (b << 8);
            case 4 -> (a << 4) | (b << 8);
            default -> 15 | (a << 4) | (b << 8);
        };
    }

    private static VisibilitySet[] referenceResolve(boolean[] opaque, int filled) {
        if (filled == 4096) {
            VisibilitySet none = new VisibilitySet();
            none.setAll(false);
            return new VisibilitySet[]{none};
        }
        if (filled < 256) {
            VisibilitySet all = new VisibilitySet();
            all.setAll(true);
            return new VisibilitySet[]{all};
        }
        boolean[] visited = new boolean[CELLS];
        int[] stackCells = new int[CELLS];
        int[] stackDirs = new int[CELLS];
        VisibilitySet[] result = new VisibilitySet[4];
        for (int bucket = 0; bucket < 4; bucket++) {
            int dirSet = DIRECTION_SETS[bucket];
            VisibilitySet set = new VisibilitySet();
            int complement = (~dirSet) & 63;
            for (int source = 0; source < 6; source++) {
                if ((complement & (1 << source)) == 0) {
                    continue;
                }
                System.arraycopy(opaque, 0, visited, 0, CELLS);
                for (int a = 0; a < 16; a++) {
                    for (int b = 0; b < 16; b++) {
                        int cell = faceCell(source, a, b);
                        if (visited[cell]) {
                            continue;
                        }
                        visited[cell] = true;
                        int exits = 0;
                        int sp = 1;
                        stackCells[0] = cell;
                        stackDirs[0] = dirSet;
                        while (sp > 0) {
                            int frame = sp - 1;
                            int mask = stackDirs[frame];
                            if (mask == 0) {
                                sp--;
                                continue;
                            }
                            int direction = Integer.numberOfTrailingZeros(mask);
                            stackDirs[frame] = mask & ~(1 << direction);
                            int current = stackCells[frame];
                            if (outOfBounds(current, direction)) {
                                exits |= 1 << direction;
                                continue;
                            }
                            int neighbor = current + DELTAS[direction];
                            if (visited[neighbor]) {
                                continue;
                            }
                            visited[neighbor] = true;
                            stackCells[sp] = neighbor;
                            stackDirs[sp] = dirSet;
                            sp++;
                        }
                        for (int to = 0; to < 6; to++) {
                            if ((exits & (1 << to)) != 0) {
                                set.set(DIRECTIONS[source], DIRECTIONS[to], true);
                            }
                        }
                        set.set(DIRECTIONS[source], DIRECTIONS[source], true);
                    }
                }
            }
            result[bucket] = set;
        }
        return result;
    }

    private static long[] nativeResolve(long[] words) {
        long[] buckets = NativeEngine.resolveVisGraphBuckets(words);
        if (buckets == null) {
            return null;
        }
        VisibilitySet[] sets = new VisibilitySet[4];
        for (int bucket = 0; bucket < 4; bucket++) {
            VisibilitySet set = new VisibilitySet();
            long remaining = buckets[bucket];
            while (remaining != 0L) {
                int bit = Long.numberOfTrailingZeros(remaining);
                set.set(DIRECTIONS[bit % 6], DIRECTIONS[(bit / 6) % 6], true);
                remaining &= remaining - 1L;
            }
            sets[bucket] = set;
        }
        return encodeAll(sets);
    }

    private static java.lang.reflect.Constructor<?> fcrGraphCtor;
    private static java.lang.reflect.Method fcrSetOpaque;
    private static java.lang.reflect.Method fcrResolve;

    private static Object newDirectionalGraph() {
        try {
            if (fcrGraphCtor == null) {
                Class<?> cls = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.occlusion.DirectionalVisGraph");
                fcrGraphCtor = cls.getDeclaredConstructor();
                fcrSetOpaque = cls.getMethod("setOpaque", int.class, int.class, int.class);
                fcrResolve = cls.getMethod("resolve");
            }
            return fcrGraphCtor.newInstance();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void assertParity(boolean[] opaque, String label) {
        Object graph = newDirectionalGraph();
        Assumptions.assumeTrue(graph != null, "Sodium DirectionalVisGraph is not available in this version");
        int filled = 0;
        long[] words = new long[CELLS / 64];
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    int cell = VisibilityMaskFlood.index(x, y, z);
                    if (opaque[cell]) {
                        try { fcrSetOpaque.invoke(graph, x, y, z); } catch (Throwable t) { throw new RuntimeException(t); }
                        words[cell >> 6] |= 1L << (cell & 63);
                        filled++;
                    }
                }
            }
        }
        long[] sodium;
        try { sodium = encodeAll((VisibilitySet[]) fcrResolve.invoke(graph)); } catch (Throwable t) { throw new RuntimeException(t); }
        long[] reference = encodeAll(referenceResolve(opaque, filled));
        assertEquals(java.util.Arrays.toString(sodium), java.util.Arrays.toString(reference),
                label + " shape filled " + filled);
        long[] nativeEncoded = nativeResolve(words);
        if (nativeEncoded == null) {
            return;
        }
        for (int mask = 0; mask < 64; mask++) {
            assertEquals(joined(sodium, mask), joined(reference, mask),
                    label + " reference mask " + mask + " filled " + filled);
            if (filled >= 256 && filled < 4096) {
                assertEquals(joined(sodium, mask), joined(nativeEncoded, mask),
                        label + " native mask " + mask + " filled " + filled);
            }
        }
    }

    @Test
    void matchesSodiumAcrossRandomDensities() {
        NativeEngine.initialize(Path.of("build", "test-native"), true, 2, 0, 8);
        Assumptions.assumeTrue(NativeEngine.supportsVisGraphBuckets(),
                "native visgraph buckets symbol is not available: " + NativeEngine.detail());
        int[] densities = {0, 1, 5, 20, 40, 60, 80, 95, 99, 100};
        for (int density : densities) {
            Random random = new Random(4242L + density);
            for (int pattern = 0; pattern < 12; pattern++) {
                assertParity(randomSection(random, density), "density " + density + " pattern " + pattern);
            }
        }
    }

    @Test
    void matchesSodiumOnMixedTerrainAndCaves() {
        NativeEngine.initialize(Path.of("build", "test-native"), true, 2, 0, 8);
        Assumptions.assumeTrue(NativeEngine.supportsVisGraphBuckets(),
                "native visgraph buckets symbol is not available: " + NativeEngine.detail());
        assertParity(cellTest((x, y, z) -> y < 8 && !(y >= 4 && y <= 5 && x > 2 && x < 13 && z > 2 && z < 13)),
                "ground with tunnel");
        assertParity(cellTest((x, y, z) -> y >= 3 && y <= 12
                && !(x >= 5 && x <= 10 && z >= 5 && z <= 10)), "cave cavity");
        assertParity(cellTest((x, y, z) -> !(x == 7 && y == 7 && z == 7)), "single air cell");
        assertParity(cellTest((x, y, z) -> x == 0 || x == 15 || z == 0 || z == 15), "shell");
        assertParity(cellTest((x, y, z) -> (x + y + z) % 3 != 0), "checker");
        assertParity(cellTest((x, y, z) -> y == 0), "floor");
    }

    private static boolean[] randomSection(Random random, int density) {
        boolean[] opaque = new boolean[CELLS];
        for (int i = 0; i < CELLS; i++) {
            opaque[i] = random.nextInt(100) < density;
        }
        return opaque;
    }

    @FunctionalInterface
    private interface CellTest {
        boolean opaque(int x, int y, int z);
    }

    private static boolean[] cellTest(CellTest test) {
        boolean[] opaque = new boolean[CELLS];
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    opaque[VisibilityMaskFlood.index(x, y, z)] = test.opaque(x, y, z);
                }
            }
        }
        return opaque;
    }
}
