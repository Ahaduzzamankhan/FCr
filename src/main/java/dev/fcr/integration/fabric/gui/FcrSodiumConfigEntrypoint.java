package dev.fcr.integration.fabric.gui;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.config.FcrConfig;
import dev.fcr.config.GenerationLoadingMode;
import dev.fcr.config.PerformanceProfile;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler;
import net.caffeinemc.mods.sodium.api.config.option.OptionFlag;
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact;
import net.caffeinemc.mods.sodium.api.config.structure.BooleanOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.EnumOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ModOptionsBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionGroupBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionPageBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

public final class FcrSodiumConfigEntrypoint implements ConfigEntryPoint {
    private static final Identifier ICON = Identifier.fromNamespaceAndPath("fcr", "textures/gui/config-icon.png");
    private static final StorageEventHandler SAVE = () -> FcrRuntime.config().save();

    @Override
    public void registerConfigLate(ConfigBuilder builder) {
        String version = FabricLoader.getInstance().getModContainer("fcr")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("dev");

        ModOptionsBuilder mod = builder.registerOwnModOptions()
                .setName("FCR")
                .setVersion(version)
                .setNonTintedIcon(ICON);

        OptionGroupBuilder chunk = builder.createOptionGroup()
                .setName(Component.literal("Chunk Preparation"))
                .addOption(this.booleanOption(builder, "optimization.sodium.directionalVisGraph",
                        "Rust Occlusion BFS",
                        "Sends Sodium's DirectionalVisGraph opaque map to the Rust flood fill. Falls back to Sodium's Java resolver on error.",
                        OptionImpact.HIGH))
                .addOption(this.booleanOption(builder, "optimization.sodium.workerPacing",
                        "Worker Pacing",
                        "Caps Sodium's chunk-builder worker count to the FCR profile budget and tracks rebuild pacing.",
                        OptionImpact.MEDIUM))
                .addOption(this.booleanOption(builder, "optimization.sodium.redstoneCoalescing",
                        "Redstone Coalescing",
                        "Records rapid repeated dirty-section rebuild marks from redstone bursts.",
                        OptionImpact.LOW))
                .addOption(this.booleanOption(builder, "optimization.sodium.translucentSorting",
                        "Translucent Sorting Helpers",
                        "Enables FCR's translucent sort helpers and job counters beside Sodium's sorter.",
                        OptionImpact.MEDIUM));

        OptionGroupBuilder worldgen = builder.createOptionGroup()
                .setName(Component.literal("World Generation"))
                .addOption(this.booleanOption(builder, "optimization.worldgen.terrain",
                        "Native Terrain Generation",
                        "Run terrain, biome, aquifer, surface-rule and ore-vein generation in the Rust engine on all supported versions. Vanilla generation runs when disabled or a plan is unsupported. Applies without a restart.",
                        OptionImpact.MEDIUM, false, null))
                .addOption(this.booleanOption(builder, "worldgen.csp.enabled",
                        "CSP Density Pruning (Experimental)",
                        "Interval-bounds pruning of density evaluation. Currently slower than the default path on the overworld router; enable to experiment. Applies without a restart.",
                        OptionImpact.LOW, false, NativeEngine::setCspEnabled))
                .addOption(this.intOption(builder, "worldgen.cellSize",
                        "Density Cell Size",
                        "Density sampling cell size for native terrain generation. 4 uses 4x4x4 cells; 8 uses 4 horizontal and 8 vertical cells (8 horizontal and 4 vertical in the End), matching vanilla's cell layout for faster generation with accurate terrain. Applies without a restart.",
                        OptionImpact.HIGH, 4, 8, false, NativeEngine::setCellSize))
                .addOption(this.booleanOption(builder, "worldgen.customDatapack.enabled",
                        "Custom Datapack Worldgen (Experimental)",
                        "Full native support for custom datapack worldgen, including domain-warp density nodes. Off by default; unsupported custom nodes still fall back to vanilla. Applies without a restart.",
                        OptionImpact.MEDIUM, false, null))
                .addOption(this.loadingModeOption(builder))
                .addOption(this.booleanOption(builder, "optimization.generation.aquifers",
                        "Aquifer Fluids",
                        "Use aquifer fluids in native terrain generation. Disabling uses plain sea/lava levels instead. Applies to newly generated chunks without a restart.",
                        OptionImpact.HIGH, false, null))
                .addOption(this.booleanOption(builder, "optimization.generation.isolation",
                        "Isolated Generation",
                        "Caps in-flight chunk generation when frame time rises, so mob AI, ticking and gameplay stay smooth while chunks load heavily. Chunk loading slows down instead of the game lagging. Applies without a restart.",
                        OptionImpact.MEDIUM, false, null))
                .addOption(this.intOption(builder, "optimization.generation.viewAheadDistance",
                        "View-Ahead Distance",
                        "Extra chunks outside the game render distance covered by view-ahead loading. Applies without a restart.",
                        OptionImpact.LOW, 0, 16, false))
                .addOption(this.intOption(builder, "optimization.generation.viewAheadBudget",
                        "View-Ahead Budget",
                        "Maximum chunks view-ahead loading starts every half second. Raise it for faster chunk loading at higher CPU cost; lower it to protect FPS.",
                        OptionImpact.LOW, 1, 64, false))
                .addOption(this.intOption(builder, "optimization.generation.maxInFlight",
                        "Generation In-Flight Cap",
                        "Maximum in-flight chunk generations in the Rust scheduler. 0 = auto from profile and CPU count. Takes effect on world load.",
                        OptionImpact.MEDIUM, 0, 64, true));

        OptionGroupBuilder facp = builder.createOptionGroup()
                .setName(Component.literal("Chunk Generation (FACP)"))
                .addOption(this.booleanOption(builder, "optimization.facp.enabled",
                        "FACP Generation Scheduling",
                        "Adaptive Rust-backed in-flight chunk-generation cap for singleplayer/integrated worlds. Vanilla generation algorithms and results are unchanged. Automatically stands down when C2ME is installed.",
                        OptionImpact.MEDIUM, false, null));

        OptionGroupBuilder engine = builder.createOptionGroup()
                .setName(Component.literal("Native Engine"))
                .addOption(this.booleanOption(builder, "native.enabled",
                        "Use Rust Native Engine",
                        "Use the Rust library for visibility batches when it loads. Disable to force the Java fallback.",
                        OptionImpact.HIGH))
                .addOption(this.profileOption(builder))
                .addOption(this.intOption(builder, "native.maxThreads",
                        "Native Worker Limit",
                        "Maximum Rust worker threads, capped at this PC's logical thread count. 0 derives the limit from the profile and CPU count.",
                        OptionImpact.MEDIUM, 0, Math.max(1, Runtime.getRuntime().availableProcessors())))
                .addOption(this.intOption(builder, "native.batchSize",
                        "Native Batch Size",
                        "Sections per native batch. Larger batches wake workers less often.",
                        OptionImpact.LOW, 1, 64));

        OptionGroupBuilder diagnostics = builder.createOptionGroup()
                .setName(Component.literal("Diagnostics & Memory"))
                .addOption(this.booleanOption(builder, "optimization.profiling",
                        "Profiling Counters",
                        "Collects frame, compile-time and FCR counters for /fcr stats and benchmark CSV files. Applies without a restart.",
                        OptionImpact.LOW, false, null))
                .addOption(this.booleanOption(builder, "optimization.memory.blockEntitySnapshot",
                        "Shared Block Entity Snapshot",
                        "Copies a chunk's block entity map once per region build instead of once per section. Applies without a restart.",
                        OptionImpact.LOW, false, null));

        OptionPageBuilder page = builder.createOptionPage()
                .setName(Component.literal("FCR"))
                .addOptionGroup(chunk)
                .addOptionGroup(worldgen)
                .addOptionGroup(facp)
                .addOptionGroup(engine)
                .addOptionGroup(diagnostics);

        mod.addPage(page);
    }

