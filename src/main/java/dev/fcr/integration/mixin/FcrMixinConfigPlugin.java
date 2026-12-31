package dev.fcr.integration.mixin;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.integration.fabric.FabricBootstrap;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.util.List;
import java.util.Set;

public final class FcrMixinConfigPlugin implements IMixinConfigPlugin {
    private static final Set<String> FACP_GENERATION_HOOKS = Set.of(
            "FacpDispatcherCapMixin", "FacpDispatcherStatsMixin",
            "ChunkGeneratorBiomesMixin", "NoiseBasedChunkGeneratorMixin", "NoiseBasedChunkGeneratorInvoker",
            "ChunkGeneratorBiomes263Mixin", "NoiseBasedChunkGenerator263Mixin", "NoiseBasedChunkGenerator263Invoker",
            "NoiseBasedChunkGeneratorLegacyMixin", "NoiseBasedChunkGeneratorLegacy262Mixin",
            "ChunkGeneratorBiomesLegacyMixin", "RandomStateSeedCaptureMixin");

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
        if (FabricBootstrap.c2meLoaded() && FACP_GENERATION_HOOKS.contains(simple)) {
            return false;
        }
        if (FACP_GENERATION_HOOKS.contains(simple)) {
            return true;
        }
        if (simple.equals("LevelRendererFrameMixin")
                || simple.equals("CompileTaskProfileMixin") || simple.equals("CompileTaskProfileLegacyMixin")
                || simple.equals("SectionCopySnapshotMixin") || simple.equals("RenderRegionCacheEpochMixin")) {
            return true;
        }
        if ((simple.equals("FcrDebugEntriesMixin") || simple.equals("FcrDebugEntryListMixin"))
                && !isMinecraftAtLeast26_4()) {
            return false;
        }
        if ((simple.equals("RandomStateAccessor")
                || simple.equals("NormalNoiseAccessor")
                || simple.equals("NormalNoiseOctaveAccessor")
                || simple.equals("XoroshiroRandomSourceAccessor")
                || simple.equals("Xoroshiro128PlusPlusAccessor"))
                && !isMinecraftAtLeast26_3()) {
            return false;
        }
        if ((simple.equals("ChunkGeneratorBiomesMixin")
                || simple.equals("NoiseBasedChunkGeneratorMixin")
                || simple.equals("NoiseBasedChunkGeneratorInvoker"))
                && !isMinecraftAtLeast26_4()) {
            return false;
        }
        if ((simple.equals("ChunkGeneratorBiomes263Mixin")
                || simple.equals("NoiseBasedChunkGenerator263Mixin")
                || simple.equals("NoiseBasedChunkGenerator263Invoker"))
                && !isMinecraft26_3()) {
            return false;
        }
        if ((simple.equals("NoiseBasedChunkGeneratorLegacyMixin")
                || simple.equals("ChunkGeneratorBiomesLegacyMixin")
                || simple.equals("RandomStateSeedCaptureMixin"))
                && isMinecraftAtLeast26_3()) {
            return false;
        }
        if (simple.equals("FcrDebugOverlayLegacyMixin") && isMinecraftAtLeast26_4()) {
            return false;
        }
        if (simple.equals("SodiumDirectionalVisGraphMixin")
                && (!isMinecraftAtLeast26_1_2()
                || !sodiumClassExists("net.caffeinemc.mods.sodium.client.render.chunk.occlusion.DirectionalVisGraph"))) {
            return false;
        }
        if (simple.equals("SodiumSortingTaskMixin")
                && (!sodiumClassExists("net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderSortingTask")
                || !sodiumClassExists("net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkSortOutput"))) {
            return false;
        }
        if ((simple.equals("SodiumChunkBuilderMixin") || simple.equals("SodiumRedstoneCoalescerMixin"))
                && (!sodiumClassExists("net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder")
                || !hasSodiumScheduleTask3())) {
            return false;
        }
        if ((simple.equals("SodiumBitArrayAccessor") || simple.equals("VisibilitySetAccessor"))
                && (!isMinecraftAtLeast26_1_2()
                || !sodiumClassExists("net.caffeinemc.mods.sodium.client.render.chunk.occlusion.DirectionalVisGraph")
                || !sodiumClassExists("net.caffeinemc.mods.sodium.client.util.collections.BitArray"))) {
            return false;
        }
        if (simple.equals("SodiumChunkJobProfileMixin")) {
            return sodiumClassExists("net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobTyped")
                    && sodiumClassExists("net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext");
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

    private static boolean hasSodiumScheduleTask3() {
        try {
            ClassNode node = MixinService.getService().getBytecodeProvider()
                    .getClassNode("net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder");
            if (node == null || node.methods == null) {
                return false;
            }
            for (MethodNode method : node.methods) {
                if ("scheduleTask".equals(method.name)
                        && Type.getArgumentTypes(method.desc).length == 3) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean sodiumClassExists(String name) {
        try {
            return MixinService.getService().getBytecodeProvider().getClassNode(name) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isMinecraftAtLeast26_3() {
        try {
            String version = net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer("minecraft")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("");
            String[] parts = version.split("[^0-9]+");
            int major = parts.length > 0 && !parts[0].isEmpty() ? Integer.parseInt(parts[0]) : 0;
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return major > 26 || (major == 26 && minor >= 3);
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isMinecraft26_3() {
        try {
            String version = net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer("minecraft")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("");
            String[] parts = version.split("[^0-9]+");
            int major = parts.length > 0 && !parts[0].isEmpty() ? Integer.parseInt(parts[0]) : 0;
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            int patch = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
            return major == 26 && minor == 3 && patch == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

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

    private static boolean isMinecraftAtLeast26_1_2() {
        try {
            String version = net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer("minecraft")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("");
            String[] parts = version.split("[^0-9]+");
            int major = parts.length > 0 && !parts[0].isEmpty() ? Integer.parseInt(parts[0]) : 0;
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            int patch = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
            if (major != 26) {
                return major > 26;
            }
            if (minor != 1) {
                return minor > 1;
            }
            return patch >= 2;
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
