package dev.fcr.integration.mixin;

import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.world.level.levelgen.synth.NormalNoise$OctaveInfo")
public interface NormalNoiseOctaveAccessor {
    @Accessor("octaveIndex")
    int fcr$octaveIndex();

    @Accessor("frequency")
    double fcr$frequency();

    @Accessor("amplitude")
    double fcr$amplitude();
}
