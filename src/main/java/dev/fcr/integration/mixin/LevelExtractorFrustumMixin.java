package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Reuses the scratch frustum for the per-frame particle cull frustum ({@code new Frustum(cull).offset(-3)}). */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractorFrustumMixin {
    @Redirect(method = "extract", at = @At(value = "NEW",
            target = "(Lnet/minecraft/client/renderer/culling/Frustum;)Lnet/minecraft/client/renderer/culling/Frustum;"))
    private Frustum fcr$reuseParticleFrustum(Frustum original) {
        return FcrBridge.particleFrustum(original);
    }
}
