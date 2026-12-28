package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FabricBootstrap;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Gates FCR mixins on the module registry. Sodium hooks are applied only when the Sodium family
 * is loaded and the matching companion module is enabled. FCR never takes over rendering.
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
        if (MixinBindings.isAlwaysApplied(simple)) {
            return true;
        }
        if (MixinBindings.isSodiumCompanion(simple)) {
            if (!FabricBootstrap.sodiumFamilyLoaded()) {
                return false;
            }
            OptimizationModule module = MixinBindings.moduleFor(simple);
            return module == null || FcrRuntime.active(module);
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
