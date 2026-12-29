package dev.fcr.integration.fabric.debug;

//? if >=26.4 {
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.gui.components.debug.DebugEntryCategory;
import net.minecraft.client.gui.components.debug.DebugGroups;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
//?}

/**
 * Native F3 debug entry (26.4+). It uses vanilla's own debug group, background, font scale
 * and F3 toggle system, so FCR lines stay small and match vanilla debug text.
 * On 26.3 the vanilla debug-entry system does not exist yet, so this type is an inert stub
 * and the registration mixins below are no-ops.
 */
//? if >=26.4 {
public final class FcrDebugEntry implements DebugScreenEntry {
    public static final ResourceKey<DebugScreenEntry> KEY = ResourceKey.create(
            ClientRegistries.DEBUG_SCREEN_ENTRY,
            Identifier.fromNamespaceAndPath("fcr", "sodium"));

    @Override
    public void display(DebugScreenDisplayer displayer, Level level, LevelChunk clientChunk, LevelChunk serverChunk) {
        if (!FcrRuntime.bootstrapped()) {
            return;
        }
        try {
            for (String line : FcrBridge.debugOverlayLines()) {
                displayer.addToGroup(DebugGroups.MISC, line);
            }
        } catch (Throwable ignored) {
            // Debug text must never break the frame.
        }
    }

    @Override
    public boolean isAllowed(boolean reducedDebugInfo) {
        return !reducedDebugInfo;
    }

    @Override
    public DebugEntryCategory category() {
        return DebugEntryCategory.RENDERER;
    }
}
//?} else {
/*public final class FcrDebugEntry {
    private FcrDebugEntry() {
    }
}
*///?}
