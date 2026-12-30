package dev.fcr.integration.mixin;

//? if 26.3 {
import dev.fcr.worldgen.RegistryPlanCompiler;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseBasedChunkGenerator263Mixin {
    @Shadow
    @Final
    private Holder<NoiseGeneratorSettings> settings;

    @Inject(
            method = "buildTerrain(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/blending/Blender;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/biome/BiomeManager;Lnet/minecraft/server/level/WorldGenRegion;Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD"),
            cancellable = true)
    private void fcr$buildTerrain(
            ChunkAccess chunk,
            Blender blender,
            RandomState randomState,
            StructureManager structureManager,
            BiomeManager biomeManager,
            WorldGenRegion carverBiomeRegion,
            Set<Holder<Biome>> possibleBiomes,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        CompletableFuture<ChunkAccess> nativeFuture = RegistryPlanCompiler.tryBuildTerrain(
                this.settings, chunk, randomState, blender.isEmpty(), null);
        if (nativeFuture == null) {
            return;
        }
        CompletableFuture<ChunkAccess> result = nativeFuture.thenApply(builtChunk -> {
            try {
                if (!SharedConstants.DEBUG_DISABLE_CARVERS) {
                    NoiseGeneratorSettings value = this.settings.value();
                    NoiseChunk noiseChunk = ((NoiseBasedChunkGenerator263Invoker) (Object) this).fcr$createNoiseChunk(
                            builtChunk,
                            structureManager,
                            blender,
                            randomState,
                            value.noiseSettings().clampToHeightAccessor(builtChunk.getHeightAccessorForGeneration()));
                    try {
                        ((NoiseBasedChunkGenerator263Invoker) (Object) this).fcr$generateCarvers(
                                builtChunk,
                                blender,
                                noiseChunk,
                                randomState,
                                biomeManager,
                                carverBiomeRegion,
                                value.materialRule().value());
                    } finally {
                        noiseChunk.close();
                    }
                }
            } catch (Throwable ignored) {
            }
            return builtChunk;
        });
        cir.setReturnValue(result);
    }
}
//?}
