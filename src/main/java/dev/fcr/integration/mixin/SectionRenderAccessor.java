package dev.fcr.integration.mixin;

import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Accessor for installing the native section mesh on a RenderSection. */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public interface SectionRenderAccessor {
    @Invoker("setSectionMesh")
    SectionMesh fcr$setSectionMesh(SectionMesh mesh);

    @Invoker("releaseSectionMesh")
    void fcr$releaseSectionMesh(SectionMesh mesh);

    @Accessor("this$0")
    SectionRenderDispatcher fcr$dispatcher();
}
