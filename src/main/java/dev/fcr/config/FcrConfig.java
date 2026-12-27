package dev.fcr.config;

import dev.fcr.core.optimization.OptimizationModule;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * FCR configuration, stored as a flat properties file in {@code config/fcr.properties}.
 * Defaults are conservative and aimed at low-resource machines (integrated graphics, 4 cores, 8 GB RAM).
 * Unknown keys and invalid values never break startup; defaults are used instead.
 */
public final class FcrConfig {
    public static final String FILE_NAME = "fcr.properties";

    private static final Map<String, String> DEFAULTS = new LinkedHashMap<>();
    private static final List<String> COMMENTS = new ArrayList<>();

    static {
        add("optimization.scheduler.queue", "true", "Replace the linear chunk task scan with a binary heap queue.");
        add("optimization.scheduler.spinBackoff", "true", "Park briefly in the terrain upload retry loop instead of burning CPU.");
        add("optimization.visibility.frustumReuse", "true", "Reuse the offset cull frustum instead of allocating one per frame.");
        add("optimization.visibility.visgraphFast", "true", "Resolve section face visibility with a primitive bitmask flood fill.");
        add("optimization.chunk.meshFastLookup", "true", "Array-indexed per-layer mesh lookup instead of EnumMap lookups.");
        add("optimization.chunk.layerArrayCache", "true", "Cache the ChunkSectionLayer array instead of cloning it per section per frame.");
        add("optimization.memory.blockEntitySnapshot", "true", "Share one block entity map snapshot per chunk and frame.");
        add("optimization.profiling", "true", "Collect frame, GC and FCR counters for /fcr stats and benchmark CSV.");
        add("scheduler.recompileQuota", "2", "Max consecutive recompile tasks before an initial compile is forced (vanilla: 2).");
        add("scheduler.rekeyDistanceBlocks", "8.0", "Camera movement (blocks) that triggers a queue re-key. 0 re-keys every poll.");
        add("scheduler.spinParkMicros", "50", "Park duration in microseconds for upload retry backoff (capped at 2000).");
        add("memory.snapshotCacheSize", "16", "Max chunk snapshots kept per region-build epoch.");
        add("compatibility.respectOtherRenderers", "true", "Disable vanilla-pipeline modules when another mod owns terrain rendering.");
        add("compatibility.safeFallback", "true", "Disable a module after a runtime error and keep the vanilla path.");
        add("benchmark.mode", "false", "Auto-start a benchmark recording when a world is joined.");
        add("benchmark.durationSeconds", "30", "Length of an automatic benchmark recording.");
        add("benchmark.sampleFrames", "10", "Frames per CSV sample row.");
        add("debug.logModuleStates", "true", "Log the state of every FCR module at startup.");
    }

    private final Path path;
    private final Properties properties = new Properties();

    private FcrConfig(Path path) {
        this.path = path;
        for (Map.Entry<String, String> entry : DEFAULTS.entrySet()) {
            this.properties.setProperty(entry.getKey(), entry.getValue());
        }
    }

    private static void add(String key, String value, String comment) {
        DEFAULTS.put(key, value);
        COMMENTS.add(key + " = " + comment);
    }

    public static FcrConfig load(Path path) {
        FcrConfig config = new FcrConfig(path);
        if (path != null && Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                Properties loaded = new Properties();
                loaded.load(reader);
                for (String key : DEFAULTS.keySet()) {
                    String value = loaded.getProperty(key);
                    if (value != null) {
                        config.properties.setProperty(key, value.trim());
                    }
                }
            } catch (IOException | IllegalArgumentException e) {
                System.err.println("[FCR] Could not read " + path + ": " + e.getMessage() + ". Using defaults.");
            }
        }
        return config;
    }

    /** Writes all known keys with a short comment block. Never throws; logs on failure. */
    public void save() {
        if (this.path == null) {
            return;
        }
        try {
            if (this.path.getParent() != null) {
                Files.createDirectories(this.path.getParent());
            }
            try (Writer writer = Files.newBufferedWriter(this.path, StandardCharsets.UTF_8)) {
                writer.write("# FCR - Fast Chunk Renderer configuration\n");
                writer.write("# Boolean values are true/false. Restart the game after changing module switches.\n");
                for (String comment : COMMENTS) {
                    writer.write("# " + comment + "\n");
                }
                for (Map.Entry<String, String> entry : DEFAULTS.entrySet()) {
                    String key = entry.getKey();
                    writer.write(key + "=" + this.properties.getProperty(key, entry.getValue()) + "\n");
                }
            }
        } catch (IOException e) {
            System.err.println("[FCR] Could not write " + this.path + ": " + e.getMessage());
        }
    }

    public Path path() {
        return this.path;
    }

    public boolean moduleEnabled(OptimizationModule module) {
        return this.getBoolean(module.configKey(), true);
    }

    public int recompileQuota() {
        return clamp(this.getInt("scheduler.recompileQuota", 2), 0, 16);
    }

    public double rekeyDistanceBlocks() {
        return clamp(this.getDouble("scheduler.rekeyDistanceBlocks", 8.0), 0.0, 128.0);
    }

    public int spinParkMicros() {
        return clamp(this.getInt("scheduler.spinParkMicros", 50), 1, 2000);
    }

    public int snapshotCacheSize() {
        return clamp(this.getInt("memory.snapshotCacheSize", 16), 1, 256);
    }

    public boolean respectOtherRenderers() {
        return this.getBoolean("compatibility.respectOtherRenderers", true);
    }

    public boolean safeFallback() {
        return this.getBoolean("compatibility.safeFallback", true);
    }

    public boolean benchmarkMode() {
        return this.getBoolean("benchmark.mode", false);
    }

    public int benchmarkDurationSeconds() {
        return clamp(this.getInt("benchmark.durationSeconds", 30), 1, 3600);
    }

    public int benchmarkSampleFrames() {
        return clamp(this.getInt("benchmark.sampleFrames", 10), 1, 600);
    }

    public boolean debugLogModuleStates() {
        return this.getBoolean("debug.logModuleStates", true);
    }

    public String getRaw(String key) {
        return this.properties.getProperty(key);
    }

    public boolean getBoolean(String key, boolean fallback) {
        String raw = this.properties.getProperty(key);
        if (raw == null) {
            return fallback;
        }
        if ("true".equalsIgnoreCase(raw)) {
            return true;
        }
        if ("false".equalsIgnoreCase(raw)) {
            return false;
        }
        return fallback;
    }

    public int getInt(String key, int fallback) {
        try {
            return Integer.parseInt(this.properties.getProperty(key, Integer.toString(fallback)).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public double getDouble(String key, double fallback) {
        try {
            double value = Double.parseDouble(this.properties.getProperty(key, Double.toString(fallback)).trim());
            return Double.isFinite(value) ? value : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
