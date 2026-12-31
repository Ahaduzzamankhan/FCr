package dev.fcr.integration.mixin;

//? if >=26.1.2 {
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import net.caffeinemc.mods.sodium.client.render.chunk.occlusion.DirectionalVisGraph;
import net.caffeinemc.mods.sodium.client.util.collections.BitArray;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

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
                    || !NativeEngine.loaded()
                    || !NativeEngine.supportsVisGraphBuckets()) {
                return;
            }
            if (!(this.blocks instanceof SodiumBitArrayAccessor accessor)) {
                return;
            }
            long[] words = accessor.fcr$words();
            if (words == null || words.length < 64) {
                return;
            }
            if (this.filled == 4096) {
                NativeEngine.pacer().recordSkippedOpaque();
                VisibilitySet none = new VisibilitySet();
                none.setAll(false);
                cir.setReturnValue(new VisibilitySet[] { none, none, none, none });
                return;
            }
            if (this.filled < 256) {
                VisibilitySet all = new VisibilitySet();
                all.setAll(true);
                cir.setReturnValue(new VisibilitySet[] { all, all, all, all });
                return;
            }
            long[] buckets = NativeEngine.resolveVisGraphBuckets(words);
            if (buckets == null) {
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
                long remaining = buckets[bucket];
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
//?} else {
//?}
