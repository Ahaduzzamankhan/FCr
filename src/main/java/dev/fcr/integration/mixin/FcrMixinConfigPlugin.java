package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.ownership.OwnershipDecision;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FabricBootstrap;
import dev.fcr.integration.fabric.FabricRendererTakeover;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Gates every mixin on the module registry. Mixins of disabled modules (config off, or owned by
 * another renderer) are not applied at all, so FCR leaves those code paths untouched.
 */
public final class FcrMixinConfigPlugin implements IMixinConfigPlugin {
    private String mixinPackage;

    @Override
    public void onLoad(String mixinPackage) {
        this.mixinPackage = mixinPackage;
        FabricBootstrap.bootstrap(message -> System.out.println(message));
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String simple = mixinClassName;
        if (this.mixinPackage != null && simple.startsWith(this.mixinPackage + ".")) {
            simple = simple.substring(this.mixinPackage.length() + 1);
        }
        int lastDot = simple.lastIndexOf('.');
        if (lastDot >= 0) {
            simple = simple.substring(lastDot + 1);
        }
        // UI mixins (pause menu button) are not tied to an optimization module and always apply.
        if (MixinBindings.isAlwaysApplied(simple)) {
            return true;
        }
        if (MixinBindings.isSodiumCompat(simple)) {
            // The compat hook must be present whenever Sodium's core TextureAtlasMixin is
            // bypassed, which is exactly the state where the generated companion override mod
            // is loaded. Gating only on FCR ownership left a crash window: if ownership was
            // refused for any reason after the companion had already disabled Sodium's core
            // mixins, Sodium's FRAPI cast the vanilla atlas to ExtendedTextureAtlas on the
            // first moving-block quad and the game crashed with ClassCastException.
            OwnershipDecision ownership = FcrRuntime.ownership();
            boolean fcrActive = ownership != null && ownership.fcrActive();
            return (fcrActive || FabricRendererTakeover.companionLoadedNow())
                    && FabricBootstrap.sodiumFamilyLoaded();
        }
        if (MixinBindings.isSodiumCoop(simple)) {
            OwnershipDecision ownership = FcrRuntime.ownership();
            boolean fcrActive = ownership != null && ownership.fcrActive();
            return !fcrActive && !FabricRendererTakeover.companionLoadedNow()
                    && FabricBootstrap.sodiumFamilyLoaded();
        }
        if (MixinBindings.isPrimaryOnly(simple)) {
            OwnershipDecision ownership = FcrRuntime.ownership();
            return ownership != null && ownership.fcrActive();
        }
        OptimizationModule module = MixinBindings.moduleFor(simple);
        return module == null || FcrRuntime.active(module);
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
