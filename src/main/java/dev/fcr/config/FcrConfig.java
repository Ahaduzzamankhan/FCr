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

public final class FcrConfig {
    public static final String FILE_NAME = "fcr.properties";

    private static final Map<String, String> DEFAULTS = new LinkedHashMap<>();
    private static final List<String> COMMENTS = new ArrayList<>();

    static {
        add("optimization.scheduler.queue", "true", "Replace the linear chunk task scan with a binary heap queue.");
        add("optimization.sodium.directionalVisGraph", "true", "Offload Sodium DirectionalVisGraph occlusion BFS to the Rust batch kernel.");
        add("optimization.sodium.workerPacing", "true", "Apply FCR's adaptive chunk-builder worker cap and rebuild pacing beside Sodium.");
        add("optimization.sodium.redstoneCoalescing", "true", "Coalesce rapid repeated dirty-section rebuild marks from redstone bursts.");
        add("optimization.sodium.translucentSorting", "true", "Use the Rust contiguous translucent quad-index sort for large batches beside Sodium.");
        add("optimization.facp.enabled", "true", "FACP: Rust generation-dispatch scheduling and adaptive in-flight caps for the integrated server. Stands down automatically when C2ME is installed.");
        add("optimization.worldgen.terrain", "true", "Native Rust terrain generation on all supported versions. Applies without a restart; vanilla generation runs when disabled or a plan is unsupported.");
        add("worldgen.csp.enabled", "false", "Interval-bounds density pruning (CSP) for native terrain generation. Experimental and currently slower than the default path on the overworld router; enable to experiment. Applies without a restart.");
        add("worldgen.cellSize", "4", "Density sampling cell size for native terrain generation. 4 uses 4x4x4 cells; 8 uses 4 horizontal and 8 vertical cells (8 horizontal and 4 vertical in the End), matching vanilla's cell layout for faster generation with accurate terrain. Applies without a restart.");
        add("worldgen.customDatapack.enabled", "false", "Experimental full native support for custom datapack worldgen, including domain-warp density nodes. Off by default; unsupported custom nodes still fall back to vanilla. Applies without a restart.");
        add("optimization.generation.viewAhead", "true", "Legacy view-ahead switch (superseded by optimization.generation.loadingMode).");
        add("optimization.generation.loadingMode", "viewAhead", "Chunk loading order: classic (old), viewAhead (directional pre-generation outside the game render distance) or surrounded (uniform pre-generation outside the game render distance). Applies without a restart.");
        add("optimization.generation.viewAheadDistance", "6", "Extra chunks outside the game render distance used by view-ahead loading (0..16).");
        add("optimization.generation.viewAheadBudget", "8", "Max chunks view-ahead loading starts per scan (every 0.5s).");
        add("optimization.generation.maxInFlight", "0", "Override the FACP in-flight generation cap (0 = auto from profile/cores). Applies on world load.");
        add("optimization.generation.aquifers", "true", "Aquifer fluids in native terrain generation. Disabling uses plain sea/lava levels instead. Applies to newly generated chunks without a restart.");
        add("optimization.generation.isolation", "true", "Isolated generation: caps in-flight chunk generation when frame time rises so mob AI, ticking and gameplay stay smooth. Chunk loading slows down instead of the game lagging. Applies without a restart.");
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
        add("profile", "balanced", "Performance profile: balanced, maxSpeed or maxEfficiency.");
        add("native.enabled", "true", "Use the Rust native engine for chunk visibility work when the library loads.");
        add("native.maxThreads", "0", "Max native worker threads (0 = derive from profile and CPU count, capped at this PC's logical thread count).");
        add("native.batchSize", "16", "Sections per native batch call. Larger batches wake workers less often.");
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

    public synchronized void save() {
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

    public PerformanceProfile profile() {
        return PerformanceProfile.fromString(this.getRaw("profile"));
    }

    public synchronized PerformanceProfile setProfile(PerformanceProfile profile) {
        PerformanceProfile chosen = profile == null ? PerformanceProfile.BALANCED : profile;
        this.properties.setProperty("profile", chosen.id());
        return chosen;
    }

    public GenerationLoadingMode loadingMode() {
        return GenerationLoadingMode.fromId(this.getRaw("optimization.generation.loadingMode"));
    }

    public synchronized GenerationLoadingMode setLoadingMode(GenerationLoadingMode mode) {
        GenerationLoadingMode chosen = mode == null ? GenerationLoadingMode.VIEW_AHEAD : mode;
        this.properties.setProperty("optimization.generation.loadingMode", chosen.id());
        return chosen;
    }

    public boolean nativeEnabled() {
        return this.getBoolean("native.enabled", true);
    }

    public boolean customDatapackWorldgenEnabled() {
        return this.getBoolean("worldgen.customDatapack.enabled", false);
    }

    public int nativeMaxThreads() {
        int pcThreads = Math.max(1, Runtime.getRuntime().availableProcessors());
        return clamp(this.getInt("native.maxThreads", 0), 0, pcThreads);
    }

    public int nativeBatchSize() {
        return clamp(this.getInt("native.batchSize", 16), 1, 64);
    }

    public int effectiveNativeThreads(int availableProcessors) {
        int cores = Math.max(1, availableProcessors);
        int budget = switch (this.profile()) {
            case MAX_EFFICIENCY -> 1;
            case MAX_SPEED -> cores;
            case BALANCED -> Math.max(1, cores - Math.max(1, cores / 4));
        };
        int explicit = clamp(this.getInt("native.maxThreads", 0), 0, cores);
        if (explicit > 0) {
            budget = Math.min(budget, explicit);
        }
        return clamp(budget, 1, cores);
    }

    public int effectiveNativeBatchSize() {
        int base = this.nativeBatchSize();
        long heapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        if (heapMb > 0 && heapMb < 768) {
            base = Math.min(base, 8);
        }
        return this.profile() == PerformanceProfile.MAX_EFFICIENCY ? Math.min(base, 8) : base;
    }

    public int effectiveSnapshotCacheSize() {
        int configured = this.snapshotCacheSize();
        long heapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        if (heapMb > 0 && heapMb < 512) {
            return Math.min(configured, 8);
        }
        if (heapMb > 0 && heapMb < 1024) {
            return Math.min(configured, 12);
        }
        return configured;
    }

    public int effectiveSpinParkMicros() {
        int base = this.spinParkMicros();
        return this.profile() == PerformanceProfile.MAX_EFFICIENCY ? Math.min(2000, base * 2) : base;
    }

    public synchronized void set(String key, String value) {
        if (key == null || value == null || !DEFAULTS.containsKey(key)) {
            return;
        }
        this.properties.setProperty(key, value.trim());
    }

    public synchronized void setBoolean(String key, boolean value) {
        this.set(key, Boolean.toString(value));
    }

    public synchronized void setInt(String key, int value) {
        this.set(key, Integer.toString(value));
    }

    public synchronized void setDouble(String key, double value) {
        this.set(key, Double.toString(value));
    }

    public static java.util.Set<String> knownKeys() {
        return java.util.Collections.unmodifiableSet(DEFAULTS.keySet());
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

    public synchronized String getRaw(String key) {
        return this.properties.getProperty(key);
    }

    public synchronized boolean getBoolean(String key, boolean fallback) {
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

    public synchronized int getInt(String key, int fallback) {
        try {
            return Integer.parseInt(this.properties.getProperty(key, Integer.toString(fallback)).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public synchronized double getDouble(String key, double fallback) {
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
