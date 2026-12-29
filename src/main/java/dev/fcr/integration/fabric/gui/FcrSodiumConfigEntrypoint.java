package dev.fcr.integration.fabric.gui;

import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.config.FcrConfig;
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

/**
 * Sodium 0.9.4 {@code sodium:config_api_user} entrypoint. Adds an FCR page inside Sodium's
 * options screen, so it uses Sodium's own layout, widgets, colors, search and reset buttons.
 */
public final class FcrSodiumConfigEntrypoint implements ConfigEntryPoint {
    private static final Identifier ICON = Identifier.fromNamespaceAndPath("fcr", "textures/gui/config-icon.png");
    // Resolve the config on each save: a method reference captured here could bind the
    // pre-bootstrap fallback config if this class loads before FcrRuntime.bootstrap().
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

        OptionGroupBuilder facp = builder.createOptionGroup()
                .setName(Component.literal("Chunk Generation (FACP)"))
                .addOption(this.booleanOption(builder, "optimization.facp.enabled",
                        "FACP Generation Scheduling",
                        "Adaptive Rust-backed in-flight chunk-generation cap for singleplayer/integrated worlds. Vanilla generation algorithms and results are unchanged. Automatically stands down when C2ME is installed.",
                        OptionImpact.MEDIUM));

        OptionGroupBuilder engine = builder.createOptionGroup()
                .setName(Component.literal("Native Engine"))
                .addOption(this.booleanOption(builder, "native.enabled",
                        "Use Rust Native Engine",
                        "Use the Rust library for visibility batches when it loads. Disable to force the Java fallback.",
                        OptionImpact.HIGH))
                .addOption(this.profileOption(builder))
                .addOption(this.intOption(builder, "native.maxThreads",
                        "Native Worker Limit",
                        "Maximum Rust worker threads. 0 derives the limit from the profile and CPU count.",
                        OptionImpact.MEDIUM, 0, 64))
                .addOption(this.intOption(builder, "native.batchSize",
                        "Native Batch Size",
                        "Sections per native batch. Larger batches wake workers less often.",
                        OptionImpact.LOW, 1, 64));

        OptionPageBuilder page = builder.createOptionPage()
                .setName(Component.literal("FCR"))
                .addOptionGroup(chunk)
                .addOptionGroup(facp)
                .addOptionGroup(engine);

        mod.addPage(page);
    }

    private static Identifier optionId(String key) {
        return Identifier.fromNamespaceAndPath("fcr", key.toLowerCase(java.util.Locale.ROOT));
    }

    private BooleanOptionBuilder booleanOption(ConfigBuilder builder, String key, String name,
                                               String tooltip, OptionImpact impact) {
        return builder.createBooleanOption(optionId(key))
                .setName(Component.literal(name))
                .setTooltip(Component.literal(tooltip))
                .setDefaultValue(FcrConfig.load(null).getBoolean(key, true))
                .setBinding(value -> {
                    FcrRuntime.config().setBoolean(key, value);
                    FcrRuntime.config().save();
                }, () -> FcrRuntime.config().getBoolean(key, true))
                .setStorageHandler(SAVE)
                .setImpact(impact)
                .setFlags(OptionFlag.REQUIRES_GAME_RESTART);
    }

    private EnumOptionBuilder<PerformanceProfile> profileOption(ConfigBuilder builder) {
        return builder.createEnumOption(optionId("profile"), PerformanceProfile.class)
                .setName(Component.literal("Performance Profile"))
                .setTooltip(Component.literal("Balanced reserves render-thread headroom (25%, at least one core), Maximum Speed uses all allowed threads, Maximum Efficiency stays on the caller thread."))
                .setDefaultValue(PerformanceProfile.BALANCED)
                .setBinding(value -> {
                    FcrRuntime.config().setProfile(value);
                    FcrRuntime.config().save();
                }, () -> FcrRuntime.config().profile())
                .setElementNameProvider(profile -> Component.literal(profile.displayName()))
                .setStorageHandler(SAVE)
                .setImpact(OptionImpact.MEDIUM)
                .setFlags(OptionFlag.REQUIRES_GAME_RESTART);
    }

    private net.caffeinemc.mods.sodium.api.config.structure.IntegerOptionBuilder intOption(
            ConfigBuilder builder, String key, String name, String tooltip,
            OptionImpact impact, int min, int max) {
        FcrConfig defaults = FcrConfig.load(null);
        return builder.createIntegerOption(optionId(key))
                .setName(Component.literal(name))
                .setTooltip(Component.literal(tooltip))
                .setRange(min, max, 1)
                .setValueFormatter(value -> Component.literal(
                        "native.maxThreads".equals(key) && value == 0 ? "Auto" : Integer.toString(value)))
                .setDefaultValue(defaults.getInt(key, min))
                .setBinding(value -> {
                    FcrRuntime.config().setInt(key, FcrRuntime.config().clamp(value, min, max));
                    FcrRuntime.config().save();
                }, () -> FcrRuntime.config().clamp(FcrRuntime.config().getInt(key, min), min, max))
                .setStorageHandler(SAVE)
                .setImpact(impact)
                .setFlags(OptionFlag.REQUIRES_GAME_RESTART);
    }
}
