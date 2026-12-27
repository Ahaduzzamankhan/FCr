package dev.fcr.integration.fabric;

import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.ownership.PrimaryTakeover;
import dev.fcr.compatibility.ownership.RendererOverrideJar;
import dev.fcr.compatibility.ownership.RendererOwnership;
import dev.fcr.compatibility.ownership.TakeoverReport;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Fabric side of renderer ownership. The only rendering takeover FCr performs is the
 * Sodium-family takeover: a tiny generated companion mod ({@link RendererOverrideJar#fileName()})
 * in the game's {@code mods} folder uses Sodium's official {@code sodium:options} inter-mod key
 * (and Embeddium's {@code embeddium:options}) to disable only the overlapping terrain-renderer
 * mixin groups. The companion mod takes effect on the next launch, so ownership never switches
 * without a restart.
 *
 * <p>The companion file name and mod id carry a short hash of its options. A new option set
 * writes a new file instead of replacing a file that Windows may still hold open, and old
 * companion files are deleted (or marked for delete on exit when locked).</p>
 *
 * <p>Other renderers (VulkanMod, Canvas, BOCC, OptiFabrick, OptiFine) have no safe runtime
 * takeover API. FCr reports them as unsupported and automatically keeps them in control. Iris
 * requires Sodium's terrain renderer, so FCr keeps Sodium in control when Iris is loaded to
 * preserve shader functionality.</p>
 */
public final class FabricRendererTakeover implements PrimaryTakeover {
    public static final FabricRendererTakeover INSTANCE = new FabricRendererTakeover();
    private static final Object LOCK = new Object();
    private static final Set<String> SODIUM_FAMILY = Set.of("sodium", "embeddium", "sodium-fabric");

    private FabricRendererTakeover() {
    }

    @Override
    public List<TakeoverReport> prepare(boolean requestedPrimary, RendererCapabilities detected, Path configDir,
                                        Consumer<String> logger) {
        synchronized (LOCK) {
            List<TakeoverReport> reports = new ArrayList<>();
            if (detected == null) {
                return reports;
            }
            Set<String> required = RendererOwnership.requiredForeignOwners(detected);
            boolean anyCompanionLoaded = companionLoaded();
            boolean currentCompanionLoaded = safeModLoaded(RendererOverrideJar.modId());
            String overridePath = modsDir().resolve(RendererOverrideJar.fileName()).toAbsolutePath().toString();

            if (!requestedPrimary) {
                boolean removed = deleteOverrideJars();
                if (anyCompanionLoaded || removed) {
                    // A previous session's takeover file was present. It is removed now, but the
                    // already-loaded mixins stay disabled until the next restart.
                    reports.add(new TakeoverReport(RendererOverrideJar.MOD_ID,
                            TakeoverReport.Outcome.PENDING_RESTART,
                            "removed stale takeover override " + overridePath + "; restart Minecraft to restore the previous renderer"));
                }
                return reports;
            }

            boolean iris = detected.hasMod("iris");
            boolean allSodiumFamily = !required.isEmpty() && required.stream().allMatch(SODIUM_FAMILY::contains);
            boolean eligible = allSodiumFamily && !iris;

            if (eligible) {
                try {
                    boolean changed = writeOverrideJar();
                    TakeoverReport.Outcome outcome;
                    String detail;
                    if (currentCompanionLoaded) {
                        if (verifySodiumBypassed()) {
                            outcome = TakeoverReport.Outcome.APPLIED;
                            detail = "companion override " + RendererOverrideJar.fileName()
                                    + " loaded; overlapping Sodium-family terrain mixins are bypassed";
                        } else {
                            outcome = TakeoverReport.Outcome.FAILED;
                            detail = "override mod is loaded but Sodium terrain hooks are still applied; restart after checking "
                                    + overridePath;
                        }
                    } else if (anyCompanionLoaded) {
                        outcome = TakeoverReport.Outcome.PENDING_RESTART;
                        detail = "wrote updated takeover override " + overridePath
                                + "; restart Minecraft to activate it";
                    } else {
                        outcome = TakeoverReport.Outcome.PENDING_RESTART;
                        detail = "wrote " + overridePath + (changed ? "" : " (unchanged)")
                                + "; restart Minecraft to apply the takeover";
                    }
                    for (String owner : required) {
                        reports.add(new TakeoverReport(owner, outcome, detail));
                    }
                } catch (Throwable error) {
                    for (String owner : required) {
                        reports.add(new TakeoverReport(owner, TakeoverReport.Outcome.FAILED,
                                "could not write takeover override " + overridePath + ": " + error));
                    }
                }
                return reports;
            }

            for (String owner : required) {
                if (!SODIUM_FAMILY.contains(owner)) {
                    reports.add(new TakeoverReport(owner, TakeoverReport.Outcome.UNSUPPORTED,
                            "no safe runtime takeover API for '" + owner + "'; FCr keeps it as renderer"));
                } else if (iris) {
                    reports.add(new TakeoverReport(owner, TakeoverReport.Outcome.UNSUPPORTED,
                            "Iris needs the Sodium terrain renderer; shader functionality is preserved by leaving '"
                                    + owner + "' in control"));
                } else {
                    reports.add(new TakeoverReport(owner, TakeoverReport.Outcome.UNSUPPORTED,
                            "cannot take over '" + owner + "' while other renderer owners are present: " + required));
                }
            }
            return reports;
        }
    }

    /**
     * GUI/config-change helper. Writes or removes the companion override file for the next
     * restart. Ownership itself never changes in the running session.
     */
    public static String applyConfigChange(boolean enabled, RendererCapabilities detected) {
        synchronized (LOCK) {
            if (!enabled) {
                boolean removed = deleteOverrideJars();
                String message = "Use FCr as Primary Renderer: OFF"
                        + (removed ? " - takeover file removed" : "") + ". Restart Minecraft to apply.";
                FcrRuntime.markRestartRequired(message);
                return message;
            }
            Set<String> required = RendererOwnership.requiredForeignOwners(detected);
            boolean iris = detected != null && detected.hasMod("iris");
            boolean allSodiumFamily = !required.isEmpty() && required.stream().allMatch(SODIUM_FAMILY::contains);
            if (required.isEmpty()) {
                String message = "Use FCr as Primary Renderer: ON. Restart Minecraft to apply.";
                FcrRuntime.markRestartRequired(message);
                return message;
            }
            if (allSodiumFamily && !iris) {
                try {
                    writeOverrideJar();
                    String message = "Use FCr as Primary Renderer: ON. Restart Minecraft to apply (Sodium-family overlap will be bypassed).";
                    FcrRuntime.markRestartRequired(message);
                    return message;
                } catch (Throwable error) {
                    String message = "Use FCr as Primary Renderer: ON, but the takeover file could not be written: " + error;
                    FcrRuntime.markRestartRequired(message);
                    return message;
                }
            }
            String blocker = iris ? "Iris is loaded" : "no safe takeover for " + required;
            String message = "Use FCr as Primary Renderer: ON. On restart FCr will fall back to the current renderer (" + blocker + ").";
            FcrRuntime.markRestartRequired(message);
            return message;
        }
    }

    private static boolean writeOverrideJar() throws Exception {
        byte[] bytes = RendererOverrideJar.buildJarBytes();
        Path dir = modsDir();
        Files.createDirectories(dir);
        Path target = dir.resolve(RendererOverrideJar.fileName());
        if (Files.isRegularFile(target) && Arrays.equals(Files.readAllBytes(target), bytes)) {
            removeStaleCompanionFiles(dir, target);
            return false;
        }
        Path temporary = dir.resolve(RendererOverrideJar.fileName() + ".tmp");
        Files.write(temporary, bytes);
        try {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.FileSystemException locked) {
            // Windows may refuse to replace an existing target; copy over it and remove the temp file.
            try {
                Files.copy(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                try {
                    Files.deleteIfExists(temporary);
                } catch (Throwable ignored) {
                    temporary.toFile().deleteOnExit();
                }
            }
        }
        removeStaleCompanionFiles(dir, target);
        return true;
    }

    private static void removeStaleCompanionFiles(Path dir, Path keep) {
        for (Path file : companionFiles(dir)) {
            Path absolute = file.toAbsolutePath().normalize();
            if (absolute.equals(keep.toAbsolutePath().normalize())) {
                continue;
            }
            try {
                Files.deleteIfExists(file);
            } catch (Throwable ignored) {
                try {
                    file.toFile().deleteOnExit();
                } catch (Throwable alsoIgnored) {
                    // a locked stale file with a different mod id is harmless
                }
            }
        }
    }

    private static boolean deleteOverrideJars() {
        boolean removed = false;
        Path dir = modsDir();
        for (Path file : companionFiles(dir)) {
            removed = true;
            try {
                Files.deleteIfExists(file);
            } catch (Throwable ignored) {
                try {
                    file.toFile().deleteOnExit();
                } catch (Throwable alsoIgnored) {
                    // reported as pending restart through the loaded companion check
                }
            }
        }
        return removed;
    }

    private static List<Path> companionFiles(Path dir) {
        List<Path> found = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return found;
        }
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(Files::isRegularFile).forEach(path -> {
                String name = path.getFileName().toString();
                if (name.startsWith(RendererOverrideJar.MOD_ID) && (name.endsWith(".jar") || name.endsWith(".tmp"))) {
                    found.add(path);
                }
            });
        } catch (Throwable ignored) {
            // unreadable mods folder: caller reports the write/delete outcome
        }
        return found;
    }

    private static Path modsDir() {
        return FabricLoader.getInstance().getGameDir().resolve("mods");
    }

    private static boolean companionLoaded() {
        try {
            for (ModContainer container : FabricLoader.getInstance().getAllMods()) {
                if (container.getMetadata().getId().startsWith(RendererOverrideJar.MOD_ID)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ignored) {
            return safeModLoaded(RendererOverrideJar.modId());
        }
    }

    private static boolean safeModLoaded(String modId) {
        try {
            return FabricLoader.getInstance().isModLoaded(modId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Checks whether Sodium's core terrain mixins are disabled in this session by asking
     * Sodium's own mixin config (the same object its mixin plugin uses) for the effective option
     * of the terrain renderer mixins. Only Sodium config classes are touched; no Minecraft class
     * is loaded early. If the Sodium version has different classes, the loaded companion mod is
     * the signal and the result stays true.
     */
    private static boolean verifySodiumBypassed() {
        try {
            Class<?> configClass = Class.forName("net.caffeinemc.mods.sodium.client.data.config.MixinConfig");
            java.lang.reflect.Method load = configClass.getMethod("load", java.io.File.class);
            java.io.File props = FabricLoader.getInstance().getGameDir().resolve("config")
                    .resolve("sodium-mixins.properties").toFile();
            Object config = load.invoke(null, props);
            java.lang.reflect.Method effective = configClass.getMethod("getEffectiveOptionForMixin", String.class);
            for (String mixin : new String[]{"core.render.world.LevelRendererMixin", "core.render.TextureAtlasMixin"}) {
                Object option = effective.invoke(config, mixin);
                if (option != null) {
                    java.lang.reflect.Method isEnabled = option.getClass().getMethod("isEnabled");
                    if (Boolean.TRUE.equals(isEnabled.invoke(option))) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Throwable ignored) {
            // Sodium is not present or its version has different classes: the override file is
            // the only signal, and the companion mod is verified as loaded by the caller.
            return true;
        }
    }
}
