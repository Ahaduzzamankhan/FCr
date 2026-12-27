package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.visibility.VisibilityMaskFlood;
import dev.fcr.core.visibility.VisibilityMaskSink;
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Unique;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.EnumSet;

/**
 * Same face-visibility result as the vanilla flood fill, but on a primitive bitset with no
 * EnumSet, per-component queue or per-pair loops. A vanilla-equivalent JDK fallback runs if the
 * fast path ever throws.
 */
@Mixin(VisGraph.class)
public abstract class VisGraphMixin {
    @Unique
    private static final ThreadLocal<VisibilityMaskFlood.Scratch> fcr$SCRATCH =
            ThreadLocal.withInitial(VisibilityMaskFlood.Scratch::new);
    @Unique
    private final long[] fcr$opaque = new long[VisibilityMaskFlood.CELLS / 64];
    @Unique
    private int fcr$openCells = VisibilityMaskFlood.CELLS;

    @Overwrite
    public void setOpaque(BlockPos pos) {
        int cell = VisibilityMaskFlood.index(pos.getX(), pos.getY(), pos.getZ());
        long bit = 1L << (cell & 63);
        int word = cell >> 6;
        if ((this.fcr$opaque[word] & bit) == 0L) {
            this.fcr$opaque[word] |= bit;
            this.fcr$openCells--;
        }
    }

    @Overwrite
    public VisibilitySet resolve() {
        VisibilitySet visibilitySet = new VisibilitySet();
        if (!FcrRuntime.active(OptimizationModule.VISGRAPH_FAST)) {
            this.fcr$vanillaResolve(visibilitySet);
            return visibilitySet;
        }
        try {
            // Native Rust engine when loaded; Java bitmask flood fill otherwise or on failure.
            long pairMask = FcrBridge.visibilityMask(this.fcr$opaque, this.fcr$openCells, fcr$SCRATCH.get());
            ((VisibilityMaskSink) visibilitySet).fcr$applyPairMask(pairMask);
            FcrRuntime.counters().increment(Counter.VISGRAPH_RESOLVES);
        } catch (Throwable error) {
            FcrRuntime.counters().increment(Counter.VISGRAPH_FALLBACKS);
            FcrRuntime.onError(OptimizationModule.VISGRAPH_FAST, error);
            this.fcr$vanillaResolve(visibilitySet);
        }
        return visibilitySet;
    }

    /** Vanilla-equivalent flood fill on JDK collections, used only as a safe fallback. */
    @Unique
    private void fcr$vanillaResolve(VisibilitySet out) {
        int open = this.fcr$openCells;
        if (VisibilityMaskFlood.CELLS - open < 256) {
            out.setAll(true);
            return;
        }
        if (open == 0) {
            out.setAll(false);
            return;
        }
        BitSet visited = new BitSet(VisibilityMaskFlood.CELLS);
        for (int word = 0; word < this.fcr$opaque.length; word++) {
            long bits = this.fcr$opaque[word];
            while (bits != 0L) {
                visited.set((word << 6) + Long.numberOfTrailingZeros(bits));
                bits &= bits - 1L;
            }
        }
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int i = 0; i < VisibilityMaskFlood.boundaryCount(); i++) {
            int start = VisibilityMaskFlood.boundaryIndex(i);
            if (visited.get(start)) {
                continue;
            }
            EnumSet<Direction> edges = EnumSet.noneOf(Direction.class);
            visited.set(start);
            queue.add(start);
            while (!queue.isEmpty()) {
                int cell = queue.poll();
                int x = cell & 15;
                int z = cell >> 4 & 15;
                int y = cell >> 8 & 15;
                if (x == 0) {
                    edges.add(Direction.WEST);
                } else if (x == 15) {
                    edges.add(Direction.EAST);
                }
                if (y == 0) {
                    edges.add(Direction.DOWN);
                } else if (y == 15) {
                    edges.add(Direction.UP);
                }
                if (z == 0) {
                    edges.add(Direction.NORTH);
                } else if (z == 15) {
                    edges.add(Direction.SOUTH);
                }
                if (y > 0) {
                    this.fcr$enqueue(cell - 256, visited, queue);
                }
                if (y < 15) {
                    this.fcr$enqueue(cell + 256, visited, queue);
                }
                if (z > 0) {
                    this.fcr$enqueue(cell - 16, visited, queue);
                }
                if (z < 15) {
                    this.fcr$enqueue(cell + 16, visited, queue);
                }
                if (x > 0) {
                    this.fcr$enqueue(cell - 1, visited, queue);
                }
                if (x < 15) {
                    this.fcr$enqueue(cell + 1, visited, queue);
                }
            }
            out.add(edges);
        }
    }

    @Unique
    private void fcr$enqueue(int cell, BitSet visited, ArrayDeque<Integer> queue) {
        if (!visited.get(cell)) {
            visited.set(cell);
            queue.add(cell);
        }
    }
}
