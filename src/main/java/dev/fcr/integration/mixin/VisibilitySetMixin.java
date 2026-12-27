package dev.fcr.integration.mixin;

import dev.fcr.core.visibility.VisibilityMaskSink;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.BitSet;

/** Writes a precomputed 36-bit face visibility mask into the game's table. */
@Mixin(VisibilitySet.class)
public abstract class VisibilitySetMixin implements VisibilityMaskSink {
    private static final int FACING_PAIRS = 36;

    @Shadow
    @Final
    private BitSet data;

    @Override
    public void fcr$applyPairMask(long pairMask) {
        BitSet bits = this.data;
        for (int i = 0; i < FACING_PAIRS; i++) {
            boolean visible = (pairMask & 1L << i) != 0L;
            if (bits.get(i) != visible) {
                bits.set(i, visible);
            }
        }
    }
}
