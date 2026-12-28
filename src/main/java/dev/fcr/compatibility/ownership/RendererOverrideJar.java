package dev.fcr.compatibility.ownership;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds the small companion mod data used to ask Sodium-family renderers to stand down while
 * FCr is the primary renderer. Sodium reads the documented {@code sodium:options} inter-mod key
 * from every loaded mod's {@code fabric.mod.json}; Embeddium reads the same mechanism under
 * {@code embeddium:options}. Only the overlapping groups are disabled:
 * <ul>
 *     <li>{@code mixin.core} - the Sodium terrain renderer hooks into LevelRenderer/LevelExtractor,</li>
 *     <li>{@code mixin.features.render.world} - sky and cloud hooks that depend on those core hooks,</li>
 *     <li>{@code mixin.features.render.entity} - entity culling that reads the disabled terrain renderer,</li>
 *     <li>{@code mixin.features.render.immediate}, {@code mixin.features.render.particle} and
 *     {@code mixin.features.render.gui} - vertex-writer optimizations that cast to interfaces
 *     injected by the disabled core mixins.</li>
 * </ul>
 * Non-conflicting Sodium features (options GUI, debug hooks, texture animations, workarounds) stay enabled.
 *
 * <p>The file name and mod id include a short hash of the options
 * ({@code fcr-primary-renderer-<hash>.jar}). A changed option set therefore writes a new file
 * instead of replacing a file that Windows may still hold open from the running session. Stale
 * companion files are removed by {@code FabricRendererTakeover} (or marked for delete on exit).</p>
 * Pure Java so the generated metadata can be unit tested without the game.
 */
public final class RendererOverrideJar {
    public static final String MOD_ID = "fcr-primary-renderer";
    public static final String VERSION = "1.0.0";

    /** Mixin groups that overlap FCr-owned rendering capabilities. */
    public static final Map<String, Boolean> OPTIONS;

    static {
        Map<String, Boolean> options = new LinkedHashMap<>();
        // Required: Sodium 0.9.4 has no granular mixin.core.render.world rule; mixin.core is the
        // smallest switch that disables LevelRendererMixin / LevelExtractorMixin / ViewAreaMixin.
        options.put("mixin.core", false);
        // Dependent on mixin.core terrain/world hooks and immediate vertex-writer interfaces:
        options.put("mixin.features.render.world", false);
        options.put("mixin.features.render.entity", false);
        options.put("mixin.features.render.immediate", false);
        options.put("mixin.features.render.particle", false);
        // Sodium's Video Settings screen breaks when mixin.core (core.gui.* accessors) is disabled,
        // so disable the OptionsScreen hook too and let Minecraft's working vanilla screen open.
        options.put("mixin.features.gui.hooks.settings", false);
        // Unconflicted Sodium features left ENABLED:
        // - mixin.features.gui.hooks.debug / console (F3 info, console hooks)
        // - mixin.features.render.gui (GUI font/outline rendering)
        // - mixin.features.render.model (item model generator)
        // - mixin.features.textures.animations / scan (animated texture tracking)
        // - mixin.features.world.biome (biome lookup optimization)
        // - mixin.workarounds.* (GL context, event loop, minimized window workarounds)
        OPTIONS = Collections.unmodifiableMap(options);
    }

    private static final String KEY = buildKey();

    private RendererOverrideJar() {
    }

    private static String optionsJson() {
        StringBuilder options = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, Boolean> entry : OPTIONS.entrySet()) {
            if (!first) {
                options.append(',');
            }
            options.append('"').append(entry.getKey()).append("\":").append(entry.getValue());
            first = false;
        }
        return options.toString();
    }

    private static String buildKey() {
        String source = VERSION + "|" + optionsJson();
        CRC32 crc = new CRC32();
        crc.update(source.getBytes(StandardCharsets.UTF_8));
        return String.format("%08x", crc.getValue());
    }

    /** Short content hash for the current option set. */
    public static String contentKey() {
        return KEY;
    }

    /** Mod id of the current companion jar: {@code fcr-primary-renderer-<hash>}. */
    public static String modId() {
        return MOD_ID + "-" + KEY;
    }

    /** File name of the current companion jar in the {@code mods} folder. */
    public static String fileName() {
        return modId() + ".jar";
    }

    public static String fabricModJson() {
        StringBuilder options = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, Boolean> entry : OPTIONS.entrySet()) {
            if (!first) {
                options.append(',');
            }
            options.append('"').append(entry.getKey()).append("\":").append(entry.getValue());
            first = false;
        }
        return "{\n"
                + "  \"schemaVersion\": 1,\n"
                + "  \"id\": \"" + modId() + "\",\n"
                + "  \"version\": \"" + VERSION + "\",\n"
                + "  \"name\": \"FCR Primary Renderer Override\",\n"
                + "  \"description\": \"Generated by FCR. Disables only the overlapping Sodium-family terrain renderer mixins while FCR is the primary renderer.\",\n"
                + "  \"authors\": [\"FCR\"],\n"
                + "  \"environment\": \"client\",\n"
                + "  \"license\": \"MIT\",\n"
                + "  \"custom\": {\n"
                + "    \"sodium:options\": {" + options + "},\n"
                + "    \"embeddium:options\": {" + options + "}\n"
                + "  }\n"
                + "}\n";
    }

    public static byte[] buildJarBytes() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024);
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                ZipEntry modJson = new ZipEntry("fabric.mod.json");
                modJson.setTime(0L);
                zip.putNextEntry(modJson);
                zip.write(fabricModJson().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
                ZipEntry manifest = new ZipEntry("META-INF/MANIFEST.MF");
                manifest.setTime(0L);
                zip.putNextEntry(manifest);
                zip.write(("Manifest-Version: 1.0\nImplementation-Title: FCR Primary Renderer Override\n"
                        + "Implementation-Version: " + VERSION + "\n").getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            return bytes.toByteArray();
        } catch (IOException error) {
            throw new IllegalStateException("Could not build renderer override JAR", error);
        }
    }
}
