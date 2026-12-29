package dev.fcr.integration.mixin;

//? if <26.4 {
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.DebugScreenOverlay;
//? if <26.4 {
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
//?}
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
//?}

/**
 * F3 integration for 26.3 and older, which predate the vanilla debug-entry system: appends
 * FCR lines to the left debug column list before vanilla draws it. On 26.4+ the native
 * {@code FcrDebugEntry} is used instead and this mixin is gated off by the mixin plugin.
 */
//? if <26.4 {
@Mixin(DebugScreenOverlay.class)
public abstract class FcrDebugOverlayLegacyMixin {
    @Inject(method = "extractLines", at = @At("HEAD"), require = 0)
    private void fcr$addLines(GuiGraphicsExtractor graphics, List<String> lines, boolean left, int y, CallbackInfo ci) {
        try {
            if (left && lines != null) {
                lines.addAll(FcrBridge.debugOverlayLines());
            }
        } catch (Throwable ignored) {
            // Debug text must never break vanilla F3 rendering.
        }
    }
}
//?} else {
/*import org.spongepowered.asm.mixin.Mixin;

@Mixin(net.minecraft.client.gui.components.DebugScreenOverlay.class)
public abstract class FcrDebugOverlayLegacyMixin {
}*/
//?}
