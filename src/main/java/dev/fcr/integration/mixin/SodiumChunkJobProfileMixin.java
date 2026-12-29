package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.FcrBridge;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobTyped;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ChunkJobTyped.class, remap = false)
public abstract class SodiumChunkJobProfileMixin {
    @Unique
    private static final ThreadLocal<Long> FCR_START = new ThreadLocal<>();

    @Inject(method = "execute", at = @At("HEAD"), require = 0)
    private void fcr$startTiming(ChunkBuildContext context, CallbackInfo ci) {
        FCR_START.set(System.nanoTime());
    }

    @Inject(method = "execute", at = @At("RETURN"), require = 0)
    private void fcr$recordTiming(ChunkBuildContext context, CallbackInfo ci) {
        Long start = FCR_START.get();
        FCR_START.remove();
        if (start != null) {
            try {
                FcrBridge.recordCompile(start);
                dev.fcr.compatibility.nativebridge.NativeEngine.pacer()
                        .recordTimeToVisibleMs((System.nanoTime() - start) / 1_000_000.0);
            } catch (Throwable ignored) {
            }
        }
    }
}
