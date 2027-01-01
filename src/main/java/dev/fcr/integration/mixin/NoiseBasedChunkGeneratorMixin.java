package dev.fcr.integration.mixin;

//? if >=26.4 {
import dev.fcr.worldgen.RegistryPlanCompiler;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseBasedChunkGeneratorMixin {
    @org.spongepowered.asm.mixin.Unique
    private static final java.util.concurrent.atomic.AtomicBoolean FCR_CARVE_FAILURE_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean();
    @Shadow
    @Final
    private Holder<NoiseGeneratorSettings> settings;

    @Inject(
            method = "buildTerrain(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/blending/Blender;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/server/level/WorldGenRegion;Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD"),
            cancellable = true)
    private void fcr$buildTerrain(
            ChunkAccess chunk,
            Blender blender,
            RandomState randomState,
            StructureManager structureManager,
            WorldGenRegion carverBiomeRegion,
            Set<Holder<Biome>> possibleBiomes,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!blender.isEmpty() || dev.fcr.compatibility.nativebridge.NativeEngine.worldgen() == null) {
            return;
        }
        CarvingMask carvingMask = null;
        try {
            if (!SharedConstants.DEBUG_DISABLE_CARVERS) {
                var sampler = randomState.createClimateSampler(SamplerContext.builder().enableCaches().build());
                NoiseBiomeResolver resolver = ((ChunkGenerator) (Object) this)
                        .getBiomeSource()
                        .createResolver(sampler);
                carvingMask = ((NoiseBasedChunkGeneratorInvoker) (Object) this).fcr$generateCarvingMask(
                        chunk,
                        blender,
                        randomState,
                        carverBiomeRegion,
                        resolver,
                        chunk.getHeightAccessorForGeneration(),
                        randomState.verticalAnchors());
            }
        } catch (Throwable ignored) {
            if (FCR_CARVE_FAILURE_LOGGED.compareAndSet(false, true)) {
                System.out.println("[FCR] 26.4 native terrain carving mask failed: " + ignored);
            }
            return;
        }
        CompletableFuture<ChunkAccess> nativeFuture = RegistryPlanCompiler.tryBuildTerrain(
                this.settings, chunk, randomState, true, carvingMask);
        if (nativeFuture != null) {
            cir.setReturnValue(nativeFuture);
        }
    }
}
//?}
