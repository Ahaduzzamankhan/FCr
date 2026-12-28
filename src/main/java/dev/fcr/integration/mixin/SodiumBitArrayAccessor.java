package dev.fcr.integration.mixin;

import net.caffeinemc.mods.sodium.client.util.collections.BitArray;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read-only access to Sodium's compact 4096-bit opaque map. */
@Mixin(value = BitArray.class, remap = false)
public interface SodiumBitArrayAccessor {
    @Accessor("words")
    long[] fcr$words();
}
