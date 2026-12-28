package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.gui.components.debug.DebugEntryChunkRenderStats;
import net.minecraft.client.gui.components.debug.DebugGroups;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * F3 integration: appends FCR lines to the vanilla "Chunk Rendering" debug group (the same
 * group {@link DebugEntryChunkRenderStats} fills), so they render with the exact vanilla F3
 * layout, wrapping and column placement. No vanilla debug entry is replaced or hidden.
 * Lines show whether the native primary renderer is actually active (not just the toggle),
 * the refusal reason when ownership was refused, engine state and chunk counters.
 */
@Mixin(DebugEntryChunkRenderStats.class)
public abstract class FcrDebugOverlayMixin {
    @Inject(method = "display", at = @At("TAIL"))
    private void fcr$appendDebugLines(DebugScreenDisplayer displayer, Level level,
                                      LevelChunk clientChunk, LevelChunk serverChunk, CallbackInfo ci) {
        try {
            List<String> lines = FcrBridge.debugOverlayLines();
            if (!lines.isEmpty()) {
                displayer.addToGroup(DebugGroups.CHUNK_RENDERING, lines);
            }
        } catch (Throwable ignored) {
            // Debug overlay decoration must never break vanilla F3 rendering.
        }
    }
}
