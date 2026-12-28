package dev.fcr.integration.fabric.gui;

import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.fallback.ModuleRegistry;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.compatibility.ownership.OwnershipDecision;
import dev.fcr.config.FcrConfig;
import dev.fcr.config.PerformanceProfile;
import dev.fcr.core.optimization.ModuleState;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.profiling.Counters;
import dev.fcr.core.profiling.CpuSampler;
import dev.fcr.core.profiling.FrameStats;
import dev.fcr.core.profiling.GcStats;
import dev.fcr.core.scheduler.SodiumChunkPacer;
import dev.fcr.integration.fabric.FcrBridge;
import dev.fcr.integration.fabric.FcrRendererControl;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/**
 * Redesigned FCR configuration interface — dark charcoal surfaces, subtle cyan accents,
 * responsive sidebar dashboard, real-time performance monitor, and zero-overhead rendering.
 *
 * <p>Preserves 100% of existing {@link FcrConfig} options and {@link FcrRendererControl}
 * behavior. Only real, measured metrics are displayed; unavailable hardware metrics are marked
 * explicitly rather than simulated.</p>
 */
public final class FcrConfigScreen extends Screen {
    // Minimalist Dark Charcoal + Cyan Accent Palette
    private static final int BACKDROP = 0xB8080C12;
    private static final int SHELL_BG = 0xEB0E141C;
    private static final int SHELL_BORDER = 0xFF233040;
    private static final int CHROME_BG = 0xF2121A24;
    private static final int CARD_BG = 0xFF151F2B;
    private static final int CARD_BORDER = 0xFF243447;
    private static final int CARD_HIGHLIGHT = 0xFF2E435A;
    private static final int ACCENT = 0xFF22D3EE;
    private static final int ACCENT_BLUE = 0xFF38BDF8;
    private static final int ACCENT_SOFT = 0xFF123244;
    private static final int TAB_HOVER = 0x26FFFFFF;
    private static final int TEXT = 0xFFEDF2F7;
    private static final int MUTED = 0xFF8FA3B8;
    private static final int SUBTLE = 0xFF5D7085;
    private static final int GREEN = 0xFF34D399;
    private static final int GREEN_BG = 0xFF0E2920;
    private static final int AMBER = 0xFFFBBF24;
    private static final int AMBER_BG = 0xFF2B2210;
    private static final int RED = 0xFFF87171;
    private static final int RED_BG = 0xFF2C1518;

    private static final Identifier ICON = Identifier.fromNamespaceAndPath("fcr", "icon");
    private static final int ROW_H = 22;
    private static final int HEADER_H = 38;
    private static final int MONITOR_REFRESH_TICKS = 20; // ~1s low-overhead live update

    private enum Page {
        DASHBOARD("Dashboard"),
        RENDERING("Rendering"),
        MONITOR("Monitor"),
        NATIVE("Native Engine"),
        COMPATIBILITY("Compatibility"),
        ADVANCED("Advanced"),
        CONFIG("Reset & Config");

        final String title;

        Page(String title) {
            this.title = title;
        }
    }

    /** Decorative items rendered in clipped content space at unscrolled coordinates. */
    private record StatCard(int x, int y, int w, int h, String label, String value, String sub, int accent) {
    }

    private record ProgressBar(int x, int y, int w, int h, String label, String rightText, double ratio, int color) {
    }

    private record Divider(int x, int y, int w) {
    }

    private record Badge(int x, int y, int w, String text, int fg, int bg) {
    }

    private record InfoBox(int x, int y, int w, int h, int accent, int bg) {
    }

    private final @Nullable Screen parent;
    private Page page = Page.DASHBOARD;
    private String statusLine = "";
    private int statusColor = ACCENT;
    private boolean dirty;
    private boolean nativeDirty;
    private boolean rebuildPending;
    private boolean confirmReset;
    private Page pendingPage;
    private int tickCounter;

    // Responsive layout metrics
    private int panelX, panelY, panelW, panelH;
    private int sidebarX, sidebarW;
    private int contentX, contentTop, contentW, contentBottom;
    private int footerY;
    private int scrollOffset;
    private int contentHeight;

    private final List<AbstractWidget> contentWidgets = new ArrayList<>();
    private final Map<AbstractWidget, Integer> baseY = new IdentityHashMap<>();
    private final Map<AbstractWidget, Integer> baseX = new IdentityHashMap<>();
    private final List<Object> chromeItems = new ArrayList<>();

