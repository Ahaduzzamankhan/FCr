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

/**
 * Adds FCR to the default F3 profile the first time it is seen. Existing user choices in
 * debug-profile.json are preserved.
 */
@Mixin(DebugScreenEntryList.class)
public abstract class FcrDebugEntryListMixin {
    @Shadow
    @Final
    private Map<ResourceKey<DebugScreenEntry>, DebugScreenEntryStatus> allStatuses;

    @Shadow
    public abstract void rebuildCurrentList();

    @Inject(method = "load", at = @At("TAIL"))
    private void fcr$enableByDefault(CallbackInfo ci) {
        if (!this.allStatuses.containsKey(FcrDebugEntry.KEY)) {
            this.allStatuses.put(FcrDebugEntry.KEY, DebugScreenEntryStatus.ALWAYS_ON);
            this.rebuildCurrentList();
        }
    }
}
