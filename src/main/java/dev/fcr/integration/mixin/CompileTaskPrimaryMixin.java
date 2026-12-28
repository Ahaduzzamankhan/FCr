package dev.fcr.integration.mixin;

import dev.fcr.compatibility.vanilla.SectionTaskAccess;
import dev.fcr.integration.renderer.FcrNativeRenderer;
import dev.fcr.integration.renderer.FcrSectionCompiler;
import dev.fcr.integration.renderer.FcrSectionMesh;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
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
            fcr$failOpen("native section compile failed for " + pos, error);
            return;
        }
        if (((SectionTaskAccess) this).fcr$isCancelled()) {
            if (mesh != null) {
                mesh.close();
            }
            cir.setReturnValue(SectionTaskResult.CANCELLED);
            return;
        }
        if (mesh == null) {
            // Native compile produced nothing (missing renderer export, cancelled extraction,
            // failed allocation...). Do not install an empty mesh and do not cancel: let the
            // vanilla compiler handle this section exactly once.
            fcr$failOpen("native section compile returned no mesh for " + pos + "; vanilla compiler handles this section", null);
            return;
        }
        try {
            SectionRenderAccessor section = (SectionRenderAccessor) (Object) this.this$1;
            SectionRenderDispatcher dispatcher = section.fcr$dispatcher();
            ReentrantLock copyLock = ((SectionRenderDispatcherAccessor) (Object) dispatcher).fcr$copyLock();
            copyLock.lock();
            try {
                SectionMesh old = section.fcr$setSectionMesh(mesh);
                FcrNativeRenderer.attachMesh(mesh);
                if (old != null) {
                    section.fcr$releaseSectionMesh(old);
                }
            } finally {
                copyLock.unlock();
            }
        } catch (Throwable error) {
            // Install failed part-way. Close our mesh (vanilla will replace/release anything
            // partially installed through its own setSectionMesh path) and fall through to the
            // vanilla compiler instead of propagating into the chunk-builder worker.
            try {
                mesh.close();
            } catch (Throwable ignored) {
                // already closed
            }
            fcr$failOpen("native section install failed for " + pos, error);
            return;
        }
        cir.setReturnValue(SectionTaskResult.SUCCESSFUL);
    }

    private static final java.util.concurrent.atomic.AtomicBoolean FCR_FAIL_OPEN_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean();

    private static void fcr$failOpen(String message, Throwable error) {
        if (FCR_FAIL_OPEN_WARNED.compareAndSet(false, true)) {
            if (error != null) {
                dev.fcr.integration.fabric.FcrMod.LOGGER.error("[FCR] primary renderer: " + message, error);
            } else {
                dev.fcr.integration.fabric.FcrMod.LOGGER.error("[FCR] primary renderer: " + message);
            }
        }
    }
}