    public FcrConfigScreen(@Nullable Screen parent) {
        super(Component.literal("FCR Settings"));
        this.parent = parent;
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void init() {
        this.layout();
        this.rebuild();
    }

    private void layout() {
        this.panelW = Math.min(620, Math.max(240, this.width - 16));
        this.panelH = Math.max(120, Math.min(420, this.height - 14));
        this.panelX = Math.max(4, (this.width - this.panelW) / 2);
        this.panelY = Math.max(4, (this.height - this.panelH) / 2);
        this.sidebarX = this.panelX + 8;
        this.sidebarW = this.panelW >= 470 ? 124 : this.panelW >= 360 ? 108 : 90;
        this.contentX = this.sidebarX + this.sidebarW + 10;
        this.contentW = Math.max(100, this.panelX + this.panelW - this.contentX - 12);
        this.contentTop = this.panelY + HEADER_H + 8;
        this.footerY = this.panelY + this.panelH - 28;
        this.contentBottom = this.footerY - 8;
    }

    @Override
    public void tick() {
        super.tick();
        if (this.pendingPage != null) {
            this.page = this.pendingPage;
            this.pendingPage = null;
            this.confirmReset = false;
            this.scrollOffset = 0;
            this.tickCounter = 0;
            this.rebuild();
            return;
        }
        if (this.rebuildPending) {
            this.rebuildPending = false;
            this.rebuild();
            return;
        }
        if (this.page == Page.MONITOR || this.page == Page.DASHBOARD) {
            this.tickCounter++;
            if (this.tickCounter >= MONITOR_REFRESH_TICKS) {
                this.tickCounter = 0;
                // Lightweight in-place refresh only when viewing live metrics.
                this.rebuild();
            }
        }
    }

    private void rebuild() {
        this.clearWidgets();
        this.contentWidgets.clear();
        this.baseY.clear();
        this.baseX.clear();
        this.chromeItems.clear();
        this.layout();

        // Sidebar navigation tabs
        int tabAvail = Math.max(16, this.footerY - this.contentTop - 4);
        int tabStep = Math.max(15, Math.min(24, tabAvail / Page.values().length));
        int tabH = Math.max(13, tabStep - 4);
        int navY = this.contentTop;
        for (Page p : Page.values()) {
            final Page target = p;
            Button tab = Button.builder(Component.literal(p.title), button -> {
                if (this.page != target) {
                    this.pendingPage = target;
                }
            }).bounds(this.sidebarX + 6, navY, this.sidebarW - 8, tabH).build();
            this.addRenderableWidget(tab);
            navY += tabStep;
        }

        // Footer buttons
        int btnW = this.panelW >= 360 ? 84 : 68;
        int doneX = this.panelX + this.panelW - 10 - btnW;
        int applyX = doneX - 6 - btnW;
        Button apply = Button.builder(Component.literal(this.dirty ? "Apply *" : "Apply"), button -> this.apply(false))
                .bounds(applyX, this.footerY, btnW, 20)
                .tooltip(Tooltip.create(Component.literal("Save changes to config/fcr.properties and apply live native/profile updates.")))
                .build();
        this.addRenderableWidget(apply);
        this.addRenderableWidget(Button.builder(Component.literal("Done"), button -> this.apply(true))
                .bounds(doneX, this.footerY, btnW, 20)
                .tooltip(Tooltip.create(Component.literal("Save pending changes and return.")))
                .build());

        // Scrollable page content
        Cursor cursor = new Cursor(this.contentX, this.contentTop + 2);
        switch (this.page) {
            case DASHBOARD -> this.buildDashboard(cursor);
            case RENDERING -> this.buildRendering(cursor);
            case MONITOR -> this.buildMonitor(cursor);
            case NATIVE -> this.buildNativeEngine(cursor);
            case COMPATIBILITY -> this.buildCompatibility(cursor);
            case ADVANCED -> this.buildAdvanced(cursor);
            case CONFIG -> this.buildConfigAndReset(cursor);
        }
        this.contentHeight = Math.max(0, cursor.y - (this.contentTop + 2));
        this.clampScroll();
        this.applyScroll();
    }

    private void apply(boolean close) {
        boolean wasNativeDirty = this.nativeDirty;
        if (this.dirty) {
            FcrRuntime.config().save();
            this.dirty = false;
            this.nativeDirty = false;
            if (wasNativeDirty) {
                FcrBridge.reloadNative();
            }
            this.setStatus("Saved changes · " + (NativeEngine.loaded() ? "Rust ABI " + NativeEngine.abiVersion() : "Java fallback"), GREEN);
            if (!close) {
                this.rebuildPending = true;
            }
        }
        if (close && this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    @Override
    public void onClose() {
        if (this.dirty) {
            FcrRuntime.config().save();
            if (this.nativeDirty) {
                FcrBridge.reloadNative();
            }
            this.dirty = false;
            this.nativeDirty = false;
        }
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    private void setStatus(String text, int color) {
        this.statusLine = text;
        this.statusColor = color;
    }

    private void markDirty(String reason, boolean isNative) {
        this.dirty = true;
        if (isNative) {
            this.nativeDirty = true;
        }
        this.setStatus(reason + " · Apply or Done to save", AMBER);
        for (var child : this.children()) {
            if (child instanceof Button button && button.getMessage().getString().startsWith("Apply")) {
                button.setMessage(Component.literal("Apply *"));
            }
        }
    }

    // ---------------------------------------------------------------- pages

    private void buildDashboard(Cursor c) {
        FrameStats stats = FcrRuntime.frameStats();
        GcStats.Snapshot gc = FcrRuntime.gcStats().snapshot();
        Counters counters = FcrRuntime.counters();
        ModuleRegistry registry = FcrRuntime.registry();
        SodiumChunkPacer pacer = NativeEngine.pacer();
        OwnershipDecision ownership = FcrRuntime.ownership();
        FcrConfig config = FcrRuntime.config();

        int activeModules = 0;
        int totalModules = OptimizationModule.values().length;
        if (registry != null) {
            for (OptimizationModule module : OptimizationModule.values()) {
                if (registry.active(module)) {
                    activeModules++;
                }
            }
        }

        // Responsive KPI stat cards (4 -> 2 -> 1 columns)
        int gap = 6;
        int cardH = 38;
        int cols = c.w >= 390 ? 4 : c.w >= 200 ? 2 : 1;
        int cardW = (c.w - gap * (cols - 1)) / cols;
        List<StatCard> cards = List.of(
                new StatCard(0, 0, cardW, cardH, "FPS / 1% LOW",
                        String.format(Locale.ROOT, "%.0f", stats.averageFps()),
                        String.format(Locale.ROOT, "1%% low %.0f", stats.lowOnePercentFps()), ACCENT),
                new StatCard(0, 0, cardW, cardH, "FRAME TIME",
                        String.format(Locale.ROOT, "%.2f ms", stats.averageFrameMs()),
                        String.format(Locale.ROOT, "max %.1f ms", stats.maxFrameMs()), ACCENT_BLUE),
                new StatCard(0, 0, cardW, cardH, "CHUNK PACER",
                        pacer.allowedTasksThisFrame() + " / f",
                        String.format(Locale.ROOT, "%.0f KiB budget", pacer.uploadBudgetBytesThisFrame() / 1024.0), GREEN),
                new StatCard(0, 0, cardW, cardH, "MODULES",
                        activeModules + " / " + totalModules,
                        String.format(Locale.ROOT, "heap %.0f MB", gc.heapUsedBytes() / 1048576.0),
                        activeModules > 0 ? GREEN : AMBER)
        );
        int rows = 0;
        for (int i = 0; i < cards.size(); i++) {
            int col = i % cols;
            int row = i / cols;
            StatCard s = cards.get(i);
            this.chromeItems.add(new StatCard(c.x + col * (cardW + gap), c.y + row * (cardH + gap),
                    cardW, cardH, s.label(), s.value(), s.sub(), s.accent()));
            rows = Math.max(rows, row + 1);
        }
        c.y += rows * (cardH + gap) + 4;

        c.heading("QUICK STATUS");
        String engineSummary = NativeEngine.loaded()
                ? "Rust engine active (ABI " + NativeEngine.abiVersion() + ") · workers "
                        + NativeEngine.activeWorkers() + "/" + NativeEngine.maxWorkers()
                        + (NativeEngine.supportsPacing() ? " · pacing ABI ready" : "")
                : "Java fallback active — " + NativeEngine.detail();
        String rendererSummary = ownership == null
                ? "Renderer: initialising..."
                : ownership.fcrActive()
                        ? "Renderer: FCR primary active"
                        : "Renderer: " + ownership.activeRendererId() + " (FCR supporting)";
        long compiles = counters.get(Counter.COMPILE_TASKS);
        double compileAvg = compiles > 0
                ? counters.get(Counter.COMPILE_NANOS) / (double) compiles / 1_000_000.0 : 0.0;
        c.infoBox(engineSummary + "\n"
                        + rendererSummary + "\n"
                        + String.format(Locale.ROOT, "Compiles: %d (avg %.2f ms) · Queue: +%d / -%d dropped",
                        compiles, compileAvg,
                        counters.get(Counter.TASKS_ADDED),
                        counters.get(Counter.TASKS_CANCELLED_DROPPED)),
                NativeEngine.loaded() ? ACCENT : AMBER, CARD_BG);

        c.heading("QUICK CONTROLS");
        CycleButton<PerformanceProfile> profileBtn = CycleButton.builder(
                        (PerformanceProfile v) -> Component.literal(v.displayName()), config.profile())
                .withValues(PerformanceProfile.values())
                .create(c.x, c.y, c.w, 20, Component.literal("Performance Profile"), (btn, value) -> {
                    config.setProfile(value);
                    this.markDirty("Profile set to " + value.displayName(), true);
                    this.rebuildPending = true;
                });
        profileBtn.setTooltip(Tooltip.create(Component.literal(config.profile().description())));
        this.register(profileBtn);
        c.y += 26;

        int half = (c.w - 6) / 2;
        this.register(Button.builder(Component.literal("Open Monitor"), btn -> this.pendingPage = Page.MONITOR)
                .bounds(c.x, c.y, half, 20)
                .tooltip(Tooltip.create(Component.literal("View live FPS, RAM, CPU, and chunk pacer telemetry.")))
                .build());
        this.register(Button.builder(Component.literal("Rendering Options"), btn -> this.pendingPage = Page.RENDERING)
                .bounds(c.x + half + 6, c.y, half, 20)
                .tooltip(Tooltip.create(Component.literal("Configure chunk preparation and optimization modules.")))
                .build());
        c.y += 26;
    }

    private void buildRendering(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        ModuleRegistry registry = FcrRuntime.registry();

        c.heading("PERFORMANCE PROFILE");
        CycleButton<PerformanceProfile> profile = CycleButton.builder(
                        (PerformanceProfile v) -> Component.literal(v.displayName()), config.profile())
                .withValues(PerformanceProfile.values())
                .create(c.x, c.y, c.w, 20, Component.literal("Profile"), (btn, value) -> {
                    config.setProfile(value);
                    this.markDirty("Profile set to " + value.displayName(), true);
                    this.rebuildPending = true;
                });
        this.register(profile);
        c.y += 24;
        int cores = Runtime.getRuntime().availableProcessors();
        c.info(config.profile().description() + "\n"
                + "Worker budget on this system: " + config.effectiveNativeThreads(cores)
                + " of " + cores + " CPU threads.");

        c.heading("OPTIMIZATION MODULES");
        c.info("Toggle individual chunk-pipeline modules. Restart required for module toggles; badges show live status.");
        for (OptimizationModule module : OptimizationModule.values()) {
            ModuleState state = registry == null ? null : registry.state(module);
            if (state != null) {
                switch (state) {
                    case ENABLED -> this.chromeItems.add(new Badge(c.x, c.y + 3, c.w, "ACTIVE", GREEN, GREEN_BG));
                    case DISABLED_ERROR -> this.chromeItems.add(new Badge(c.x, c.y + 3, c.w, "ERROR", RED, RED_BG));
                    case DISABLED_FOREIGN_RENDERER -> this.chromeItems.add(new Badge(c.x, c.y + 3, c.w, "FOREIGN", AMBER, AMBER_BG));
                    case DISABLED_CONFLICT -> this.chromeItems.add(new Badge(c.x, c.y + 3, c.w, "CONFLICT", AMBER, AMBER_BG));
                    case DISABLED_BY_CONFIG -> this.chromeItems.add(new Badge(c.x, c.y + 3, c.w, "OFF", MUTED, CARD_BG));
                }
            }
            this.checkbox(c, module.displayName(), config.moduleEnabled(module), module.description(),
                    state == null ? 0 : 72,
                    selected -> {
                        config.setBoolean(module.configKey(), selected);
                        this.markDirty(module.displayName() + " " + (selected ? "ON" : "OFF") + " (restart)", false);
                    });
        }

        c.heading("CHUNK PREPARATION & SCHEDULING");
        this.slider(c, "Recompile quota", 0, 16, config.recompileQuota(),
                "Max consecutive recompile tasks before forcing an initial chunk compile (vanilla: 2).",
                val -> {
                    config.setInt("scheduler.recompileQuota", val);
                    this.markDirty("Recompile quota: " + val + " (restart)", false);
                });
        this.doubleSlider(c, "Queue re-key distance (blocks)", 0.0, 64.0, 0.5, config.rekeyDistanceBlocks(),
                "Camera movement distance before re-sorting chunk tasks. 0 re-keys every poll.",
                val -> {
                    config.setDouble("scheduler.rekeyDistanceBlocks", val);
                    this.markDirty(String.format(Locale.ROOT, "Re-key distance: %.1f blocks", val), false);
                });
    }

    private void buildMonitor(Cursor c) {
        FrameStats stats = FcrRuntime.frameStats();
        GcStats.Snapshot gc = FcrRuntime.gcStats().snapshot();
        Counters counters = FcrRuntime.counters();
        CpuSampler cpu = FcrRuntime.cpuSampler();
        SodiumChunkPacer pacer = NativeEngine.pacer();

        double heapUsedMb = gc.heapUsedBytes() / 1048576.0;
        double heapMaxMb = Math.max(1.0, gc.heapMaxBytes() / 1048576.0);
        double heapRatio = Math.max(0.0, Math.min(1.0, heapUsedMb / heapMaxMb));

        c.heading("REAL-TIME PERFORMANCE");
        int gap = 6;
        int cardH = 38;
        int cols = c.w >= 390 ? 4 : c.w >= 200 ? 2 : 1;
        int cardW = (c.w - gap * (cols - 1)) / cols;
        String cpuVal = cpu.available()
                ? String.format(Locale.ROOT, "%.1f s", cpu.processCpuNanos() / 1_000_000_000.0)
                : "N/A";
        List<StatCard> cards = List.of(
                new StatCard(0, 0, cardW, cardH, "AVG FPS",
                        String.format(Locale.ROOT, "%.1f", stats.averageFps()),
                        String.format(Locale.ROOT, "1%% low %.1f", stats.lowOnePercentFps()), ACCENT),
                new StatCard(0, 0, cardW, cardH, "FRAME MS",
                        String.format(Locale.ROOT, "%.2f", stats.averageFrameMs()),
                        String.format(Locale.ROOT, "max %.1f ms", stats.maxFrameMs()), ACCENT_BLUE),
                new StatCard(0, 0, cardW, cardH, "CPU TIME",
                        cpuVal,
                        cpu.available() ? "process total" : "not exposed", GREEN),
                new StatCard(0, 0, cardW, cardH, "GPU USAGE",
                        "N/A",
                        "not exposed by API", SUBTLE)
        );
        int rows = 0;
        for (int i = 0; i < cards.size(); i++) {
            int col = i % cols;
            int row = i / cols;
            StatCard s = cards.get(i);
            this.chromeItems.add(new StatCard(c.x + col * (cardW + gap), c.y + row * (cardH + gap),
                    cardW, cardH, s.label(), s.value(), s.sub(), s.accent()));
            rows = Math.max(rows, row + 1);
        }
        c.y += rows * (cardH + gap) + 6;

        c.progressBar("JVM Heap Memory",
                String.format(Locale.ROOT, "%.0f / %.0f MB (%.0f%%)", heapUsedMb, heapMaxMb, heapRatio * 100.0),
                heapRatio, heapRatio > 0.85 ? RED : heapRatio > 0.70 ? AMBER : ACCENT);

        double frameTarget = 16.67;
        double frameRatio = Math.max(0.0, Math.min(1.0, pacer.ewmaFrameMs() / frameTarget));
        c.progressBar("Pacer Frame Budget (16.7 ms = 60 FPS)",
                String.format(Locale.ROOT, "%.2f ms EWMA", pacer.ewmaFrameMs()),
                frameRatio, frameRatio > 1.0 ? RED : frameRatio > 0.80 ? AMBER : GREEN);

        c.heading("CHUNK PREPARATION & PACER");
        long compiles = counters.get(Counter.COMPILE_TASKS);
        double compileAvg = compiles > 0
                ? counters.get(Counter.COMPILE_NANOS) / (double) compiles / 1_000_000.0 : 0.0;
        c.infoBox(String.format(Locale.ROOT,
                        "Section compiles: %d  (avg %.3f ms)  ·  recompiles: %d\n"
                                + "Queue: +%d added  ·  %d polled  ·  %d cancelled dropped\n"
                                + "Visibility: %d resolves (%d native, %d fallbacks)  ·  frustum reused %d\n"
                                + "Snapshots: %d reused / %d copies  ·  spin parks: %d\n"
                                + "GC: %d collections (%d ms total)  ·  hook errors: %d",
                        compiles, compileAvg, counters.get(Counter.RECOMPILE_TASKS),
                        counters.get(Counter.TASKS_ADDED), counters.get(Counter.TASKS_POLLED),
                        counters.get(Counter.TASKS_CANCELLED_DROPPED),
                        counters.get(Counter.VISGRAPH_RESOLVES), counters.get(Counter.NATIVE_VISIBILITY),
                        counters.get(Counter.NATIVE_FALLBACKS), counters.get(Counter.FRUSTUM_REUSED),
                        counters.get(Counter.SNAPSHOT_REUSED), counters.get(Counter.SNAPSHOT_COPIES),
                        counters.get(Counter.SPIN_PARKS),
                        gc.gcCount(), gc.gcTimeMs(), counters.get(Counter.HOOK_ERRORS)),
                ACCENT_BLUE, CARD_BG);

        c.infoBox(String.format(Locale.ROOT,
                        "Pacer batch limit: %d tasks/frame  ·  upload cap: %.0f KiB/frame\n"
                                + "Skipped sections: %d empty, %d opaque  ·  coalesced: %d\n"
                                + "Time-to-visible EWMA: %.2f ms  ·  native scratch: %d KiB",
                        pacer.allowedTasksThisFrame(),
                        pacer.uploadBudgetBytesThisFrame() / 1024.0,
                        pacer.skippedEmptyCount(), pacer.skippedOpaqueCount(), pacer.coalescedCount(),
                        pacer.ewmaTimeToVisibleMs(),
                        NativeEngine.nativeBytes() / 1024L),
                GREEN, CARD_BG);

        int half = (c.w - 6) / 2;
        this.register(Button.builder(Component.literal("Refresh Now"), btn -> this.rebuildPending = true)
                .bounds(c.x, c.y, half, 20).build());
        this.register(Button.builder(Component.literal(FcrRuntime.recorder().isActive() ? "Stop CSV Recording" : "Start CSV Recording"), btn -> {
            if (FcrRuntime.recorder().isActive()) {
                Path file = FcrBridge.stopBenchmarkRecording();
                this.setStatus(file == null ? "Nothing recording" : "Saved " + file.getFileName(), GREEN);
            } else {
                Path file = FcrBridge.startBenchmarkRecording();
                this.setStatus(file == null ? "Could not start recording" : "Recording → " + file.getFileName(), GREEN);
            }
            this.rebuildPending = true;
        }).bounds(c.x + half + 6, c.y, half, 20).build());
        c.y += 26;
    }

    private void buildNativeEngine(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        boolean loaded = NativeEngine.loaded();

        c.heading("RUST NATIVE ENGINE");
        String state = loaded
                ? "Status: LOADED (ABI " + NativeEngine.abiVersion() + ") — " + NativeEngine.detail() + "\n"
                        + "Workers: " + NativeEngine.activeWorkers() + " / " + NativeEngine.maxWorkers()
                        + "  ·  Pacing ABI: " + (NativeEngine.supportsPacing() ? "ready" : "older ABI") + "\n"
                        + "Processed: " + NativeEngine.completedSections() + " sections in " + NativeEngine.completedBatches() + " batches\n"
                        + "Native scratch memory: " + (NativeEngine.nativeBytes() / 1024L) + " KiB"
                : "Status: JAVA FALLBACK — " + NativeEngine.detail() + "\n"
                        + "The pure-Java bitmask engine is active and produces identical results.";
        c.infoBox(state, loaded ? GREEN : AMBER, loaded ? GREEN_BG : AMBER_BG);

        this.checkbox(c, "Use native Rust engine", config.nativeEnabled(),
                "Runs section visibility and scheduler math in the bundled Rust library. Falls back automatically on failure.",
                selected -> {
                    config.setBoolean("native.enabled", selected);
                    this.markDirty("Native engine " + (selected ? "ON" : "OFF"), true);
                });

        int cores = Runtime.getRuntime().availableProcessors();
        this.slider(c, "Max native threads (0 = auto)", 0, Math.max(2, cores * 2), config.nativeMaxThreads(),
                "Caps the number of Rust worker threads. Effective budget also respects the active profile.",
                val -> {
                    config.setInt("native.maxThreads", val);
                    this.markDirty("Max native threads: " + val, true);
                });
        this.slider(c, "Native batch size", 1, 64, config.nativeBatchSize(),
                "Sections processed per native batch call. Larger batches reduce thread wakeups.",
                val -> {
                    config.setInt("native.batchSize", val);
                    this.markDirty("Native batch size: " + val, true);
                });
        c.info("Press Apply (or Done) to reload native settings immediately without restarting (unless primary mode is active).");
    }

    private void buildCompatibility(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        RendererCapabilities caps = FcrRuntime.capabilities();
        OwnershipDecision ownership = FcrRuntime.ownership();
        ModuleRegistry registry = FcrRuntime.registry();

        c.heading("PRIMARY RENDERER OWNERSHIP");
        ToggleWidget primaryToggle = new ToggleWidget(c.x, c.y, c.w, 22, this.font,
                Component.literal("Use FCr as Primary Renderer"), config.primaryRenderer(), value -> {
            String message = FcrRendererControl.setPrimaryRenderer(value);
            this.setStatus(message, AMBER);
            this.rebuildPending = true;
        });
        primaryToggle.setTooltip(Tooltip.create(Component.literal(
                "ON: FCR takes over terrain rendering after restart (Sodium overlap bypassed via companion mod). "
                        + "OFF: existing renderer (e.g., Sodium) keeps ownership.")));
        this.register(primaryToggle);
        c.y += 28;

        c.heading("DETECTED RENDERERS & STATUS");
        StringBuilder sb = new StringBuilder();
        if (caps == null || ownership == null) {
            sb.append("Compatibility planner not initialised yet.");
        } else {
            sb.append("Active renderer: ").append(ownership.activeRendererId()).append('\n');
            sb.append("FCR primary: ").append(ownership.fcrActive() ? "ACTIVE" : "OFF")
                    .append("  ·  Previous: ").append(ownership.previousRendererId()).append('\n');
            String restart = FcrRuntime.pendingRestartReason();
            if (restart != null || ownership.restartRequired()) {
                sb.append("Restart required: ").append(restart == null ? ownership.detail() : restart).append('\n');
            }
            sb.append("Adapters: ").append(caps.activeAdapters().isEmpty() ? "none" : String.join(", ", caps.activeAdapters())).append('\n');
            sb.append("Decision: ").append(ownership.detail());
            for (String note : ownership.notes()) {
                sb.append('\n').append("Takeover: ").append(note);
            }
            if (!caps.adapterErrors().isEmpty()) {
                sb.append('\n').append("Adapter errors: ").append(String.join("; ", caps.adapterErrors()));
            }
        }
        c.infoBox(sb.toString(), (ownership != null && ownership.restartRequired()) ? AMBER : ACCENT_BLUE, CARD_BG);

        if (registry != null) {
            StringBuilder inactive = new StringBuilder();
            for (OptimizationModule module : OptimizationModule.values()) {
                ModuleState state = registry.state(module);
                if (state != ModuleState.ENABLED) {
                    inactive.append(module.displayName()).append(": ").append(state)
                            .append(" (").append(registry.reason(module)).append(")\n");
                }
            }
            if (inactive.length() > 0) {
                c.heading("INACTIVE / YIELDED MODULES");
                c.info(inactive.toString().trim());
            }
        }
    }

    private void buildAdvanced(Cursor c) {
        FcrConfig config = FcrRuntime.config();

        c.heading("COMPATIBILITY & SAFETY");
        this.checkbox(c, "Respect other renderers", config.respectOtherRenderers(),
                "Skip only the modules that collide with another renderer's capabilities. Restart to apply.",
                selected -> {
                    config.setBoolean("compatibility.respectOtherRenderers", selected);
                    this.markDirty("Respect other renderers: " + (selected ? "ON" : "OFF"), false);
                });
        this.checkbox(c, "Safe fallback on module errors", config.safeFallback(),
                "If a hook throws, disable only that module and keep the vanilla path.",
                selected -> {
                    config.setBoolean("compatibility.safeFallback", selected);
                    this.markDirty("Safe fallback: " + (selected ? "ON" : "OFF"), false);
                });
        this.checkbox(c, "Log module states at startup", config.debugLogModuleStates(),
                "Print every module's state and reason to the log at startup.",
                selected -> {
                    config.setBoolean("debug.logModuleStates", selected);
                    this.markDirty("Startup module logging: " + (selected ? "ON" : "OFF"), false);
                });

        c.heading("SCHEDULER & MEMORY");
        this.slider(c, "Upload park (µs)", 1, 2000, config.spinParkMicros(),
                "Brief park duration during upload retry loops to reduce CPU spin.",
                val -> {
                    config.setInt("scheduler.spinParkMicros", val);
                    this.markDirty("Upload park: " + val + " µs", false);
                });
        this.slider(c, "Snapshot cache size", 1, 256, config.snapshotCacheSize(),
                "Max chunk block-entity snapshots retained per region-build epoch.",
                val -> {
                    config.setInt("memory.snapshotCacheSize", val);
                    this.markDirty("Snapshot cache: " + val + " (restart)", false);
                });

        c.heading("BENCHMARK RECORDER");
        this.checkbox(c, "Auto-start benchmark on world join", config.benchmarkMode(),
                "Automatically start recording a CSV benchmark when joining a world.",
                selected -> {
                    config.setBoolean("benchmark.mode", selected);
                    this.markDirty("Auto benchmark: " + (selected ? "ON" : "OFF"), false);
                });
        this.slider(c, "Auto duration (seconds)", 5, 300, config.benchmarkDurationSeconds(),
                "Length of an automatic benchmark recording.",
                val -> {
                    config.setInt("benchmark.durationSeconds", val);
                    this.markDirty("Benchmark duration: " + val + " s", false);
                });
        this.slider(c, "Frames per CSV row", 1, 60, config.benchmarkSampleFrames(),
                "Number of frames aggregated into each CSV sample row.",
                val -> {
                    config.setInt("benchmark.sampleFrames", val);
                    this.markDirty("Frames per CSV row: " + val, false);
                });
    }

    private void buildConfigAndReset(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        String path = config.path() == null ? "(in-memory only)" : config.path().toString();

        c.heading("CONFIGURATION FILE");
        c.infoBox("Path: " + path + "\n"
                + "Pending changes: " + (this.dirty ? "Yes — press Apply or Done to save" : "None (all saved)") + "\n"
                + "Native status: " + NativeEngine.status() + " — " + NativeEngine.detail(),
                this.dirty ? AMBER : ACCENT, CARD_BG);

        int half = (c.w - 6) / 2;
        this.register(Button.builder(Component.literal("Reload Native Engine"), btn -> {
            FcrBridge.reloadNative();
            this.setStatus("Reloaded native engine · " + NativeEngine.describe(), GREEN);
            this.rebuildPending = true;
        }).bounds(c.x, c.y, half, 20)
                .tooltip(Tooltip.create(Component.literal("Re-apply native thread/profile settings without restarting.")))
                .build());
        this.register(Button.builder(Component.literal("Save Config Now"), btn -> this.apply(false))
                .bounds(c.x + half + 6, c.y, half, 20)
                .build());
        c.y += 28;

        c.heading("RESET TO DEFAULTS");
        c.info("Restores every FCR option to its conservative default value. Does not touch your primary-renderer companion jar until you toggle it in Compatibility.");

        if (!this.confirmReset) {
            c.button(c.w, "Reset All Settings to Default...", btn -> {
                this.confirmReset = true;
                this.setStatus("Click again to confirm reset to defaults", AMBER);
                this.rebuildPending = true;
            }, "Clears custom edits and restores FcrConfig defaults.");
        } else {
            this.register(Button.builder(Component.literal("Confirm Reset"), btn -> {
                this.resetConfigToDefaults(config);
                this.confirmReset = false;
                this.markDirty("Defaults restored", true);
                this.rebuildPending = true;
            }).bounds(c.x, c.y, half, 20).build());
            this.register(Button.builder(Component.literal("Cancel"), btn -> {
                this.confirmReset = false;
                this.setStatus("Reset cancelled", MUTED);
                this.rebuildPending = true;
            }).bounds(c.x + half + 6, c.y, half, 20).build());
            c.y += 26;
        }
    }

    private void resetConfigToDefaults(FcrConfig config) {
        config.setProfile(PerformanceProfile.BALANCED);
        config.setBoolean("optimization.scheduler.queue", true);
        config.setBoolean("optimization.scheduler.spinBackoff", true);
        config.setBoolean("optimization.visibility.frustumReuse", true);
        config.setBoolean("optimization.visibility.visgraphFast", true);
        config.setBoolean("optimization.chunk.meshFastLookup", true);
        config.setBoolean("optimization.chunk.layerArrayCache", true);
        config.setBoolean("optimization.memory.blockEntitySnapshot", true);
        config.setBoolean("optimization.profiling", true);
        config.setInt("scheduler.recompileQuota", 2);
        config.setDouble("scheduler.rekeyDistanceBlocks", 8.0);
        config.setInt("scheduler.spinParkMicros", 50);
        config.setInt("memory.snapshotCacheSize", 16);
        config.setBoolean("compatibility.respectOtherRenderers", true);
        config.setBoolean("compatibility.safeFallback", true);
        config.setBoolean("benchmark.mode", false);
        config.setInt("benchmark.durationSeconds", 30);
        config.setInt("benchmark.sampleFrames", 10);
        config.setBoolean("debug.logModuleStates", true);
        config.setBoolean("native.enabled", true);
        config.setInt("native.maxThreads", 0);
        config.setInt("native.batchSize", 16);
    }

    // ---------------------------------------------------------------- layout helpers

    private final class Cursor {
        final int x;
        final int w;
        int y;

        Cursor(int x, int y) {
            this.x = x;
            this.w = FcrConfigScreen.this.contentW;
            this.y = y;
        }

        void heading(String text) {
            MultiLineTextWidget widget = new MultiLineTextWidget(
                    Component.literal(text).withStyle(style -> style.withColor(ACCENT).withBold(true)), font)
                    .setMaxWidth(this.w);
            widget.setX(this.x);
            widget.setY(this.y);
            register(widget);
            this.y += widget.getHeight() + 3;
            chromeItems.add(new Divider(this.x, this.y, this.w));
            this.y += 6;
        }

        void info(String text) {
            MultiLineTextWidget widget = new MultiLineTextWidget(
                    Component.literal(text).withStyle(style -> style.withColor(MUTED)), font).setMaxWidth(this.w);
            widget.setX(this.x);
            widget.setY(this.y);
            register(widget);
            this.y += widget.getHeight() + 8;
        }

        void infoBox(String text, int accent, int bg) {
            int padX = 8;
            int padY = 6;
            MultiLineTextWidget widget = new MultiLineTextWidget(
                    Component.literal(text).withStyle(style -> style.withColor(TEXT)), font)
                    .setMaxWidth(Math.max(40, this.w - padX * 2 - 3));
            int h = widget.getHeight() + padY * 2;
            chromeItems.add(new InfoBox(this.x, this.y, this.w, h, accent, bg));
            widget.setX(this.x + padX + 2);
            widget.setY(this.y + padY);
            register(widget);
            this.y += h + 8;
        }

        void progressBar(String label, String rightText, double ratio, int color) {
            chromeItems.add(new ProgressBar(this.x, this.y, this.w, 18, label, rightText, ratio, color));
            this.y += 24;
        }

        void button(int width, String label, Button.OnPress onPress, String tooltip) {
            Button btn = Button.builder(Component.literal(label), onPress)
                    .bounds(this.x, this.y, width, 20)
                    .tooltip(Tooltip.create(Component.literal(tooltip)))
                    .build();
            register(btn);
            this.y += 26;
        }
    }

    private void checkbox(Cursor c, String label, boolean selected, String tooltip, Consumer<Boolean> onChange) {
        this.checkbox(c, label, selected, tooltip, 0, onChange);
    }

    private void checkbox(Cursor c, String label, boolean selected, String tooltip, int reserveRight, Consumer<Boolean> onChange) {
        Checkbox box = Checkbox.builder(Component.literal(label), this.font)
                .pos(c.x, c.y)
                .selected(selected)
                .maxWidth(Math.max(60, c.w - reserveRight))
                .tooltip(Tooltip.create(Component.literal(tooltip)))
                .onValueChange((checkbox, value) -> onChange.accept(value))
                .build();
        this.register(box);
        c.y += ROW_H;
    }

    private void slider(Cursor c, String label, int min, int max, int current, String tooltip, IntConsumer onChange) {
        int span = Math.max(1, max - min);
        double initial = Math.max(0.0, Math.min(1.0, (current - min) / (double) span));
        AbstractSliderButton slider = new AbstractSliderButton(c.x, c.y, c.w, 20, Component.literal(label), initial) {
            {
                this.refresh();
                this.setTooltip(Tooltip.create(Component.literal(tooltip)));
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
        this.register(slider);
        c.y += ROW_H + 2;
    }

    private void doubleSlider(Cursor c, String label, double min, double max, double step, double current,
                              String tooltip, DoubleConsumer onChange) {
        double span = Math.max(0.0001, max - min);
        double initial = Math.max(0.0, Math.min(1.0, (current - min) / span));
        AbstractSliderButton slider = new AbstractSliderButton(c.x, c.y, c.w, 20, Component.literal(label), initial) {
            {
                this.refresh();
                this.setTooltip(Tooltip.create(Component.literal(tooltip)));
            }

            private double currentValue() {
                double raw = min + this.value * span;
                return Math.round(raw / step) * step;
            }

            private void refresh() {
                this.setMessage(Component.literal(String.format(Locale.ROOT, "%s: %.1f", label, this.currentValue())));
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
        this.register(slider);
        c.y += ROW_H + 2;
    }

    private void register(AbstractWidget widget) {
        this.addRenderableWidget(widget);
        this.contentWidgets.add(widget);
        this.baseY.put(widget, widget.getY());
        this.baseX.put(widget, widget.getX());
    }

    private void clampScroll() {
        int viewport = Math.max(10, this.contentBottom - this.contentTop);
        int max = Math.max(0, this.contentHeight - viewport);
        this.scrollOffset = Math.max(0, Math.min(this.scrollOffset, max));
    }

    private void applyScroll() {
        for (AbstractWidget widget : this.contentWidgets) {
            Integer y = this.baseY.get(widget);
            if (y != null) {
                widget.setY(y - this.scrollOffset);
            }
            Integer x = this.baseX.get(widget);
            if (x != null && widget.getX() != x) {
                widget.setX(x);
            }
        }
    }

    private void scrollBy(int delta) {
        this.scrollOffset += delta;
        this.clampScroll();
        this.applyScroll();
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= this.contentX && mouseX <= this.contentX + this.contentW
                && mouseY >= this.contentTop && mouseY <= this.contentBottom) {
            int delta = (int) Math.round(-scrollY * 24.0);
            if (delta == 0 && scrollY != 0) {
                delta = scrollY > 0 ? -12 : 12;
            }
            this.scrollBy(delta);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double x = event.x();
        double y = event.y();
        boolean inContent = x >= this.contentX && x <= this.contentX + this.contentW
                && y >= this.contentTop && y <= this.contentBottom;
        boolean inChrome = (x >= this.sidebarX && x <= this.sidebarX + this.sidebarW
                && y >= this.contentTop && y <= this.footerY + 20)
                || (y >= this.footerY && y <= this.footerY + 20);
        if (!inContent && !inChrome) {
            return false;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        // Page Up / Page Down
        if (key == 266) {
            this.scrollBy(-64);
            return true;
        }
        if (key == 267) {
            this.scrollBy(64);
            return true;
        }
        // Quick numeric tab switching: 1..7
        if (key >= 49 && key < 49 + Page.values().length) {
            Page target = Page.values()[key - 49];
            if (this.page != target) {
                this.pendingPage = target;
            }
            return true;
        }
        return super.keyPressed(event);
    }

    // ---------------------------------------------------------------- rendering

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        this.drawChrome(graphics);

        graphics.enableScissor(this.contentX - 2, this.contentTop, this.contentX + this.contentW + 2, this.contentBottom);
        this.drawChromeItems(graphics);
        for (AbstractWidget widget : this.contentWidgets) {
            widget.extractRenderState(graphics);
        }
        graphics.disableScissor();

        for (var child : this.children()) {
            if (child instanceof Renderable renderable && !this.contentWidgets.contains(child)) {
                renderable.extractRenderState(graphics);
            }
        }

        this.drawScrollbar(graphics);
        this.drawFooterStatus(graphics);
    }

    private void drawChrome(GuiGraphicsExtractor g) {
        g.fill(0, 0, this.width, this.height, BACKDROP);
        this.panel(g, this.panelX, this.panelY, this.panelW, this.panelH, SHELL_BG, SHELL_BORDER);

        // Header bar
        this.panel(g, this.panelX + 1, this.panelY + 1, this.panelW - 2, HEADER_H, CHROME_BG, SHELL_BORDER);
        g.fill(this.panelX + 2, this.panelY + HEADER_H, this.panelX + this.panelW - 2, this.panelY + HEADER_H + 1, ACCENT);
        g.blit(ICON, this.panelX + 10, this.panelY + 8, 0, 0, 22, 22, 128, 128);

        boolean loaded = NativeEngine.loaded();
        String pill = this.panelW >= 420
                ? (loaded ? "● RUST ABI " + NativeEngine.abiVersion() : "● JAVA FALLBACK")
                : (loaded ? "● RUST" : "● JAVA");
        Component pillComp = Component.literal(pill).withStyle(s -> s.withBold(true));
        int pillFg = loaded ? GREEN : AMBER;
        int pillBg = loaded ? GREEN_BG : AMBER_BG;
        int pillW = this.font.width(pillComp) + 14;
        int pillX = this.panelX + this.panelW - 10 - pillW;
        int pillY = this.panelY + 11;

        g.text(this.font, Component.literal("FCR").withStyle(s -> s.withBold(true)),
                this.panelX + 40, this.panelY + 9, TEXT);
        int nameX = this.panelX + 40 + this.font.width("FCR ") + 2;
        int nameMax = pillX - nameX - 8;
        if (nameMax > 24) {
            g.text(this.font, Component.literal(this.font.plainSubstrByWidth("Fast Chunk Renderer", nameMax)),
                    nameX, this.panelY + 9, MUTED);
        }
        int subMax = pillX - (this.panelX + 40) - 8;
        if (subMax > 30) {
            g.text(this.font, Component.literal(this.font.plainSubstrByWidth("Chunk Engine & Sodium Pacer · MC 26.4.1", subMax)),
                    this.panelX + 40, this.panelY + 21, SUBTLE);
        }
        this.panel(g, pillX, pillY, pillW, 16, pillBg, pillFg);
        g.text(this.font, pillComp, pillX + 7, pillY + 4, pillFg);

        // Sidebar container
        this.panel(g, this.sidebarX - 2, this.contentTop - 4, this.sidebarW + 4, this.footerY - this.contentTop + 26, CHROME_BG, SHELL_BORDER);
        int tabAvail = Math.max(16, this.footerY - this.contentTop - 4);
        int tabStep = Math.max(15, Math.min(24, tabAvail / Page.values().length));
        int tabH = Math.max(13, tabStep - 4);
        int tabY = this.contentTop;
        for (Page p : Page.values()) {
            if (p == this.page) {
                g.fill(this.sidebarX + 1, tabY, this.sidebarX + 4, tabY + tabH, ACCENT);
                this.panel(g, this.sidebarX + 6, tabY, this.sidebarW - 8, tabH, ACCENT_SOFT, ACCENT);
            }
            tabY += tabStep;
        }

        // Main content container
        this.panel(g, this.contentX - 6, this.contentTop - 4, this.contentW + 12, this.footerY - this.contentTop + 4, CHROME_BG, SHELL_BORDER);
    }

    private void drawChromeItems(GuiGraphicsExtractor g) {
        for (Object item : this.chromeItems) {
            if (item instanceof StatCard card) {
                int y = card.y() - this.scrollOffset;
                if (y + card.h() < this.contentTop || y > this.contentBottom) {
                    continue;
                }
                this.panel(g, card.x(), y, card.w(), card.h(), CARD_BG, CARD_BORDER);
                g.fill(card.x() + 1, y + 1, card.x() + card.w() - 1, y + 3, card.accent());
                int maxW = Math.max(14, card.w() - 12);
                g.text(this.font, Component.literal(this.font.plainSubstrByWidth(card.label(), maxW)),
                        card.x() + 6, y + 6, SUBTLE);
                g.text(this.font, Component.literal(this.font.plainSubstrByWidth(card.value(), maxW)).withStyle(s -> s.withBold(true)),
                        card.x() + 6, y + 16, TEXT);
                g.text(this.font, Component.literal(this.font.plainSubstrByWidth(card.sub(), maxW)),
                        card.x() + 6, y + 27, MUTED);
            } else if (item instanceof ProgressBar bar) {
                int y = bar.y() - this.scrollOffset;
                if (y + bar.h() < this.contentTop || y > this.contentBottom) {
                    continue;
                }
                g.text(this.font, Component.literal(bar.label()), bar.x(), y, MUTED);
                int rw = this.font.width(bar.rightText());
                g.text(this.font, Component.literal(bar.rightText()), bar.x() + bar.w() - rw, y, TEXT);
                int trackY = y + 11;
                g.fill(bar.x(), trackY, bar.x() + bar.w(), trackY + 6, CARD_BG);
                g.fill(bar.x(), trackY, bar.x() + bar.w(), trackY + 1, CARD_BORDER);
                int fillW = (int) Math.round(bar.w() * Math.max(0.0, Math.min(1.0, bar.ratio())));
                if (fillW > 0) {
                    g.fill(bar.x(), trackY, bar.x() + fillW, trackY + 6, bar.color());
                }
            } else if (item instanceof InfoBox box) {
                int y = box.y() - this.scrollOffset;
                if (y + box.h() < this.contentTop || y > this.contentBottom) {
                    continue;
                }
                this.panel(g, box.x(), y, box.w(), box.h(), box.bg(), CARD_BORDER);
                g.fill(box.x() + 1, y + 1, box.x() + 3, y + box.h() - 1, box.accent());
            } else if (item instanceof Divider d) {
                int y = d.y() - this.scrollOffset;
                if (y < this.contentTop || y > this.contentBottom) {
                    continue;
                }
                g.fill(d.x(), y, d.x() + d.w(), y + 1, CARD_HIGHLIGHT);
            } else if (item instanceof Badge badge) {
                int y = badge.y() - this.scrollOffset;
                if (y + 13 < this.contentTop || y > this.contentBottom) {
                    continue;
                }
                Component badgeComp = Component.literal(badge.text()).withStyle(s -> s.withBold(true));
                int bw = this.font.width(badgeComp) + 10;
                int bx = badge.x() + badge.w() - bw - 4;
                this.panel(g, bx, y, bw, 13, badge.bg(), badge.fg());
                g.text(this.font, badgeComp, bx + 5, y + 3, badge.fg());
            }
        }
    }

    private void drawScrollbar(GuiGraphicsExtractor g) {
        int viewport = Math.max(10, this.contentBottom - this.contentTop);
        if (this.contentHeight <= viewport) {
            return;
        }
        int trackX = this.contentX + this.contentW + 3;
        g.fill(trackX, this.contentTop, trackX + 3, this.contentBottom, CARD_BORDER);
        int thumbH = Math.max(14, viewport * viewport / this.contentHeight);
        int maxScroll = Math.max(1, this.contentHeight - viewport);
        int thumbY = this.contentTop + (viewport - thumbH) * this.scrollOffset / maxScroll;
        g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, ACCENT);
    }

    private void drawFooterStatus(GuiGraphicsExtractor g) {
        int btnW = this.panelW >= 360 ? 84 : 68;
        int applyX = this.panelX + this.panelW - 10 - btnW - 6 - btnW;
        int maxW = applyX - this.panelX - 18;
        if (maxW < 40) {
            return;
        }
        String text;
        int color;
        if (!this.statusLine.isEmpty()) {
            text = this.statusLine;
            color = this.statusColor;
        } else if (this.dirty) {
            text = "Unsaved changes · press Apply or Done";
            color = AMBER;
        } else {
            text = "1-7 switch tabs · Scroll wheel · Esc saves & closes";
            color = SUBTLE;
        }
        g.text(this.font, Component.literal(this.font.plainSubstrByWidth(text, maxW)),
                this.panelX + 12, this.footerY + 6, color);
    }

    /** Crisp animated toggle switch with smooth knob interpolation and subtle hover sheen. */
    private static final class ToggleWidget extends AbstractWidget {
        private static final int PILL_W = 88;
        private final Font font;
        private final Consumer<Boolean> onChange;
        private boolean value;
        private float progress;
        private long lastNanos;

        ToggleWidget(int x, int y, int w, int h, Font font, Component label, boolean initial, Consumer<Boolean> onChange) {
            super(x, y, w, h, label);
            this.font = font;
            this.value = initial;
            this.progress = initial ? 1.0F : 0.0F;
            this.lastNanos = System.nanoTime();
            this.onChange = onChange;
        }

        @Override
        protected void extractWidgetRenderState(GuiGraphicsExtractor g) {
            long now = System.nanoTime();
            float dt = Math.min(0.1F, Math.max(0.0F, (now - this.lastNanos) / 1_000_000_000.0F));
            this.lastNanos = now;
            float target = this.value ? 1.0F : 0.0F;
            this.progress += (target - this.progress) * Math.min(1.0F, dt * 14.0F);

            g.text(this.font, this.getMessage(), this.getX() + 2, this.getY() + (this.height - 9) / 2,
                    this.active ? TEXT : MUTED);

            int pillW = Math.min(PILL_W, Math.max(56, this.width / 3));
            int pillH = Math.min(18, this.height);
            int pillX = this.getX() + this.width - pillW;
            int pillY = this.getY() + (this.height - pillH) / 2;
            int bg = this.value ? GREEN_BG : RED_BG;
            int border = this.value ? GREEN : RED;

            g.fill(pillX, pillY, pillX + pillW, pillY + pillH, border);
            g.fill(pillX + 1, pillY + 1, pillX + pillW - 1, pillY + pillH - 1, bg);
            if (this.isHovered()) {
                g.fill(pillX + 1, pillY + 1, pillX + pillW - 1, pillY + pillH - 1, TAB_HOVER);
            }

            String caption = this.value ? "ON" : "OFF";
            int cw = this.font.width(caption);
            int cx = this.value ? pillX + 10 : pillX + pillW - cw - 10;
            g.text(this.font, Component.literal(caption).withStyle(s -> s.withBold(true)),
                    cx, pillY + (pillH - 9) / 2, this.value ? GREEN : RED);

            int knobSize = Math.max(8, pillH - 6);
            int minX = pillX + 3;
            int maxX = pillX + pillW - knobSize - 3;
            int knobX = minX + Math.round((maxX - minX) * this.progress);
            int knobY = pillY + (pillH - knobSize) / 2;
            g.fill(knobX, knobY, knobX + knobSize, knobY + knobSize, this.value ? GREEN : RED);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            this.defaultButtonNarrationText(output);
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            if (this.active && this.visible && event.isLeftMouse() && this.isMouseOver(event.x(), event.y())) {
                this.value = !this.value;
                try {
                    var client = net.minecraft.client.Minecraft.getInstance();
                    client.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                            net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F, 1.0F));
                } catch (Throwable ignored) {
                    // sound is purely cosmetic
                }
                this.onChange.accept(this.value);
                return true;
            }
            return false;
        }
    }

    /** Crisp 1px-bordered panel with subtle clipped corner silhouette. */
    private void panel(GuiGraphicsExtractor g, int x, int y, int w, int h, int fill, int border) {
        g.fill(x, y, x + w, y + h, border);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        g.fill(x, y, x + 1, y + 1, SHELL_BG);
        g.fill(x + w - 1, y, x + w, y + 1, SHELL_BG);
        g.fill(x, y + h - 1, x + 1, y + h, SHELL_BG);
        g.fill(x + w - 1, y + h - 1, x + w, y + h, SHELL_BG);
    }
}
