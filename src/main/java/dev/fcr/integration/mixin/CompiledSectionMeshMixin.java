package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/**
 * Per-layer mesh queries happen for every visible section, every frame. Vanilla uses EnumMap
 * lookups; this keeps a small array indexed by layer ordinal plus a layer bitmask.
 */
@Mixin(CompiledSectionMesh.class)
public abstract class CompiledSectionMeshMixin {
    @Unique
    private static final int fcr$TRANSLUCENT_BIT = 1 << ChunkSectionLayer.TRANSLUCENT.ordinal();

    @Shadow
    @Final
    private Map<ChunkSectionLayer, SectionMesh.SectionDraw> draws;

    @Unique
    private final SectionMesh.SectionDraw[] fcr$draws = new SectionMesh.SectionDraw[3];
    @Unique
    private int fcr$layerMask;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void fcr$fillFastTable(TranslucencyPointOfView pointOfView, SectionCompiler.Results results,
                                   long compileTaskStartTimeNs, CallbackInfo ci) {
        if (!FcrRuntime.active(OptimizationModule.MESH_FAST_LOOKUP)) {
            return;
        }
        ChunkSectionLayer[] layers = FcrBridge.chunkLayers();
        int mask = 0;
        for (ChunkSectionLayer layer : layers) {
            SectionMesh.SectionDraw draw = this.draws.get(layer);
            this.fcr$draws[layer.ordinal()] = draw;
            if (draw != null) {
                mask |= 1 << layer.ordinal();
            }
        }
        this.fcr$layerMask = mask;
    }

    @Inject(method = "getSectionDraw", at = @At("HEAD"), cancellable = true)
    private void fcr$fastGetSectionDraw(ChunkSectionLayer layer, CallbackInfoReturnable<SectionMesh.SectionDraw> cir) {
        if (FcrRuntime.active(OptimizationModule.MESH_FAST_LOOKUP)) {
            cir.setReturnValue(this.fcr$draws[layer.ordinal()]);
        }
    }

    @Inject(method = "isEmpty", at = @At("HEAD"), cancellable = true)
    private void fcr$fastIsEmpty(ChunkSectionLayer layer, CallbackInfoReturnable<Boolean> cir) {
        if (FcrRuntime.active(OptimizationModule.MESH_FAST_LOOKUP)) {
            cir.setReturnValue(this.fcr$draws[layer.ordinal()] == null);
        }
    }

    @Inject(method = "hasRenderableLayers", at = @At("HEAD"), cancellable = true)
    private void fcr$fastHasRenderableLayers(CallbackInfoReturnable<Boolean> cir) {
        if (FcrRuntime.active(OptimizationModule.MESH_FAST_LOOKUP)) {
            cir.setReturnValue(this.fcr$layerMask != 0);
        }
    }

    @Inject(method = "hasTranslucentGeometry", at = @At("HEAD"), cancellable = true)
    private void fcr$fastHasTranslucentGeometry(CallbackInfoReturnable<Boolean> cir) {
        if (FcrRuntime.active(OptimizationModule.MESH_FAST_LOOKUP)) {
            cir.setReturnValue((this.fcr$layerMask & fcr$TRANSLUCENT_BIT) != 0);
        }
    }

    @Inject(method = "close", at = @At("RETURN"))
    private void fcr$clearFastTable(CallbackInfo ci) {
        for (int i = 0; i < this.fcr$draws.length; i++) {
            this.fcr$draws[i] = null;
        }
        this.fcr$layerMask = 0;
    }
}
