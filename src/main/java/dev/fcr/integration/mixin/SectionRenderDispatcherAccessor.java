package dev.fcr.integration.mixin;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.concurrent.locks.ReentrantLock;

/** Accessor for the copy lock that guards section mesh replacement against render-thread copies. */
@Mixin(SectionRenderDispatcher.class)
public interface SectionRenderDispatcherAccessor {
    @Accessor("copyLock")
    ReentrantLock fcr$copyLock();
}
