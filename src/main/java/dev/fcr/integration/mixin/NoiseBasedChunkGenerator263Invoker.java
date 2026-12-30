package dev.fcr.integration.mixin;

//? if 26.3 {
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(NoiseBasedChunkGenerator.class)
public interface NoiseBasedChunkGenerator263Invoker {
    @Invoker("createNoiseChunk")
    NoiseChunk fcr$createNoiseChunk(
            ChunkAccess chunk,
            StructureManager structureManager,
            Blender blender,
            RandomState randomState,
            NoiseSettings noiseSettings);

    @Invoker("generateCarvers")
    void fcr$generateCarvers(
            ChunkAccess chunk,
            Blender blender,
            NoiseChunk noiseChunk,
            RandomState randomState,
            BiomeManager biomeManager,
            WorldGenRegion worldGenRegion,
            MaterialRule materialRule);
}
//?}
