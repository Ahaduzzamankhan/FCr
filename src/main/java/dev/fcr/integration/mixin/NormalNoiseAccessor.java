package dev.fcr.integration.mixin;

import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(NormalNoise.class)
public interface NormalNoiseAccessor {
    @Accessor("octaves")
    List<?> fcr$octaves();

    @Accessor("normalizationFactor")
    double fcr$normalizationFactor();
}
