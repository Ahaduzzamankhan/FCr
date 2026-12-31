package dev.fcr.integration.mixin;

//? if <26.3 {
import dev.fcr.worldgen.FcrNoiseBiomeLookup;
import dev.fcr.worldgen.LegacyTerrainPlanCompiler;
import net.minecraft.util.Util;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

@Mixin(NoiseBasedChunkGenerator.class)
public abstract class ChunkGeneratorBiomesLegacyMixin {
    @Inject(
            method = "createBiomes(Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/levelgen/blending/Blender;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkAccess;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD"),
            cancellable = true)
    private void fcr$createBiomes(
            RandomState randomState,
            Blender blender,
            StructureManager structureManager,
            ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!blender.isEmpty()) {
            return;
        }
        FcrNoiseBiomeLookup lookup = LegacyTerrainPlanCompiler.tryCreateBiomeResolver(
                (ChunkGenerator) (Object) this, randomState, chunk);
        if (lookup == null) {
            return;
        }
        BiomeResolver resolver = (quartX, quartY, quartZ, sampler) ->
                lookup.getNoiseBiome(quartX, quartY, quartZ);
        cir.setReturnValue(CompletableFuture.supplyAsync(() -> {
            chunk.fillBiomesFromNoise(resolver, randomState.sampler());
            return chunk;
        }, Util.backgroundExecutor().forName("fcrCreateBiomes")));
    }
}
//?}
