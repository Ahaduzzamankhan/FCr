package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.debug.FcrDebugEntry;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Registers the FCR vanilla-style F3 entry in Minecraft's debug-screen registry. */
@Mixin(DebugScreenEntries.class)
public abstract class FcrDebugEntriesMixin {
    @Inject(method = "bootstrap", at = @At("TAIL"))
    private static void fcr$registerEntry(WritableRegistry<DebugScreenEntry> registry, CallbackInfo ci) {
        if (registry.getValue(FcrDebugEntry.KEY) == null) {
            Registry.register(registry, FcrDebugEntry.KEY, new FcrDebugEntry());
        }
    }
}
