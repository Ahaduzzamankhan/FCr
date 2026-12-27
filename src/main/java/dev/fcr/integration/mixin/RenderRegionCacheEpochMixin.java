package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A RenderRegionCache lives for one extraction pass. Each new instance starts a new snapshot
 * epoch so block entity snapshots are never shared across frames.
 */
@Mixin(RenderRegionCache.class)
public abstract class RenderRegionCacheEpochMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void fcr$beginRegionEpoch(CallbackInfo ci) {
        if (FcrRuntime.active(OptimizationModule.BLOCK_ENTITY_SNAPSHOT)) {
            FcrBridge.beginRegionEpoch();
        }
    }
}
