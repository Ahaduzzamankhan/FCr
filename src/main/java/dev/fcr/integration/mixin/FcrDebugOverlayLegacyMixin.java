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

import java.util.Iterator;
import java.util.List;
//?}

//? if <26.4 {
@Mixin(DebugScreenOverlay.class)
public abstract class FcrDebugOverlayLegacyMixin {
    @Unique
    private static final String FCR_PREFIX = "FCR ";
    @Unique
    private static final String FCR_COLON_PREFIX = "FCR:";
    @Unique
    private static final String FACP_COLON_PREFIX = "FACP:";

    @Inject(method = "extractLines", at = @At("HEAD"), require = 0)
    private void fcr$addLinesOnce(GuiGraphicsExtractor graphics, List<String> lines,
                                   boolean left, int y, CallbackInfo ci) {
        if (!left || lines == null) {
            return;
        }
        List<String> extra;
        try {
            extra = FcrBridge.debugOverlayLines();
        } catch (Throwable ignored) {
            return;
        }
        if (extra == null || extra.isEmpty()) {
            return;
        }
        try {
            Iterator<String> iterator = lines.iterator();
            while (iterator.hasNext()) {
                String line = iterator.next();
                if (line != null
                        && (line.startsWith(FCR_PREFIX)
                        || line.startsWith(FCR_COLON_PREFIX)
                        || line.startsWith(FACP_COLON_PREFIX))) {
                    iterator.remove();
                }
            }
            for (String line : extra) {
                if (line != null && !line.isEmpty() && !lines.contains(line)) {
                    lines.add(line);
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
//?} else {
//?}