    private static Identifier optionId(String key) {
        return Identifier.fromNamespaceAndPath("fcr", key.toLowerCase(java.util.Locale.ROOT));
    }

    private BooleanOptionBuilder booleanOption(ConfigBuilder builder, String key, String name,
                                               String tooltip, OptionImpact impact) {
        return this.booleanOption(builder, key, name, tooltip, impact, true, null);
    }

    private BooleanOptionBuilder booleanOption(ConfigBuilder builder, String key, String name,
                                               String tooltip, OptionImpact impact, boolean requiresRestart,
                                               java.util.function.Consumer<Boolean> liveAction) {
        BooleanOptionBuilder option = builder.createBooleanOption(optionId(key))
                .setName(Component.literal(name))
                .setTooltip(Component.literal(tooltip))
                .setDefaultValue(FcrConfig.load(null).getBoolean(key, true))
                .setBinding(value -> {
                    FcrRuntime.config().setBoolean(key, value);
                    FcrRuntime.config().save();
                    FcrRuntime.refreshModules();
                    if (liveAction != null) {
                        liveAction.accept(value);
                    }
                }, () -> FcrRuntime.config().getBoolean(key, true))
                .setStorageHandler(SAVE)
                .setImpact(impact);
        if (requiresRestart) {
            option.setFlags(OptionFlag.REQUIRES_GAME_RESTART);
        }
        return option;
    }

