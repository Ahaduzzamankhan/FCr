package dev.fcr.worldgen;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

public interface FcrNoiseBiomeLookup {
    Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ);
}
