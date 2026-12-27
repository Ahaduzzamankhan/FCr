package dev.fcr.core.visibility;

/**
 * Resolves the 6x6 section face visibility table from a 16x16x16 opaque block map.
 *
 * <p>Same result as the vanilla flood fill: two faces can see each other when they touch the same
 * connected component of non-opaque cells. This implementation uses primitive arrays only, so a
 * resolve allocates nothing after the scratch object exists.</p>
 *
 * <p>Cell index layout (same as vanilla): {@code x | z << 4 | y << 8}. Direction ordinals are
 * {@code DOWN, UP, NORTH, SOUTH, WEST, EAST} = 0..5.</p>
 */
public final class VisibilityMaskFlood {
    public static final int GRID = 16;
    public static final int CELLS = GRID * GRID * GRID;
    public static final int FACINGS = 6;
    public static final long ALL_PAIRS = (1L << (FACINGS * FACINGS)) - 1L;
    private static final int MIN_OPEN_CELLS_FOR_ALL_VISIBLE = 256;
    private static final int X_STEP = 1;
    private static final int Z_STEP = 16;
    private static final int Y_STEP = 256;

    private static final int[] BOUNDARY = buildBoundary();

    private VisibilityMaskFlood() {
    }

    private static int[] buildBoundary() {
        int[] indices = new int[1352];
        int count = 0;
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) {
                for (int z = 0; z < GRID; z++) {
                    if (x != 0 && x != GRID - 1 && y != 0 && y != GRID - 1 && z != 0 && z != GRID - 1) {
                        continue;
                    }
                    indices[count++] = index(x, y, z);
                }
            }
        }
        return indices;
    }

    public static int index(int x, int y, int z) {
        return (x & 15) | (z & 15) << 4 | (y & 15) << 8;
    }

    public static int boundaryCount() {
        return BOUNDARY.length;
    }

    public static int boundaryIndex(int i) {
        return BOUNDARY[i];
    }

    /** Edge bit for one cell: bit 0 DOWN, 1 UP, 2 NORTH, 3 SOUTH, 4 WEST, 5 EAST. */
    public static int edgeMask(int cell) {
        int mask = 0;
        int x = cell & 15;
        int y = cell >> 8 & 15;
        int z = cell >> 4 & 15;
        if (x == 0) {
            mask |= 1 << 4;
        } else if (x == 15) {
            mask |= 1 << 5;
        }
        if (y == 0) {
            mask |= 1 << 0;
        } else if (y == 15) {
            mask |= 1 << 1;
        }
        if (z == 0) {
            mask |= 1 << 2;
        } else if (z == 15) {
            mask |= 1 << 3;
        }
        return mask;
    }

    /** Reusable working memory for one resolve. Not thread-safe; keep one per thread. */
    public static final class Scratch {
        private final long[] visited = new long[CELLS / 64];
        private final int[] queue = new int[CELLS];

        /**
         * @param opaque bitset over the 4096 cells, bit {@code i} set when cell {@code i} is opaque
         * @param openCells number of non-opaque cells (the caller tracks it while filling the map)
         * @return 36-bit table, bit {@code a + b * 6} set when faces a and b can see each other
         */
        public long resolve(long[] opaque, int openCells) {
            if (openCells >= CELLS - MIN_OPEN_CELLS_FOR_ALL_VISIBLE) {
                return ALL_PAIRS;
            }
            if (openCells <= 0) {
                return 0L;
            }
            System.arraycopy(opaque, 0, this.visited, 0, this.visited.length);
            long pairMask = 0L;
            for (int boundaryPos = 0; boundaryPos < BOUNDARY.length; boundaryPos++) {
                int start = BOUNDARY[boundaryPos];
                if (this.isVisited(start)) {
                    continue;
                }
                int edgeMask = 0;
                this.setVisited(start);
                this.queue[0] = start;
                int head = 0;
                int tail = 1;
                while (head < tail) {
                    int cell = this.queue[head++];
                    edgeMask |= edgeMask(cell);
                    int x = cell & 15;
                    int z = cell >> 4 & 15;
                    int y = cell >> 8 & 15;
                    if (y > 0) {
                        int neighbor = cell - Y_STEP;
                        if (!this.isVisited(neighbor)) {
                            this.setVisited(neighbor);
                            this.queue[tail++] = neighbor;
                        }
                    }
                    if (y < 15) {
                        int neighbor = cell + Y_STEP;
                        if (!this.isVisited(neighbor)) {
                            this.setVisited(neighbor);
                            this.queue[tail++] = neighbor;
                        }
                    }
                    if (z > 0) {
                        int neighbor = cell - Z_STEP;
                        if (!this.isVisited(neighbor)) {
                            this.setVisited(neighbor);
                            this.queue[tail++] = neighbor;
                        }
                    }
                    if (z < 15) {
                        int neighbor = cell + Z_STEP;
                        if (!this.isVisited(neighbor)) {
                            this.setVisited(neighbor);
                            this.queue[tail++] = neighbor;
                        }
                    }
                    if (x > 0) {
                        int neighbor = cell - X_STEP;
                        if (!this.isVisited(neighbor)) {
                            this.setVisited(neighbor);
                            this.queue[tail++] = neighbor;
                        }
                    }
                    if (x < 15) {
                        int neighbor = cell + X_STEP;
                        if (!this.isVisited(neighbor)) {
                            this.setVisited(neighbor);
                            this.queue[tail++] = neighbor;
                        }
                    }
                }
                for (int a = 0; a < FACINGS; a++) {
                    if ((edgeMask & 1 << a) == 0) {
                        continue;
                    }
                    for (int b = 0; b < FACINGS; b++) {
                        if ((edgeMask & 1 << b) != 0) {
                            pairMask |= 1L << (a + b * FACINGS);
                        }
                    }
                }
            }
            return pairMask;
        }

        private boolean isVisited(int cell) {
            return (this.visited[cell >> 6] & (1L << (cell & 63))) != 0L;
        }

        private void setVisited(int cell) {
            this.visited[cell >> 6] |= 1L << (cell & 63);
        }
    }
}
