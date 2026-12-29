package dev.fcr.integration.mixin;

import com.google.common.collect.ImmutableMap;
import dev.fcr.integration.fabric.FcrBridge;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Map;

@Mixin(SectionCopy.class)
public abstract class SectionCopySnapshotMixin {
    @Redirect(method = "<init>", at = @At(value = "INVOKE",
            target = "Lcom/google/common/collect/ImmutableMap;copyOf(Ljava/util/Map;)Lcom/google/common/collect/ImmutableMap;"))
    private ImmutableMap<BlockPos, BlockEntity> fcr$sharedSnapshot(Map<BlockPos, BlockEntity> source) {
        return FcrBridge.sharedBlockEntities(source);
    }
}
