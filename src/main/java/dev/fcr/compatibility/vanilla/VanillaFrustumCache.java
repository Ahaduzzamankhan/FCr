package dev.fcr.compatibility.vanilla;

import net.minecraft.client.renderer.culling.Frustum;

/**
 * Thread-local scratch frustums. Vanilla allocates a copied Frustum (and its JOML matrices) for the
 * occlusion offset and for particles on every frame. Reusing the object keeps the same math.
 */
public final class VanillaFrustumCache {
    private static final ThreadLocal<Frustum> OCCLUSION = new ThreadLocal<>();
    private static final ThreadLocal<Frustum> PARTICLES = new ThreadLocal<>();

    private VanillaFrustumCache() {
    }

    /** Same result as {@code new Frustum(source).offsetToFullyIncludeCameraCube(8)} without the allocation. */
    public static Frustum occlusionOffset(Frustum source) {
        Frustum scratch = OCCLUSION.get();
        if (scratch == null) {
            scratch = new Frustum(source);
            OCCLUSION.set(scratch);
        } else {
            scratch.set(source);
        }
        return scratch.offsetToFullyIncludeCameraCube(8);
    }

    /** Same result as {@code new Frustum(source).offset(offset)} without the allocation. */
    public static Frustum offsetCopy(Frustum source, float offset) {
        Frustum scratch = PARTICLES.get();
        if (scratch == null) {
            scratch = new Frustum(source);
            PARTICLES.set(scratch);
        } else {
            scratch.set(source);
        }
        return scratch.offset(offset);
    }
}
