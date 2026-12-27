package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

/**
 * The occlusion graph built a fresh offset Frustum (matrix, plane data, vectors) for every frustum
 * update. This overwrite hands out a thread-local scratch frustum with identical math instead.
 */
@Mixin(SectionOcclusionGraph.class)
public abstract class SectionOcclusionGraphFrustumMixin {
    @Overwrite
    private static Frustum offsetFrustum(Frustum frustum) {
        return FcrBridge.occlusionFrustum(frustum);
    }
}
