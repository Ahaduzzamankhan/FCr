package dev.fcr.integration.mixin;

import dev.fcr.compatibility.vanilla.SectionTaskAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Read-only access to the cancel flag of SectionTask for the scheduler adapter and fallback queue. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$SectionTask")
public abstract class SectionTaskAccessMixin implements SectionTaskAccess {
    @Shadow
    protected volatile boolean isCancelled;

    @Override
    public boolean fcr$isCancelled() {
        return this.isCancelled;
    }
}