    private EnumOptionBuilder<GenerationLoadingMode> loadingModeOption(ConfigBuilder builder) {
        return builder.createEnumOption(optionId("optimization.generation.loadingMode"), GenerationLoadingMode.class)
                .setName(Component.literal("Chunk Loading Mode"))
                .setTooltip(Component.literal("Classic (old) uses Minecraft's loading order. View-Ahead pre-generates chunks outside the game render distance where you look and move. Surrounded pre-generates uniformly outside the game render distance. Applies without a restart."))
                .setDefaultValue(GenerationLoadingMode.VIEW_AHEAD)
                .setBinding(value -> {
                    FcrRuntime.config().setLoadingMode(value);
                    FcrRuntime.config().save();
                    NativeEngine.setLoadingMode(value.code());
                }, () -> FcrRuntime.config().loadingMode())
                .setElementNameProvider(mode -> Component.literal(mode.displayName()))
                .setStorageHandler(SAVE)
                .setImpact(OptionImpact.MEDIUM);
    }

    private EnumOptionBuilder<PerformanceProfile> profileOption(ConfigBuilder builder) {
        return builder.createEnumOption(optionId("profile"), PerformanceProfile.class)
                .setName(Component.literal("Performance Profile"))
                .setTooltip(Component.literal("Balanced reserves render-thread headroom (25%, at least one core), Maximum Speed uses all allowed threads, Maximum Efficiency stays on the caller thread."))
                .setDefaultValue(PerformanceProfile.BALANCED)
                .setBinding(value -> {
                    FcrRuntime.config().setProfile(value);
                    FcrRuntime.config().save();
                    NativeEngine.setProfile(value.nativeCode());
                }, () -> FcrRuntime.config().profile())
                .setElementNameProvider(profile -> Component.literal(profile.displayName()))
                .setStorageHandler(SAVE)
                .setImpact(OptionImpact.MEDIUM);
    }

    private net.caffeinemc.mods.sodium.api.config.structure.IntegerOptionBuilder intOption(
            ConfigBuilder builder, String key, String name, String tooltip,
            OptionImpact impact, int min, int max) {
        return this.intOption(builder, key, name, tooltip, impact, min, max, true);
    }

    private net.caffeinemc.mods.sodium.api.config.structure.IntegerOptionBuilder intOption(
            ConfigBuilder builder, String key, String name, String tooltip,
            OptionImpact impact, int min, int max, boolean requiresRestart) {
        return this.intOption(builder, key, name, tooltip, impact, min, max, requiresRestart, null);
    }

    private net.caffeinemc.mods.sodium.api.config.structure.IntegerOptionBuilder intOption(
            ConfigBuilder builder, String key, String name, String tooltip,
            OptionImpact impact, int min, int max, boolean requiresRestart,
            java.util.function.Consumer<Integer> liveAction) {
        FcrConfig defaults = FcrConfig.load(null);
        var option = builder.createIntegerOption(optionId(key))
                .setName(Component.literal(name))
                .setTooltip(Component.literal(tooltip))
                .setRange(min, max, 1)
                .setValueFormatter(value -> Component.literal(
                        ("native.maxThreads".equals(key) || "optimization.generation.maxInFlight".equals(key)) && value == 0 ? "Auto" : Integer.toString(value)))
                .setDefaultValue(defaults.getInt(key, min))
                .setBinding(value -> {
                    FcrRuntime.config().setInt(key, FcrRuntime.config().clamp(value, min, max));
                    FcrRuntime.config().save();
                    if (liveAction != null) {
                        liveAction.accept(value);
                    }
                }, () -> FcrRuntime.config().clamp(FcrRuntime.config().getInt(key, min), min, max))
                .setStorageHandler(SAVE)
                .setImpact(impact);
        if (requiresRestart) {
            option.setFlags(OptionFlag.REQUIRES_GAME_RESTART);
        }
        return option;
    }
}
