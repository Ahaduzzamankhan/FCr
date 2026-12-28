package dev.fcr.integration.mixin;

import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.compatibility.vanilla.SectionTaskAccess;
import dev.fcr.integration.renderer.FcrNativeRenderer;
import dev.fcr.integration.renderer.FcrSectionCompiler;
import dev.fcr.integration.renderer.FcrSectionMesh;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Primary-renderer compile path. Vanilla SectionCompiler and its Java meshing are bypassed;
 * Minecraft data is extracted into primitive buffers and compiled by the Rust mesher. The
 * resulting FcrSectionMesh is installed on the RenderSection and the old mesh is closed, which
 * detaches the old GPU resources in the Rust renderer.
 */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$CompileTask")
public abstract class CompileTaskPrimaryMixin {
    @Shadow
    @Final
    private RenderSectionRegion region;

    @Shadow
    @Final
    SectionRenderDispatcher.RenderSection this$1;

    @Inject(method = "doTask", at = @At("HEAD"), cancellable = true)
    private void fcr$nativeCompile(SectionBufferBuilderPack buffers, CallbackInfoReturnable<SectionTaskResult> cir) {
        if (!FcrNativeRenderer.primaryActive()) {
            return;
        }
        if (((SectionTaskAccess) this).fcr$isCancelled()) {
            cir.setReturnValue(SectionTaskResult.CANCELLED);
            return;
        }
        long sectionNode = this.this$1.getSectionNode();
        SectionPos pos = SectionPos.of(sectionNode);
        FcrSectionMesh mesh = null;
        try {
            mesh = FcrSectionCompiler.compile(pos, this.region, () -> ((SectionTaskAccess) this).fcr$isCancelled());
        } catch (Throwable error) {
            System.err.println("[FCR] native section compile error: " + error);
        }
        if (((SectionTaskAccess) this).fcr$isCancelled()) {
            if (mesh != null) {
                mesh.close();
            }
            cir.setReturnValue(SectionTaskResult.CANCELLED);
            return;
        }
        SectionMesh newMesh = mesh != null ? mesh : CompiledSectionMesh.EMPTY;
        SectionRenderAccessor section = (SectionRenderAccessor) (Object) this.this$1;
        SectionRenderDispatcher dispatcher = section.fcr$dispatcher();
        ReentrantLock copyLock = ((SectionRenderDispatcherAccessor) (Object) dispatcher).fcr$copyLock();
        copyLock.lock();
        try {
            SectionMesh old = section.fcr$setSectionMesh(newMesh);
            if (mesh != null) {
                FcrNativeRenderer.attachMesh(mesh);
            }
            if (old != null) {
                section.fcr$releaseSectionMesh(old);
            }
        } finally {
            copyLock.unlock();
        }
        cir.setReturnValue(SectionTaskResult.SUCCESSFUL);
    }
}
