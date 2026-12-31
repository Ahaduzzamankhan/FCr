package dev.fcr.integration.mixin;

//? if >=26.4 {
import dev.fcr.worldgen.FcrNoiseBiomeLookup;
import dev.fcr.worldgen.NativeBiomeResolver;
import dev.fcr.worldgen.NativeBiomeSourceCompiler;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorBiomesMixin {
    @Inject(method = "createNoiseBiomes", at = @At("HEAD"), cancellable = true)
    private void fcr$createNoiseBiomes(
            RandomState randomState,
            Blender blender,
            ProtoChunk protoChunk,
            PalettedContainerFactory containerFactory,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!blender.isEmpty()) {
            return;
        }
        if (protoChunk.isUpgrading() && protoChunk.getNoiseBiomeChunk() != null) {
            return;
        }
        FcrNoiseBiomeLookup lookup = NativeBiomeSourceCompiler.tryCreateResolver(
                (ChunkGenerator) (Object) this, randomState, protoChunk);
        if (lookup == null) {
            return;
        }
        NoiseBiomeResolver resolver = lookup::getNoiseBiome;
        protoChunk.fillNoiseBiomesFromNoise(containerFactory, resolver);
        cir.setReturnValue(CompletableFuture.completedFuture(protoChunk));
    }

    @Inject(method = "createBiomes", at = @At("HEAD"), cancellable = true)
    private void fcr$createBiomes(
            NoiseBiomeResolver noiseBiomeResolver,
            RandomState randomState,
            ChunkAccess protoChunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        CompletableFuture<ChunkAccess> nativeFuture = NativeBiomeResolver.tryCreateBiomes(
                noiseBiomeResolver, randomState, protoChunk);
        if (nativeFuture != null) {
            cir.setReturnValue(nativeFuture);
        }
    }
}
//?}
