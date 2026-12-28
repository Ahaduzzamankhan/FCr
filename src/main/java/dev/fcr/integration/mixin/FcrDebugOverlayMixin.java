package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * F3 integration matching vanilla's debug overlay style: compact, left-aligned lines with
 * vanilla's per-line translucent grey backing ({@code 0x90505050}) anchored at the bottom-left so
 * it never covers the top-left vanilla column or the right-side Sodium boxes.
 */
@Mixin(DebugScreenOverlay.class)
public abstract class FcrDebugOverlayMixin {
    private static final int VANILLA_LINE_BG = 0x90505050;
    private static final int VANILLA_TEXT = 0xFFE0E0E0;
    private static final int LINE_HEIGHT = 9;

    @Shadow
    private Font font;

    @Shadow
    private net.minecraft.client.Minecraft minecraft;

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
            int screenW = this.minecraft.getWindow().getGuiScaledWidth();
            int screenH = this.minecraft.getWindow().getGuiScaledHeight();
            int maxW = Math.max(80, screenW / 2 - 8);
            int totalH = lines.size() * LINE_HEIGHT;
            // Bottom-left above the bottom screen edge so it never overlaps vanilla left/right F3.
            int startY = Math.max(2, screenH - totalH - 4);
            int x = 2;
            for (int i = 0; i < lines.size(); i++) {
                String clipped = this.font.plainSubstrByWidth(lines.get(i), maxW);
                if (clipped.isEmpty()) {
                    continue;
                }
                int lineW = this.font.width(clipped);
                int y = startY + i * LINE_HEIGHT;
                graphics.fill(x - 1, y - 1, x + lineW + 1, y + LINE_HEIGHT - 1, VANILLA_LINE_BG);
                graphics.text(this.font, Component.literal(clipped), x, y, VANILLA_TEXT);
            }
        } catch (Throwable ignored) {
            // Debug overlay decoration must never break vanilla F3 rendering.
        }
    }
}
