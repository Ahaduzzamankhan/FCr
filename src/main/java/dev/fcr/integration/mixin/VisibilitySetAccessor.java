package dev.fcr.integration.mixin;

import net.minecraft.client.renderer.chunk.VisibilitySet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.BitSet;

/** Direct access to the 36-bit face-visibility bitset, avoiding repeated Direction lookups. */
@Mixin(VisibilitySet.class)
public interface VisibilitySetAccessor {
    @Accessor("data")
    BitSet fcr$data();
}
