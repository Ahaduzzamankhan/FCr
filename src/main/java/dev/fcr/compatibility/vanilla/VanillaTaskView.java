package dev.fcr.compatibility.vanilla;

import dev.fcr.core.scheduler.TaskScheduler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/** Adapter from vanilla chunk tasks to the pure-Java scheduler view. */
public final class VanillaTaskView implements TaskScheduler.TaskView<SectionRenderDispatcher.RenderSection.SectionTask> {
    public static final VanillaTaskView INSTANCE = new VanillaTaskView();

    private VanillaTaskView() {
    }

    @Override
    public boolean isCancelled(SectionRenderDispatcher.RenderSection.SectionTask task) {
        return task instanceof SectionTaskAccess access && access.fcr$isCancelled();
    }

    @Override
    public boolean isRecompile(SectionRenderDispatcher.RenderSection.SectionTask task) {
        return task.isRecompile();
    }

    @Override
    public int originX(SectionRenderDispatcher.RenderSection.SectionTask task) {
        return task.getRenderOrigin().getX();
    }

    @Override
    public int originY(SectionRenderDispatcher.RenderSection.SectionTask task) {
        return task.getRenderOrigin().getY();
    }

    @Override
    public int originZ(SectionRenderDispatcher.RenderSection.SectionTask task) {
        return task.getRenderOrigin().getZ();
    }
}
