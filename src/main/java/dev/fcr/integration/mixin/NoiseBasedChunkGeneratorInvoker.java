package dev.fcr.integration.mixin;

//? if >=26.4 {
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(NoiseBasedChunkGenerator.class)
public interface NoiseBasedChunkGeneratorInvoker {
    @Invoker("generateCarvingMask")
    CarvingMask fcr$generateCarvingMask(
            ChunkAccess chunk,
            Blender blender,
            RandomState randomState,
            WorldGenRegion carverBiomeRegion,
            NoiseBiomeResolver noiseBiomeResolver,
            LevelHeightAccessor heightAccessor,
            VerticalAnchor.Context verticalAnchorContext);
}
//?} else {
//?}
