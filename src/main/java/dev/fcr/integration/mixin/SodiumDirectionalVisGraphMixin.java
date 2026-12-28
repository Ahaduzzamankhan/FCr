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
 * Sodium 0.9.4 companion hook: sends DirectionalVisGraph's compact 4096-bit opaque map to the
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

    // Sodium's DirectionalVisGraph buckets: each bucket stores visibility rows for the three
    // faces in the complement of that bucket's direction set. Restricting the full mask by row
    // gives Sodium its normal directional culling instead of over-drawing all four buckets.
    private static final int[] DIRECTION_SETS = {21, 22, 25, 37};
    private static final long[] BUCKET_ROW_MASKS = buildBucketRowMasks();

    private static long[] buildBucketRowMasks() {
        long[] masks = new long[DIRECTION_SETS.length];
        for (int bucket = 0; bucket < masks.length; bucket++) {
            int complement = (~DIRECTION_SETS[bucket]) & 63;
            long rows = 0L;
            for (int from = 0; from < 6; from++) {
                if ((complement & (1 << from)) != 0) {
                    rows |= 0x3FL << (from * 6);
                    rows |= 1L << (from + from * 6);
                }
            }
            masks[bucket] = rows;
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
                long bucketMask = mask & BUCKET_ROW_MASKS[bucket];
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
