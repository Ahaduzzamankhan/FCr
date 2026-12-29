package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.debug.FcrDebugEntry;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.client.gui.components.debug.DebugScreenEntryList;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/** Adds FCR to the 26.4+ debug overlay with IN_OVERLAY status. */
@Mixin(DebugScreenEntryList.class)
public abstract class FcrDebugEntryListMixin {
    @Shadow
    @Final
    private Map<ResourceKey<DebugScreenEntry>, DebugScreenEntryStatus> allStatuses;

    @Inject(method = "rebuildCurrentList", at = @At("HEAD"))
    private void fcr$enableWithOverlay(CallbackInfo ci) {
        if (!this.allStatuses.containsKey(FcrDebugEntry.KEY)) {
            this.allStatuses.put(FcrDebugEntry.KEY, DebugScreenEntryStatus.IN_OVERLAY);
        }
    }
}
