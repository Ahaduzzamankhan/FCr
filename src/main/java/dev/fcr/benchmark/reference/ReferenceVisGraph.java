package dev.fcr.benchmark.reference;

import dev.fcr.core.visibility.VisibilityMaskFlood;

import java.util.ArrayDeque;
import java.util.BitSet;

/**
 * Reference implementation of the vanilla visibility flood fill on JDK collections (BitSet, queue,
 * edge set). Returns the 36-bit face mask so it can be compared directly with the fast resolver.
 */
public final class ReferenceVisGraph {
    private ReferenceVisGraph() {
    }

    public static long resolve(boolean[] opaque) {
        BitSet visited = new BitSet(VisibilityMaskFlood.CELLS);
        int opaqueCount = 0;
        for (int i = 0; i < VisibilityMaskFlood.CELLS; i++) {
            if (opaque[i]) {
                visited.set(i);
                opaqueCount++;
            }
        }
        if (opaqueCount < 256) {
            return VisibilityMaskFlood.ALL_PAIRS;
        }
        if (opaqueCount == VisibilityMaskFlood.CELLS) {
            return 0L;
        }
        long pairMask = 0L;
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    if (x != 0 && x != 15 && y != 0 && y != 15 && z != 0 && z != 15) {
                        continue;
                    }
                    int start = x | z << 4 | y << 8;
                    if (visited.get(start)) {
                        continue;
                    }
                    int edgeMask = 0;
                    visited.set(start);
                    queue.add(start);
                    while (!queue.isEmpty()) {
                        int cell = queue.poll();
                        int cx = cell & 15;
                        int cz = cell >> 4 & 15;
                        int cy = cell >> 8 & 15;
                        if (cx == 0) {
                            edgeMask |= 1 << 4;
                        } else if (cx == 15) {
                            edgeMask |= 1 << 5;
                        }
                        if (cy == 0) {
                            edgeMask |= 1 << 0;
                        } else if (cy == 15) {
                            edgeMask |= 1 << 1;
                        }
                        if (cz == 0) {
                            edgeMask |= 1 << 2;
                        } else if (cz == 15) {
                            edgeMask |= 1 << 3;
                        }
                        if (cy > 0) {
                            enqueue(cell - 256, visited, queue);
                        }
                        if (cy < 15) {
                            enqueue(cell + 256, visited, queue);
                        }
                        if (cz > 0) {
                            enqueue(cell - 16, visited, queue);
                        }
                        if (cz < 15) {
                            enqueue(cell + 16, visited, queue);
                        }
                        if (cx > 0) {
                            enqueue(cell - 1, visited, queue);
                        }
                        if (cx < 15) {
                            enqueue(cell + 1, visited, queue);
                        }
                    }
                    for (int a = 0; a < 6; a++) {
                        if ((edgeMask & 1 << a) == 0) {
                            continue;
                        }
                        for (int b = 0; b < 6; b++) {
                            if ((edgeMask & 1 << b) != 0) {
                                pairMask |= 1L << (a + b * 6);
                            }
                        }
                    }
                }
            }
        }
        return pairMask;
    }

    private static void enqueue(int cell, BitSet visited, ArrayDeque<Integer> queue) {
        if (!visited.get(cell)) {
            visited.set(cell);
            queue.add(cell);
        }
    }
}
