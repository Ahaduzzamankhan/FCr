package dev.fcr.integration.mixin;

//? if <26.4 {
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
//?}

/**
 * F3 integration for 26.3 and older (legacy DebugScreenOverlay), where there is no
 * vanilla DebugScreenEntry registry. Reuses the single left-column line list passed to
 * {@code extractLines} and removes/adds FCR lines by exact prefix on every frame.
 * This prevents duplicate/triplicate additions when another mixin/profile rebuild calls
 * {@code extractLines} more than once in a frame.
 */
//? if <26.4 {
@Mixin(DebugScreenOverlay.class)
public abstract class FcrDebugOverlayLegacyMixin {
    @Unique
    private static final String FCR_PREFIX = "FCR ";

    @Inject(method = "extractLines", at = @At("TAIL"), require = 0)
    private void fcr$addLinesOnce(GuiGraphicsExtractor graphics, List<String> lines,
                                   boolean left, int y, CallbackInfo ci) {
        try {
            if (!left || lines == null) {
                return;
            }
            // Exact-prefix removal is enough for FCR-owned lines; never touch any vanilla line.
            lines.removeIf(line -> line != null && line.startsWith(FCR_PREFIX));
            for (String line : FcrBridge.debugOverlayLines()) {
                if (line != null && !line.isEmpty()) {
                    lines.add(line);
                }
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
