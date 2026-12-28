package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.integration.fabric.FcrBridge;
import net.caffeinemc.mods.sodium.client.render.chunk.occlusion.DirectionalVisGraph;
import net.caffeinemc.mods.sodium.client.util.collections.BitArray;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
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
                for (int from = 0; from < 6; from++) {
                    for (int to = 0; to < 6; to++) {
                        if ((mask & (1L << (from + to * 6))) != 0L) {
                            set.set(Direction.from3DDataValue(from), Direction.from3DDataValue(to), true);
                        }
                    }
                }
                result[bucket] = set;
            }
            cir.setReturnValue(result);
        } catch (Throwable error) {
            FcrRuntime.onError(dev.fcr.core.optimization.OptimizationModule.SODIUM_DIRECTIONAL_VISGRAPH, error);
        }
    }
}
