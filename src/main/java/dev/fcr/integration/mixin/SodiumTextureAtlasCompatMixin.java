package dev.fcr.integration.mixin;

import net.caffeinemc.mods.sodium.client.render.model.SodiumQuadAtlas;
import net.caffeinemc.mods.sodium.client.render.texture.ExtendedTextureAtlas;
import net.caffeinemc.mods.sodium.client.render.texture.SodiumSpriteFinder;
import net.caffeinemc.mods.sodium.client.render.texture.SodiumSpriteFinderImpl;
import net.caffeinemc.mods.sodium.client.render.texture.SpriteFinderCache;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/**
 * Restores Sodium's {@link ExtendedTextureAtlas} sprite-finder hook while FCR is the primary
 * renderer and Sodium's {@code mixin.core} group is disabled.
 *
 * <p>Sodium's Fabric Renderer API renderer (used for moving blocks and other non-terrain models)
 * still runs during takeover and looks up sprites through {@code SpriteFinderCache}, which casts
 * vanilla {@code TextureAtlas} to {@code ExtendedTextureAtlas}. That interface is normally added
 * by Sodium's core {@code TextureAtlasMixin}, which is disabled by the takeover override, so
 * this mixin provides the same tiny hook on its own. It is only applied when FCR ownership is
 * active and Sodium is loaded (see {@link FcrMixinConfigPlugin}); when Sodium is not bypassed,
 * Sodium's own mixin is used and this one is skipped.</p>
 */
@Mixin(TextureAtlas.class)
public abstract class SodiumTextureAtlasCompatMixin implements ExtendedTextureAtlas {
    @Shadow
    @Final
    private Identifier location;

    @Shadow
    private Map<Identifier, TextureAtlasSprite> texturesByName;

    @Shadow
    private TextureAtlasSprite missingSprite;

    @Unique
    private boolean fcr$isBlocks;

    @Inject(method = "upload", at = @At("RETURN"))
    private void fcr$resetSpriteFinder(SpriteLoader.Preparations preparations, CallbackInfo ci) {
        if (this.location.equals(TextureAtlas.LOCATION_BLOCKS)) {
            SpriteFinderCache.resetSpriteFinder();
            this.fcr$isBlocks = true;
        } else if (this.location.equals(TextureAtlas.LOCATION_ITEMS)) {
            SpriteFinderCache.resetItemSpriteFinder();
            this.fcr$isBlocks = false;
        }
    }

    @Override
    public SodiumSpriteFinder sodium$getSpriteFinder() {
        SodiumQuadAtlas atlas = this.fcr$isBlocks ? SodiumQuadAtlas.BLOCK : SodiumQuadAtlas.ITEM;
        return new SodiumSpriteFinderImpl(this.texturesByName, this.missingSprite, atlas);
    }
}
