package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.integration.fabric.FcrBridge;
import net.caffeinemc.mods.sodium.client.render.chunk.occlusion.DirectionalVisGraph;
import net.caffeinemc.mods.sodium.client.util.collections.BitArray;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Sodium 0.9.4 hook: sends DirectionalVisGraph's compact 4096-bit opaque map to the
 * Rust visibility BFS in one call and rebuilds Sodium's four VisibilitySet buckets from the
 * returned 36-bit face mask. Falls through to Sodium's Java implementation on any failure.
 */
@Mixin(value = DirectionalVisGraph.class, remap = false)
public abstract class SodiumDirectionalVisGraphMixin {
    @Shadow
    @Final
    private BitArray blocks;

    @Shadow
    private int filled;

    // Sodium's DirectionalVisGraph buckets: each bucket stores visibility pairs for the three
    // faces in the complement of that bucket's direction set. A bucket can contain a pair where
    // only one side is in the complement, and Sodium stores both directions of every pair.
    // Keep every bit whose first OR second direction is in the complement so the result stays
    // symmetric. Keeping only one side drops pairs in one direction and hides visible sections.
    // Sodium's per-bucket search is a monotone walk, so this is a conservative superset of its
    // result: it can only draw extra sections, never hide a visible one.
    private static final int[] DIRECTION_SETS = {21, 22, 25, 37};
    private static final long[] BUCKET_MASKS = buildBucketMasks();

    private static long[] buildBucketMasks() {
        long[] masks = new long[DIRECTION_SETS.length];
        for (int bucket = 0; bucket < masks.length; bucket++) {
            int complement = (~DIRECTION_SETS[bucket]) & 63;
            long pairs = 0L;
            for (int direction = 0; direction < 6; direction++) {
                if ((complement & (1 << direction)) != 0) {
                    // All pairs whose second direction is this face.
                    pairs |= 0x3FL << (direction * 6);
                    // All pairs whose first direction is this face.
                    for (int to = 0; to < 6; to++) {
                        pairs |= 1L << (direction + to * 6);
                    }
                }
            }
            masks[bucket] = pairs;
        }
        return masks;
    }

    @Inject(method = "resolve", at = @At("HEAD"), cancellable = true, require = 0)
    private void fcr$resolveWithRust(CallbackInfoReturnable<VisibilitySet[]> cir) {
        try {
            if (!FcrRuntime.active(dev.fcr.core.optimization.OptimizationModule.SODIUM_DIRECTIONAL_VISGRAPH)
                    || !NativeEngine.loaded()) {
                return;
            }
            if (!(this.blocks instanceof SodiumBitArrayAccessor accessor)) {
                return;
            }
            long[] words = accessor.fcr$words();
            if (words == null || words.length < 64) {
                return;
            }
            // Match Sodium's two fast paths without crossing into native code.
            if (this.filled >= 4096) {
                NativeEngine.pacer().recordSkippedOpaque();
                VisibilitySet none = new VisibilitySet();
                none.setAll(false);
                cir.setReturnValue(new VisibilitySet[] { none });
                return;
            }
            if (this.filled < 256) {
                VisibilitySet all = new VisibilitySet();
                all.setAll(true);
                cir.setReturnValue(new VisibilitySet[] { all });
                return;
            }
            int openCells = Math.max(0, 4096 - this.filled);
            long mask = NativeEngine.resolveNativeOnly(words, openCells);
            if (mask < 0L) {
                FcrRuntime.counters().increment(dev.fcr.core.profiling.Counter.NATIVE_FALLBACKS);
                return;
            }
            FcrRuntime.counters().increment(dev.fcr.core.profiling.Counter.NATIVE_VISIBILITY);
            FcrRuntime.counters().increment(dev.fcr.core.profiling.Counter.VISGRAPH_RESOLVES);
            VisibilitySet[] result = new VisibilitySet[4];
            for (int bucket = 0; bucket < result.length; bucket++) {
                VisibilitySet set = new VisibilitySet();
                java.util.BitSet bits = ((VisibilitySetAccessor) set).fcr$data();
                bits.clear();
                long bucketMask = mask & BUCKET_MASKS[bucket];
                long remaining = bucketMask & 0xFFFFFFFFFL;
                while (remaining != 0L) {
                    bits.set(Long.numberOfTrailingZeros(remaining));
                    remaining &= remaining - 1L;
                }
                result[bucket] = set;
            }
            cir.setReturnValue(result);
        } catch (Throwable error) {
            FcrRuntime.onError(dev.fcr.core.optimization.OptimizationModule.SODIUM_DIRECTIONAL_VISGRAPH, error);
        }
    }
}
