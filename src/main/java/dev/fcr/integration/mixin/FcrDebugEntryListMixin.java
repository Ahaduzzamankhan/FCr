package dev.fcr.integration.mixin;

//? if >=26.4 {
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
//?}

/**
 * Adds FCR to the debug screen with IN_OVERLAY status (26.4+ only). The FCR lines show only
 * while the F3 overlay is on (F3 key toggled), and stay visible the whole time it is on.
 * Existing user choices in debug-profile.json are preserved.
 *
 * <p>The status is restored on every rebuild because {@code load()} can return early and
 * {@code resetToProfile()} replaces the whole status map.</p>
 */
//? if >=26.4 {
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
//?} else {
/*import org.spongepowered.asm.mixin.Mixin;

@Mixin(targets = "net.minecraft.client.gui.components.debug.DebugScreenEntryList")
public abstract class FcrDebugEntryListMixin {
}
*///?}
