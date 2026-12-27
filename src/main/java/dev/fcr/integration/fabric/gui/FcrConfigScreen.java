package dev.fcr.integration.fabric.gui;

import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.fallback.ModuleRegistry;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.compatibility.ownership.OwnershipDecision;
import dev.fcr.compatibility.renderers.RendererCapability;
import dev.fcr.config.FcrConfig;
import dev.fcr.config.PerformanceProfile;
import dev.fcr.core.optimization.ModuleState;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.profiling.Counters;
import dev.fcr.core.profiling.CpuSampler;
import dev.fcr.core.profiling.FrameStats;
import dev.fcr.core.profiling.GcStats;
import dev.fcr.integration.fabric.FcrBridge;
import dev.fcr.integration.fabric.FcrRendererControl;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * FCR configuration screen, built only with vanilla Minecraft widgets and the native Screen API.
 * Seven pages: Overview, Performance, Chunk Engine, Native Engine, Compatibility, Benchmark and
 * Advanced. The screen only edits FCR's own config and reads FCR state; the engine runs without it.
 * Escape or Done returns to the previous screen.
 */
public final class FcrConfigScreen extends Screen {
    private static final int MAX_WIDTH = 320;
    private static final int ROW = 24;

    private enum Page {
        OVERVIEW("Overview"),
        PERFORMANCE("Performance"),
        CHUNK_ENGINE("Chunk Engine"),
        NATIVE_ENGINE("Native Engine"),
        COMPATIBILITY("Compatibility"),
        BENCHMARK("Benchmark"),
        ADVANCED("Advanced");

        final String title;

        Page(String title) {
            this.title = title;
        }
    }

    private final @Nullable Screen parent;
    private Page page = Page.OVERVIEW;
    private String statusLine = "";

