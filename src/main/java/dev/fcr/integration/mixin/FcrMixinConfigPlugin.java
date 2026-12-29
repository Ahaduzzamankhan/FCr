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
 * is loaded and the matching Sodium module is enabled. FCR never takes over rendering.
 */
public final class FcrMixinConfigPlugin implements IMixinConfigPlugin {
    /**
     * Mixins that hook chunk-generation dispatch (FACP). Gated off entirely when C2ME is
     * installed so FCR can never conflict with it, whether C2ME is present or not.
     */
    private static final Set<String> FACP_GENERATION_HOOKS = Set.of("FacpDispatcherCapMixin");

    /** Mixins that are present only in the 26.4+ JAR. */
    private static final Set<String> DEBUG_ENTRY_26_4 = Set.of(
            "FcrDebugEntriesMixin", "FcrDebugEntryListMixin");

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
        // FACP generation hooks must NEVER apply while C2ME is present: C2ME owns its own
        // generation dispatch, and FACP must be inert rather than compete with it. (No FACP
        // generation mixins exist yet — add their names to FACP_GENERATION_HOOKS as they land.)
        if (FabricBootstrap.c2meLoaded() && FACP_GENERATION_HOOKS.contains(simple)) {
            return false;
        }
        // The vanilla debug-entry system only exists on 26.4+; legacy overlay is 26.3 only.
        // Both paths are compile-safe across Stonecutter versions, but the plugin gate ensures
        // classes are never applied in a version where their target API cannot exist.
        if ((simple.equals("FcrDebugEntriesMixin") || simple.equals("FcrDebugEntryListMixin"))
                && !isMinecraftAtLeast26_4()) {
            return false;
        }
        if (simple.equals("FcrDebugOverlayLegacyMixin") && isMinecraftAtLeast26_4()) {
            return false;
        }
        if (MixinBindings.isAlwaysApplied(simple)) {
            return true;
        }
        if (MixinBindings.isSodiumIntegration(simple)) {
            if (!FabricBootstrap.sodiumFamilyLoaded()) {
                return false;
            }
            OptimizationModule module = MixinBindings.moduleFor(simple);
            return module == null || FcrRuntime.active(module);
        }
        OptimizationModule module = MixinBindings.moduleFor(simple);
        return module == null || FcrRuntime.active(module);
    }

    /** True on Minecraft 26.4+ (compares the first two numeric version components). */
    private static boolean isMinecraftAtLeast26_4() {
        try {
            String version = net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer("minecraft")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("");
            String[] parts = version.split("[^0-9]+");
            int major = parts.length > 0 && !parts[0].isEmpty() ? Integer.parseInt(parts[0]) : 0;
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return major > 26 || (major == 26 && minor >= 4);
        } catch (Throwable ignored) {
            return true;
        }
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
