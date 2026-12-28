package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.components.debug.DebugColumn;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * F3 integration: appends a small FCR block directly under the vanilla left debug column
 * (primary-renderer ON/OFF with the refusal reason, native engine state, draw/compile
 * counters). It only adds lines after vanilla has drawn its own debug text — no vanilla entry
 * is replaced, hidden or altered.
 */
@Mixin(DebugScreenOverlay.class)
public abstract class FcrDebugOverlayMixin {
    @Shadow
    private DebugColumn leftColumn;

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void fcr$appendDebugLines(GuiGraphicsExtractor graphics, CallbackInfo ci) {
        try {
            if (!((DebugScreenOverlay) (Object) this).showDebugScreen()) {
                return;
            }
            List<String> lines = FcrBridge.debugOverlayLines();
            if (lines.isEmpty()) {
                return;
            }
            // Same font the debug screen uses; draw our block right below the left column.
            var font = net.minecraft.client.Minecraft.getInstance().font;
            int x = 2;
            int y = 2 + this.leftColumn.getHeightSoFar() + 4;
            int maxW = 0;
            for (String line : lines) {
                maxW = Math.max(maxW, font.width(line));
            }
            int boxW = maxW + 8;
            int boxH = lines.size() * 10 + 4;
            graphics.fill(x, y - 2, x + boxW, y - 2 + boxH, 0xA0000000);
            boolean first = lines.get(0).contains(": ON");
            int color = first ? 0xFF63D68A : lines.get(0).contains("refused") ? 0xFFFFC24B : 0xFFFFFFFF;
            for (int i = 0; i < lines.size(); i++) {
                int lineColor = i == 0 ? color : 0xFFFFFFFF;
                graphics.text(font, Component.literal(lines.get(i)), x + 4, y + i * 10, lineColor);
            }
        } catch (Throwable ignored) {
            // Debug overlay decoration must never break vanilla F3 rendering.
        }
    }
}