    public FcrConfigScreen(@Nullable Screen parent) {
        super(Component.literal("FCR Settings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        this.rebuild();
    }

    private void rebuild() {
        this.clearWidgets();
        int w = Math.min(MAX_WIDTH, Math.max(200, this.width - 24));
        int x = (this.width - w) / 2;
        int y = 50;
        switch (this.page) {
            case OVERVIEW -> this.buildOverview(x, y, w);
            case PERFORMANCE -> this.buildPerformance(x, y, w);
            case CHUNK_ENGINE -> this.buildChunkEngine(x, y, w);
            case NATIVE_ENGINE -> this.buildNativeEngine(x, y, w);
            case COMPATIBILITY -> this.buildCompatibility(x, y, w);
            case BENCHMARK -> this.buildBenchmark(x, y, w);
            case ADVANCED -> this.buildAdvanced(x, y, w);
        }
        this.buildNavigation(this.width / 2, this.height - 28);
    }

    private void buildNavigation(int centerX, int navY) {
        Button back = Button.builder(Component.literal("< Back"), button -> {
            if (this.page.ordinal() > 0) {
                this.page = Page.values()[this.page.ordinal() - 1];
                this.rebuild();
            }
        }).bounds(centerX - 154, navY, 100, 20).build();
        back.active = this.page.ordinal() > 0;
        this.addRenderableWidget(back);
        this.addRenderableWidget(Button.builder(Component.literal("Done"), button -> this.onClose())
                .bounds(centerX - 50, navY, 100, 20).build());
        Button next = Button.builder(Component.literal("Next >"), button -> {
            if (this.page.ordinal() < Page.values().length - 1) {
                this.page = Page.values()[this.page.ordinal() + 1];
                this.rebuild();
            }
        }).bounds(centerX + 54, navY, 100, 20).build();
        next.active = this.page.ordinal() < Page.values().length - 1;
        this.addRenderableWidget(next);
    }

    // ---------------------------------------------------------------- pages

    private void buildOverview(int x, int y, int w) {
        FrameStats stats = FcrRuntime.frameStats();
        GcStats.Snapshot gc = FcrRuntime.gcStats().snapshot();
        Counters counters = FcrRuntime.counters();
        CpuSampler cpu = FcrRuntime.cpuSampler();
        ModuleRegistry registry = FcrRuntime.registry();
        int activeModules = 0;
        int totalModules = OptimizationModule.values().length;
        if (registry != null) {
            for (OptimizationModule module : OptimizationModule.values()) {
                if (registry.active(module)) {
                    activeModules++;
                }
            }
        }
        String engine = NativeEngine.loaded()
                ? "Engine: native Rust loaded (workers " + NativeEngine.activeWorkers() + "/" + NativeEngine.maxWorkers() + ")"
                : "Engine: Java fallback (" + NativeEngine.detail() + ")";
        String cpuLine = cpu.available()
                ? String.format(Locale.ROOT, "CPU time used by process: %.1f s", cpu.processCpuNanos() / 1_000_000_000.0)
                : "CPU time: not exposed by this platform";
        String text = "Profile: " + FcrRuntime.config().profile().displayName() + "\n"
                + engine + "\n"
                + "Modules active: " + activeModules + " / " + totalModules + "\n"
                + String.format(Locale.ROOT, "FPS: %.1f avg, %.1f 1%% low, %.2f ms frame", stats.averageFps(), stats.lowOnePercentFps(), stats.averageFrameMs()) + "\n"
                + String.format(Locale.ROOT, "Heap: %.1f / %.1f MB, GC %d runs %d ms", gc.heapUsedBytes() / 1048576.0, gc.heapMaxBytes() / 1048576.0, gc.gcCount(), gc.gcTimeMs()) + "\n"
                + cpuLine + "\n"
                + String.format(Locale.ROOT, "Chunk queue: %d added, %d polled, %d dropped", counters.get(Counter.TASKS_ADDED), counters.get(Counter.TASKS_POLLED), counters.get(Counter.TASKS_CANCELLED_DROPPED)) + "\n"
                + String.format(Locale.ROOT, "Compiles: %d (%.2f ms avg)", counters.get(Counter.COMPILE_TASKS), counters.get(Counter.COMPILE_TASKS) > 0 ? counters.get(Counter.COMPILE_NANOS) / (double) counters.get(Counter.COMPILE_TASKS) / 1_000_000.0 : 0.0);
        y = this.info(x, y, w, text);
        this.addRenderableWidget(Button.builder(Component.literal("Refresh"), button -> this.rebuild())
                .bounds(x, y + 4, w, 20).tooltip(Tooltip.create(Component.literal("Read the latest FCR counters and engine state."))).build());
    }

    private void buildPerformance(int x, int y, int w) {
        FcrConfig config = FcrRuntime.config();
        y = this.info(x, y, w, "Profiles change CPU use, not results. The chunk order and visibility results stay the same.\n"
                + "Balanced: adaptive, half of the CPU threads for native batches.\n"
                + "Maximum Speed: all allowed native threads for chunk preparation.\n"
                + "Maximum Efficiency: native work stays on the calling thread.");
        CycleButton<PerformanceProfile> profile = CycleButton.builder(
                        (PerformanceProfile value) -> Component.literal(value.displayName()), config.profile())
                .withValues(PerformanceProfile.values())
                .create(x, y + 6, w, 20, Component.literal("Performance profile"), (button, value) -> {
                    config.setProfile(value);
                    config.save();
                    FcrBridge.reloadNative();
                    this.statusLine = "Profile set to " + value.displayName();
                    this.rebuild();
                });
        this.addRenderableWidget(profile);
        y += 34;
        y = this.info(x, y, w, config.profile().description() + "\n"
                + "Native worker budget for this PC: " + config.effectiveNativeThreads(Runtime.getRuntime().availableProcessors())
                + " (CPU threads available: " + Runtime.getRuntime().availableProcessors() + ")");
        this.addRenderableWidget(Button.builder(Component.literal("Apply profile now"), button -> {
            config.save();
            FcrBridge.reloadNative();
            this.statusLine = "Applied " + config.profile().displayName() + " - " + NativeEngine.describe();
            this.rebuild();
        }).bounds(x, y + 4, w, 20).tooltip(Tooltip.create(Component.literal("Saves the config and re-applies the native engine settings."))).build());
    }

    private void buildChunkEngine(int x, int y, int w) {
        FcrConfig config = FcrRuntime.config();
        y = this.info(x, y, w, "Module switches apply after a game restart. A module disabled by config or by another renderer keeps the vanilla code path.");
        for (OptimizationModule module : OptimizationModule.values()) {
            boolean enabled = config.moduleEnabled(module);
            Checkbox box = Checkbox.builder(Component.literal(module.displayName()), this.font)
                    .pos(x, y)
                    .selected(enabled)
                    .maxWidth(w)
                    .tooltip(Tooltip.create(Component.literal(module.description())))
                    .onValueChange((checkbox, selected) -> {
                        config.setBoolean(module.configKey(), selected);
                        config.save();
                        this.statusLine = module.displayName() + (selected ? " on" : " off") + " - restart the game to apply";
                    })
                    .build();
            this.addRenderableWidget(box);
            y += ROW;
        }
    }

    private void buildNativeEngine(int x, int y, int w) {
        FcrConfig config = FcrRuntime.config();
        String state = NativeEngine.loaded()
                ? "Status: LOADED\nDetail: " + NativeEngine.detail()
                + "\nWorkers active/max: " + NativeEngine.activeWorkers() + " / " + NativeEngine.maxWorkers()
                + "\nSections processed: " + NativeEngine.completedSections() + " in " + NativeEngine.completedBatches() + " calls"
                + "\nNative scratch memory: " + NativeEngine.nativeBytes() / 1024L + " KiB"
                + "\nJava fallback: ready (used automatically on any native failure)"
                : "Status: JAVA FALLBACK\nDetail: " + NativeEngine.detail()
                + "\nThe Java bitmask engine is active and gives the same results.";
        y = this.info(x, y, w, state) + 4;
        this.addRenderableWidget(Checkbox.builder(Component.literal("Use native Rust engine"), this.font)
                .pos(x, y).selected(config.nativeEnabled()).maxWidth(w)
                .tooltip(Tooltip.create(Component.literal("Runs section visibility work in the bundled native library. Falls back to Java on failure.")))
                .onValueChange((checkbox, selected) -> {
                    config.setBoolean("native.enabled", selected);
                    config.save();
                    this.statusLine = "Native engine " + (selected ? "on" : "off") + " - press Apply";
                }).build());
        y += ROW;
        int cores = Runtime.getRuntime().availableProcessors();
        this.intSlider(x, y, w, "Max native threads (0 = auto)", 0, Math.max(2, cores * 2), config.nativeMaxThreads(), value -> {
            config.setInt("native.maxThreads", value);
            config.save();
            this.statusLine = "Max native threads " + value + " - press Apply";
        });
        y += ROW;
        this.intSlider(x, y, w, "Native batch size", 1, 64, config.nativeBatchSize(), value -> {
            config.setInt("native.batchSize", value);
            config.save();
            this.statusLine = "Batch size " + value + " - press Apply";
        });
        y += ROW;
        this.addRenderableWidget(Button.builder(Component.literal("Apply native settings"), button -> {
            config.save();
            FcrBridge.reloadNative();
            this.statusLine = NativeEngine.describe();
            this.rebuild();
        }).bounds(x, y + 2, w, 20).tooltip(Tooltip.create(Component.literal("Re-applies worker count and profile without restarting the game."))).build());
    }

    private void buildCompatibility(int x, int y, int w) {
        FcrConfig config = FcrRuntime.config();
        RendererCapabilities caps = FcrRuntime.capabilities();
        OwnershipDecision ownership = FcrRuntime.ownership();
        ModuleRegistry registry = FcrRuntime.registry();

        CycleButton<Boolean> primaryToggle = CycleButton.builder(
                        (Boolean value) -> Component.literal("Use FCr as Primary Renderer: " + (value ? "ON" : "OFF")), config.primaryRenderer())
                .withValues(Boolean.FALSE, Boolean.TRUE)
                .create(x, y, w, 20, Component.literal("Use FCr as Primary Renderer"), (button, value) -> {
                    this.statusLine = FcrRendererControl.setPrimaryRenderer(value);
                    this.rebuild();
                });
        this.addRenderableWidget(primaryToggle);
        y += 26;

        StringBuilder text = new StringBuilder();
        if (caps == null || ownership == null) {
            text.append("Not initialised yet.\n");
        } else {
            text.append("Toggle: ").append(ownership.requestedPrimary() ? "ON" : "OFF")
                    .append(" (default OFF, restart to apply)\n");
            text.append("Active renderer: ").append(ownership.activeRendererId()).append('\n');
            text.append("FCr primary ownership: ").append(ownership.fcrActive() ? "ACTIVE" : "OFF").append('\n');
            text.append("Previous renderer: ").append(ownership.previousRendererId()).append('\n');
            String restart = FcrRuntime.pendingRestartReason();
            if (restart != null || ownership.restartRequired()) {
                text.append("Restart required: ").append(restart == null ? ownership.detail() : restart).append('\n');
            }
            text.append("Adapters: ").append(caps.activeAdapters().isEmpty() ? "none" : String.join(", ", caps.activeAdapters())).append('\n');
            text.append("Mods detected: ").append(caps.optimizersPresent().isEmpty() ? "none" : String.join(", ", caps.optimizersPresent())).append('\n');
            text.append("Owned capabilities: ").append(ownership.describeOwners()).append('\n');
            text.append("Decision: ").append(ownership.detail()).append('\n');
            for (String note : ownership.notes()) {
                text.append("Takeover: ").append(note).append('\n');
            }
            text.append("Adapter errors: ").append(caps.adapterErrors().isEmpty() ? "none" : String.join("; ", caps.adapterErrors())).append('\n');
        }
        if (registry != null) {
            for (OptimizationModule module : OptimizationModule.values()) {
                ModuleState state = registry.state(module);
                if (state != ModuleState.ENABLED) {
                    text.append(shortName(module)).append(": ").append(state).append(" (").append(registry.reason(module)).append(")\n");
                }
            }
        }
        this.info(x, y, w, text.toString().trim());
    }

    private void buildBenchmark(int x, int y, int w) {
        FcrConfig config = FcrRuntime.config();
        Path active = FcrRuntime.recorder().path();
        String status = FcrRuntime.recorder().isActive()
                ? "Recording: ON -> " + active
                : "Recording: off. Start writes a CSV to config/fcr/benchmarks/.";
        y = this.info(x, y, w, status + "\nCSV columns include FPS, 1% low, heap, GC, compile ms, prep P50/P95/P99, throughput, CPU %, CPU ms per chunk, queue wait P50/P95 and native memory. GPU upload time is -1 (not separately measured).");
        int half = (w - 4) / 2;
        this.addRenderableWidget(Button.builder(Component.literal("Start"), button -> {
            Path file = FcrBridge.startBenchmarkRecording();
            this.statusLine = file == null ? "Could not start recording - see the log" : "Recording to " + file.getFileName();
            this.rebuild();
        }).bounds(x, y + 2, half, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Stop + save CSV"), button -> {
            Path file = FcrBridge.stopBenchmarkRecording();
            this.statusLine = file == null ? "Nothing was recording" : "Saved " + file.getFileName();
            this.rebuild();
        }).bounds(x + half + 4, y + 2, half, 20).build());
        y += 28;
        this.intSlider(x, y, w, "Auto duration (seconds)", 5, 300, config.benchmarkDurationSeconds(), value -> {
            config.setInt("benchmark.durationSeconds", value);
            config.save();
        });
        y += ROW;
        this.intSlider(x, y, w, "Frames per CSV row", 1, 60, config.benchmarkSampleFrames(), value -> {
            config.setInt("benchmark.sampleFrames", value);
            config.save();
        });
    }

    private void buildAdvanced(int x, int y, int w) {
        FcrConfig config = FcrRuntime.config();
        Counters counters = FcrRuntime.counters();
        String path = config.path() == null ? "(memory only)" : config.path().toString();
        String diagnostics = "Config: " + path + "\n"
                + "Native: " + NativeEngine.status() + " - " + NativeEngine.detail() + "\n"
                + "Hook errors: " + counters.get(Counter.HOOK_ERRORS)
                + " | native visibility: " + counters.get(Counter.NATIVE_VISIBILITY)
                + " | native fallbacks: " + counters.get(Counter.NATIVE_FALLBACKS);
        y = this.info(x, y, w, diagnostics) + 2;
        this.addRenderableWidget(Checkbox.builder(Component.literal("Respect other renderers"), this.font)
                .pos(x, y).selected(config.respectOtherRenderers()).maxWidth(w)
                .tooltip(Tooltip.create(Component.literal("Skip only the modules that collide with another renderer's capabilities. Restart to apply.")))
                .onValueChange((checkbox, selected) -> {
                    config.setBoolean("compatibility.respectOtherRenderers", selected);
                    config.save();
                }).build());
        y += ROW;
        this.addRenderableWidget(Checkbox.builder(Component.literal("Safe fallback on module errors"), this.font)
                .pos(x, y).selected(config.safeFallback()).maxWidth(w)
                .tooltip(Tooltip.create(Component.literal("If a hook throws, switch off only that module and keep the vanilla path.")))
                .onValueChange((checkbox, selected) -> {
                    config.setBoolean("compatibility.safeFallback", selected);
                    config.save();
                }).build());
        y += ROW;
        this.addRenderableWidget(Checkbox.builder(Component.literal("Log module states at startup"), this.font)
                .pos(x, y).selected(config.debugLogModuleStates()).maxWidth(w)
                .onValueChange((checkbox, selected) -> {
                    config.setBoolean("debug.logModuleStates", selected);
                    config.save();
                }).build());
        y += ROW;
        this.intSlider(x, y, w, "Recompile quota", 0, 16, config.recompileQuota(), value -> {
            config.setInt("scheduler.recompileQuota", value);
            config.save();
            this.statusLine = "Recompile quota " + value + " - restart to apply";
        });
        y += ROW;
        this.intSlider(x, y, w, "Upload park (us)", 1, 500, config.spinParkMicros(), value -> {
            config.setInt("scheduler.spinParkMicros", value);
            config.save();
        });
        y += ROW;
        this.intSlider(x, y, w, "Snapshot cache size", 1, 64, config.snapshotCacheSize(), value -> {
            config.setInt("memory.snapshotCacheSize", value);
            config.save();
            this.statusLine = "Snapshot cache " + value + " - restart to apply";
        });
    }

    // ---------------------------------------------------------------- helpers

    private int info(int x, int y, int w, String text) {
        MultiLineTextWidget widget = new MultiLineTextWidget(Component.literal(text), this.font).setMaxWidth(w);
        widget.setX(x);
        widget.setY(y);
        this.addRenderableWidget(widget);
        return y + widget.getHeight() + 6;
    }

    private void intSlider(int x, int y, int w, String label, int min, int max, int current, IntConsumer onChange) {
        int span = Math.max(1, max - min);
        double initial = Math.max(0.0, Math.min(1.0, (current - min) / (double) span));
        AbstractSliderButton slider = new AbstractSliderButton(x, y, w, 20, Component.literal(label), initial) {
            {
                this.refresh();
            }

            private int currentValue() {
                return min + (int) Math.round(this.value * span);
            }

            private void refresh() {
                this.setMessage(Component.literal(label + ": " + this.currentValue()));
            }

            @Override
            protected void updateMessage() {
                this.refresh();
            }

            @Override
            protected void applyValue() {
                onChange.accept(this.currentValue());
            }
        };
        this.addRenderableWidget(slider);
    }

    private static String shortName(OptimizationModule module) {
        String name = module.displayName();
        return name.length() <= 24 ? name : name.substring(0, 24);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, "FCR Settings", this.width / 2, 12, 0xFFFFFFFF);
        graphics.centeredText(this.font, (this.page.ordinal() + 1) + "/" + Page.values().length + " - " + this.page.title,
                this.width / 2, 28, 0xFFB8D4FF);
        if (!this.statusLine.isEmpty()) {
            graphics.centeredText(this.font, this.statusLine, this.width / 2, this.height - 42, 0xFFFFE08A);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
