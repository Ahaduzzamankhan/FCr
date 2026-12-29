package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Runs the section AABB frustum test in the native Rust engine when the loaded library exports
 * the frustum math functions. The matrix is copied into a reusable thread-local float buffer
 * (no allocation per test); the result is identical to the vanilla JOML test (-2 inside,
 * -1 intersect, 0 outside). If native math is unavailable or the module is off, the vanilla code
 * path runs unchanged.
 */
@Mixin(Frustum.class)
public abstract class FrustumVisibilityMixin {
    @Unique
    private static final ThreadLocal<float[]> fcr$MATRIX = ThreadLocal.withInitial(() -> new float[16]);

    @Shadow
    @Final
    private Matrix4f matrix;
    @Shadow
    private double camX;
    @Shadow
    private double camY;
    @Shadow
    private double camZ;

    @Inject(method = "isVisible", at = @At("HEAD"), cancellable = true)
    private void fcr$nativeIsVisible(AABB box, CallbackInfoReturnable<Boolean> cir) {
        // Cheap early-out before copying the matrix: when the module was turned off at runtime
        // (safe fallback) or no native engine is loaded, vanilla math runs unchanged.
        if (!FcrRuntime.active(OptimizationModule.FRUSTUM_REUSE) || !NativeEngine.loaded()) {
            return;
        }
        float[] m = fcr$MATRIX.get();
        Matrix4f mat = this.matrix;
        m[0] = mat.m00();
        m[1] = mat.m01();
        m[2] = mat.m02();
        m[3] = mat.m03();
        m[4] = mat.m10();
        m[5] = mat.m11();
        m[6] = mat.m12();
        m[7] = mat.m13();
        m[8] = mat.m20();
        m[9] = mat.m21();
        m[10] = mat.m22();
        m[11] = mat.m23();
        m[12] = mat.m30();
        m[13] = mat.m31();
        m[14] = mat.m32();
        m[15] = mat.m33();
        int result = FcrBridge.frustumTestAabb(m, box.minX, box.minY, box.minZ,
                box.maxX, box.maxY, box.maxZ, this.camX, this.camY, this.camZ);
        if (result != Integer.MIN_VALUE) {
            cir.setReturnValue(result == -2 || result == -1);
        }
    }
}
