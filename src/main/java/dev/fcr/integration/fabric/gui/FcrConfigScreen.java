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
import dev.fcr.integration.fabric.FcrBridge;
import dev.fcr.integration.fabric.FcrRendererControl;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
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
import java.util.function.IntConsumer;

/**
 * FCR configuration screen, registered with ModMenu (see {@link FcrModMenuApi}) and also opened
 * from the F8 keybind and the pause menu. Built only with vanilla widgets and the native Screen
 * API, with a custom-drawn dark chrome: header with engine status pill, a sidebar tab list, a
 * scrollable content column with stat cards, and Apply/Done footer actions.
 *
 * <p>Interaction model (ModMenu convention): widgets edit the in-memory config; nothing is
 * written to {@code config/fcr.properties} until Apply or Done. Native/profile changes marked
 * "needs apply" are re-applied by the Apply button (or Done). The primary-renderer toggle is
 * the exception - it goes through {@link FcrRendererControl} immediately because it writes or
 * removes the Sodium takeover companion jar, and always requires a restart. Page rebuilds are
 * deferred to {@link #tick()} so a widget callback never mutates the widget list mid-click.</p>
 */
public final class FcrConfigScreen extends Screen {
    // Theme
    private static final int PANEL = 0xEE101826;
    private static final int PANEL_BORDER = 0xFF31465F;
    private static final int CARD = 0xFF182636;
    private static final int CARD_BORDER = 0xFF2A3F59;
    private static final int ACCENT = 0xFF38BDF8;
    private static final int ACCENT_DARK = 0xFF16425E;
    private static final int TEXT = 0xFFE8EEF4;
    private static final int MUTED = 0xFF93A7BC;
    private static final int GREEN = 0xFF3FB97C;
    private static final int AMBER = 0xFFFFC24B;
    private static final int RED = 0xFFFF6B6B;

    private static final Identifier ICON = Identifier.fromNamespaceAndPath("fcr", "icon");
    private static final int ROW = 22;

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

    /** Decorative items drawn in chrome space at a recorded (unscrolled) Y inside the content column. */
    private record Card(int x, int y, int w, int h, String label, String value, String sub, int accent) {
    }

    private record HLine(int x, int y, int w) {
    }

    private record RightText(int x, int y, int w, String text, int color) {
    }

    private final @Nullable Screen parent;
    private Page page = Page.OVERVIEW;
    private String statusLine = "";
    private int statusColor = AMBER;
    private boolean dirty;
    private boolean nativeDirty;
    private boolean rebuildPending;
    private Page pendingPage;

    // Layout (recomputed in init/rebuild)
    private int panelX, panelY, panelW, panelH;
    private int contentX, contentTop, contentW, contentBottom;
    private int sidebarX, sidebarW, footerY;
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
        // Adapt to any window size / GUI scale: the panel always fits the screen, the sidebar
        // shrinks on narrow windows so the content column keeps a usable width, and the panel
        // never exceeds the screen height on very short windows.
        this.panelW = Math.min(560, Math.max(220, this.width - 12));
        this.panelH = Math.max(96, Math.min(this.height - 8, this.height - 12));
        this.panelX = Math.max(6, (this.width - this.panelW) / 2);
        this.panelY = Math.max(6, (this.height - this.panelH) / 2);
        this.sidebarX = this.panelX + 8;
        this.sidebarW = this.panelW >= 430 ? 118 : this.panelW >= 340 ? 104 : 92;
        this.contentX = this.sidebarX + this.sidebarW + 8;
        this.contentW = Math.max(90, this.panelX + this.panelW - this.contentX - 10);
        this.contentTop = this.panelY + 44;
        this.footerY = this.panelY + this.panelH - 28;
        this.contentBottom = this.footerY - 6;
    }

    @Override
    public void tick() {
        super.tick();
        if (this.pendingPage != null) {
            this.page = this.pendingPage;
            this.pendingPage = null;
            this.scrollOffset = 0;
            this.rebuild();
        } else if (this.rebuildPending) {
            this.rebuildPending = false;
            this.rebuild();
        }
    }

    private void rebuild() {
        this.clearWidgets();
        this.contentWidgets.clear();
        this.baseY.clear();
        this.baseX.clear();
        this.chromeItems.clear();
        this.layout();

        // Sidebar tabs: plain titles (no unicode glyphs that the vanilla font may lack), with
        // the row height squeezed on short windows so the last tab never hits the footer.
        int tabAvail = Math.max(16, this.footerY - this.contentTop - 4);
        int tabStep = Math.max(15, Math.min(24, tabAvail / Page.values().length));
        int tabH = Math.max(12, tabStep - 4);
        int navY = this.contentTop;
        for (Page p : Page.values()) {
            Button tab = Button.builder(Component.literal(p.title), button -> {
                if (this.page != p) {
                    this.pendingPage = p;
                }
            }).bounds(this.sidebarX + 6, navY, this.sidebarW - 6, tabH).build();
            this.addRenderableWidget(tab);
            navY += tabStep;
        }

        // Footer actions
        int applyW = 92;
        int doneW = 92;
        Button apply = Button.builder(Component.literal(this.dirty ? "Apply *" : "Apply"), button -> this.apply(false))
                .bounds(this.panelX + this.panelW - 12 - doneW - 6 - applyW, this.footerY, applyW, 20)
                .tooltip(Tooltip.create(Component.literal("Save settings and apply native/profile changes now.")))
                .build();
        this.addRenderableWidget(apply);
        this.addRenderableWidget(Button.builder(Component.literal("Done"), button -> this.apply(true))
                .bounds(this.panelX + this.panelW - 12 - doneW, this.footerY, doneW, 20)
                .build());

        // Page body (content column, scrollable)
        Cursor cursor = new Cursor(this.contentX, this.contentTop + 2);
        switch (this.page) {
            case OVERVIEW -> this.buildOverview(cursor);
            case PERFORMANCE -> this.buildPerformance(cursor);
            case CHUNK_ENGINE -> this.buildChunkEngine(cursor);
            case NATIVE_ENGINE -> this.buildNativeEngine(cursor);
            case COMPATIBILITY -> this.buildCompatibility(cursor);
            case BENCHMARK -> this.buildBenchmark(cursor);
            case ADVANCED -> this.buildAdvanced(cursor);
        }
        this.contentHeight = Math.max(0, cursor.y - (this.contentTop + 2));
        this.clampScroll();
        this.applyScroll();
    }

    /** Saves pending edits; optionally closes the screen. Native changes are re-applied. */
    private void apply(boolean close) {
        boolean wasNativeDirty = this.nativeDirty;
        if (this.dirty) {
            FcrConfig config = FcrRuntime.config();
            config.save();
            this.dirty = false;
            this.nativeDirty = false;
            if (wasNativeDirty) {
                FcrBridge.reloadNative();
            }
            this.setStatus("Saved. " + NativeEngine.describe(), GREEN);
            if (!close) {
                this.rebuildPending = true;
            }
        }
        if (close) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    @Override
    public void onClose() {
        // Escape behaves like Done: pending edits are saved, never silently lost.
        if (this.dirty) {
            FcrConfig config = FcrRuntime.config();
            config.save();
            if (this.nativeDirty) {
                FcrBridge.reloadNative();
            }
            this.dirty = false;
            this.nativeDirty = false;
        }
        this.minecraft.gui.setScreen(this.parent);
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
        this.setStatus(reason + " — press Apply or Done", AMBER);
        // Refresh the Apply button label without a full rebuild.
        for (var child : this.children()) {
            if (child instanceof Button button && button.getMessage().getString().startsWith("Apply")) {
                button.setMessage(Component.literal("Apply *"));
            }
        }
    }

    // ---------------------------------------------------------------- pages

    private void buildOverview(Cursor c) {
        FrameStats stats = FcrRuntime.frameStats();
        GcStats.Snapshot gc = FcrRuntime.gcStats().snapshot();
        Counters counters = FcrRuntime.counters();
        CpuSampler cpu = FcrRuntime.cpuSampler();
        ModuleRegistry registry = FcrRuntime.registry();
        int activeModules = 0;
        if (registry != null) {
            for (OptimizationModule module : OptimizationModule.values()) {
                if (registry.active(module)) {
                    activeModules++;
                }
            }
        }

        // Stat cards: 3 across on wide content, 2 on medium, stacked on narrow windows.
        int gap = 6;
        int cardH = 34;
        int cols = c.w >= 300 ? 3 : c.w >= 200 ? 2 : 1;
        int cardW = (c.w - gap * (cols - 1)) / cols;
        java.util.List<Card> cards = java.util.List.of(
                new Card(0, 0, cardW, cardH, "FPS (avg / 1% low)",
                        String.format(Locale.ROOT, "%.0f", stats.averageFps()),
                        String.format(Locale.ROOT, "1%% low %.0f", stats.lowOnePercentFps()), ACCENT),
                new Card(0, 0, cardW, cardH, "Frame time",
                        String.format(Locale.ROOT, "%.2f ms", stats.averageFrameMs()),
                        String.format(Locale.ROOT, "heap %.0f/%.0f MB", gc.heapUsedBytes() / 1048576.0, gc.heapMaxBytes() / 1048576.0),
                        0xFF818CF8),
                new Card(0, 0, cardW, cardH, "Modules active",
                        activeModules + " / " + OptimizationModule.values().length,
                        "GC " + gc.gcCount() + " runs, " + gc.gcTimeMs() + " ms", GREEN));
        int rows = 0;
        for (int i = 0; i < cards.size(); i++) {
            int col = i % cols;
            int row = i / cols;
            Card src = cards.get(i);
            this.chromeItems.add(new Card(c.x + col * (cardW + gap), c.y + row * (cardH + gap),
                    cardW, cardH, src.label(), src.value(), src.sub(), src.accent()));
            rows = Math.max(rows, row + 1);
        }
        c.y += rows * (cardH + gap) + 2;

        c.heading("ENGINE");
        OwnershipDecision ownership = FcrRuntime.ownership();
        String engine = NativeEngine.loaded()
                ? "Native Rust loaded (ABI " + NativeEngine.abiVersion() + "), workers "
                        + NativeEngine.activeWorkers() + "/" + NativeEngine.maxWorkers()
                : "Java fallback — " + NativeEngine.detail();
        String primary = ownership == null ? "Primary renderer: not initialised"
                : ownership.fcrActive() ? "Primary renderer: ON — FCr owns terrain rendering"
                        : ownership.requestedPrimary()
                                ? "Primary renderer: OFF (toggle ON — ownership refused, see reason)"
                                : "Primary renderer: OFF (default)";
        // Always show the exact ownership decision so a refused takeover is visible in the GUI,
        // not only in the log (e.g. a required module left disabled, or the native renderer
        // missing). Switching the toggle ON now auto-enables the required modules.
        String primaryDetail = ownership == null ? "" : "\nOwnership: " + ownership.detail();
        String cpuLine = cpu.available()
                ? String.format(Locale.ROOT, "Process CPU time: %.1f s", cpu.processCpuNanos() / 1_000_000_000.0)
                : "Process CPU time: not exposed by this platform";
        c.info("Profile: " + FcrRuntime.config().profile().displayName() + "\n"
                + engine + "\n"
                + primary + primaryDetail + "\n"
                + cpuLine + "\n"
                + String.format(Locale.ROOT, "Chunk queue: %d added, %d polled, %d dropped",
                        counters.get(Counter.TASKS_ADDED), counters.get(Counter.TASKS_POLLED), counters.get(Counter.TASKS_CANCELLED_DROPPED)) + "\n"
                + String.format(Locale.ROOT, "Compiles: %d (%.2f ms avg)",
                        counters.get(Counter.COMPILE_TASKS),
                        counters.get(Counter.COMPILE_TASKS) > 0
                                ? counters.get(Counter.COMPILE_NANOS) / (double) counters.get(Counter.COMPILE_TASKS) / 1_000_000.0 : 0.0)
                + "\nTip: open this screen from ModMenu, F8, or the pause menu. Scroll with the mouse wheel.");
        c.button(c.w, "Refresh stats", button -> this.rebuildPending = true,
                "Re-read FPS, heap, GC and engine counters.");
    }

    private void buildPerformance(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        c.heading("PERFORMANCE PROFILE");
        c.info("Profiles change CPU use, not results. Chunk order and visibility stay identical.\n"
                + "Balanced: adaptive — half of the CPU threads for native batches.\n"
                + "Maximum Speed: all allowed native threads for chunk preparation.\n"
                + "Maximum Efficiency: native work stays on the calling thread.");
        c.info(profileDescription(config));
        CycleButton<PerformanceProfile> profile = CycleButton.builder(
                        (PerformanceProfile value) -> Component.literal(value.displayName()), config.profile())
                .withValues(PerformanceProfile.values())
                .create(c.x, c.y, c.w, 20, Component.literal("Performance profile"), (button, value) -> {
                    config.setProfile(value);
                    this.markDirty("Profile set to " + value.displayName(), true);
                    // Deferred rebuild re-lays out the (height-changing) description text.
                    this.rebuildPending = true;
                });
        this.register(profile);
        c.y += 26;
        c.info("The profile applies instantly together with the native settings — press Apply "
                + "(or Done) in the footer; no restart is needed unless the native primary "
                + "renderer is active, in which case FCR asks for a restart instead.");
    }

    private static String profileDescription(FcrConfig config) {
        return config.profile().description() + "\n"
                + "Native worker budget on this PC: " + config.effectiveNativeThreads(Runtime.getRuntime().availableProcessors())
                + " (CPU threads available: " + Runtime.getRuntime().availableProcessors() + ")";
    }

    private void buildChunkEngine(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        ModuleRegistry registry = FcrRuntime.registry();
        c.heading("OPTIMIZATION MODULES");
        c.info("Each module can be switched independently. Changes apply after a restart; a module "
                + "disabled here or by another renderer keeps the vanilla code path. The badge on the "
                + "right shows the live state in this session.");
        for (OptimizationModule module : OptimizationModule.values()) {
            ModuleState state = registry == null ? null : registry.state(module);
            String badge = "";
            int color = MUTED;
            if (state != null) {
                switch (state) {
                    case ENABLED -> {
                        badge = "ACTIVE";
                        color = GREEN;
                    }
                    case DISABLED_ERROR -> {
                        badge = "ERROR";
                        color = RED;
                    }
                    case DISABLED_FOREIGN_RENDERER -> {
                        badge = "FOREIGN";
                        color = AMBER;
                    }
                    case DISABLED_CONFLICT -> {
                        badge = "CONFLICT";
                        color = AMBER;
                    }
                    case DISABLED_BY_CONFIG -> badge = "OFF";
                }
            }
            if (!badge.isEmpty()) {
                this.chromeItems.add(new RightText(c.x, c.y + 3, c.w, badge, color));
            }
            // Reserve the badge width so the checkbox label can never run under it.
            this.checkbox(c, module.displayName(), config.moduleEnabled(module), module.description(),
                    badge.isEmpty() ? 0 : 72,
                    selected -> {
                        config.setBoolean(module.configKey(), selected);
                        this.markDirty(module.displayName() + (selected ? "on" : "off") + " — restart to apply", false);
                    });
        }
    }

    private void buildNativeEngine(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        c.heading("NATIVE RUST ENGINE");
        String state = NativeEngine.loaded()
                ? "Status: LOADED — " + NativeEngine.detail()
                        + "\nWorkers active/max: " + NativeEngine.activeWorkers() + " / " + NativeEngine.maxWorkers()
                        + "\nSections processed: " + NativeEngine.completedSections() + " in " + NativeEngine.completedBatches() + " calls"
                        + "\nNative scratch memory: " + NativeEngine.nativeBytes() / 1024L + " KiB"
                        + "\nJava fallback stays ready and is used automatically on any native failure."
                : "Status: JAVA FALLBACK — " + NativeEngine.detail()
                        + "\nThe Java bitmask engine is active and gives identical results.";
        c.info(state);
        this.checkbox(c, "Use native Rust engine", config.nativeEnabled(),
                "Runs section visibility and (in primary mode) meshing/rendering in the bundled native library. Falls back safely on failure.",
                selected -> {
                    config.setBoolean("native.enabled", selected);
                    this.markDirty("Native engine " + (selected ? "on" : "off"), true);
                });
        int cores = Runtime.getRuntime().availableProcessors();
        this.slider(c, "Max native threads (0 = auto)", 0, Math.max(2, cores * 2), config.nativeMaxThreads(),
                value -> {
                    config.setInt("native.maxThreads", value);
                    this.markDirty("Max native threads " + value, true);
                });
        this.slider(c, "Native batch size", 1, 64, config.nativeBatchSize(),
                value -> {
                    config.setInt("native.batchSize", value);
                    this.markDirty("Batch size " + value, true);
                });
        c.info("Thread count never exceeds min(profile budget, maxThreads, 64). Press Apply to "
                + "re-apply without restarting — unless the native primary renderer is active, "
                + "which requires a restart instead.");
    }

    private void buildCompatibility(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        RendererCapabilities caps = FcrRuntime.capabilities();
        OwnershipDecision ownership = FcrRuntime.ownership();
        ModuleRegistry registry = FcrRuntime.registry();

        c.heading("PRIMARY RENDERER");
        ToggleWidget primaryToggle = new ToggleWidget(c.x, c.y, c.w, 22, this.font,
                Component.literal("Use FCr as Primary Renderer"), config.primaryRenderer(), value -> {
            String message = FcrRendererControl.setPrimaryRenderer(value);
            this.setStatus(message, AMBER);
        });
        primaryToggle.setTooltip(Tooltip.create(Component.literal(
                "ON: FCr owns terrain rendering after a restart (Sodium overlap bypassed via companion mod). "
                        + "OFF: the previous renderer keeps ownership. Switching applies after a restart.")));
        this.register(primaryToggle);
        c.y += 28;
        c.info("OFF (default): the previously selected renderer keeps ownership; FCR skips only "
                + "colliding modules. ON: FCR verifies the ABI 3 native renderer, required modules "
                + "and a verified Sodium/Embeddium takeover, then owns terrain compilation, "
                + "scheduling, extraction, visibility, section copy and frustum allocation. "
                + "Changing this always requires a restart and never switches mid-session.");

        c.heading("CURRENT STATE");
        StringBuilder text = new StringBuilder();
        if (caps == null || ownership == null) {
            text.append("Not initialised yet.\n");
        } else {
            text.append("Toggle: ").append(ownership.requestedPrimary() ? "ON" : "OFF")
                    .append(" (restart to apply)\n");
            text.append("Active renderer: ").append(ownership.activeRendererId()).append('\n');
            text.append("FCr primary ownership: ").append(ownership.fcrActive() ? "ACTIVE" : "OFF").append('\n');
            text.append("Previous renderer: ").append(ownership.previousRendererId()).append('\n');
            String restart = FcrRuntime.pendingRestartReason();
            if (restart != null || ownership.restartRequired()) {
                text.append("Restart required: ").append(restart == null ? ownership.detail() : restart).append('\n');
            }
            text.append("Adapters: ").append(caps.activeAdapters().isEmpty() ? "none" : String.join(", ", caps.activeAdapters())).append('\n');
            text.append("Owned capabilities: ").append(ownership.describeOwners()).append('\n');
            text.append("Decision: ").append(ownership.detail()).append('\n');
            for (String note : ownership.notes()) {
                text.append("Takeover: ").append(note).append('\n');
            }
            text.append("Adapter errors: ").append(caps.adapterErrors().isEmpty() ? "none" : String.join("; ", caps.adapterErrors()));
        }
        c.info(text.toString().trim());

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
                c.heading("INACTIVE MODULES");
                c.info(inactive.toString().trim());
            }
        }
    }

    private void buildBenchmark(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        c.heading("BENCHMARK RECORDER");
        String statusText = (FcrRuntime.recorder().isActive()
                ? "Recording: ON → " + FcrRuntime.recorder().path()
                : "Recording: off. Start writes a CSV to config/fcr/benchmarks/.")
                + "\nColumns: FPS, 1% low, heap, GC, compile ms, prep P50/P95/P99, throughput, CPU %, "
                + "CPU ms/chunk, queue P50/P95, native memory. GPU upload time is -1 (not separately measured).";
        c.info(statusText);
        int half = (c.w - 6) / 2;
        Button start = Button.builder(Component.literal("Start recording"), button -> {
            Path file = FcrBridge.startBenchmarkRecording();
            this.rebuildPending = true;
            this.setStatus(file == null ? "Could not start recording — see the log" : "Recording to " + file.getFileName(), GREEN);
        }).bounds(c.x, c.y, half, 20).build();
        this.register(start);
        Button stop = Button.builder(Component.literal("Stop + save CSV"), button -> {
            Path file = FcrBridge.stopBenchmarkRecording();
            this.rebuildPending = true;
            this.setStatus(file == null ? "Nothing was recording" : "Saved " + file.getFileName(), GREEN);
        }).bounds(c.x + half + 6, c.y, half, 20).build();
        this.register(stop);
        c.y += 26;
        this.slider(c, "Auto duration (seconds)", 5, 300, config.benchmarkDurationSeconds(),
                value -> {
                    config.setInt("benchmark.durationSeconds", value);
                    this.markDirty("Auto duration " + value + " s", false);
                });
        this.slider(c, "Frames per CSV row", 1, 60, config.benchmarkSampleFrames(),
                value -> {
                    config.setInt("benchmark.sampleFrames", value);
                    this.markDirty("Frames per row " + value, false);
                });
    }

    private void buildAdvanced(Cursor c) {
        FcrConfig config = FcrRuntime.config();
        Counters counters = FcrRuntime.counters();
        c.heading("DIAGNOSTICS");
        String path = config.path() == null ? "(memory only)" : config.path().toString();
        c.info("Config: " + path + "\n"
                + "Native: " + NativeEngine.status() + " — " + NativeEngine.detail() + "\n"
                + String.format(Locale.ROOT, "Hook errors: %d | native visibility: %d | native fallbacks: %d",
                        counters.get(Counter.HOOK_ERRORS), counters.get(Counter.NATIVE_VISIBILITY), counters.get(Counter.NATIVE_FALLBACKS)));
        c.button(c.w, "Refresh diagnostics", button -> this.rebuildPending = true,
                "Re-read counters and native status.");

        c.heading("COMPATIBILITY & FALLBACK");
        this.checkbox(c, "Respect other renderers", config.respectOtherRenderers(),
                "Skip only the modules that collide with another renderer's capabilities. Restart to apply.",
                selected -> {
                    config.setBoolean("compatibility.respectOtherRenderers", selected);
                    this.markDirty("Respect other renderers " + (selected ? "on" : "off"), false);
                });
        this.checkbox(c, "Safe fallback on module errors", config.safeFallback(),
                "If a hook throws, switch off only that module and keep the vanilla path.",
                selected -> {
                    config.setBoolean("compatibility.safeFallback", selected);
                    this.markDirty("Safe fallback " + (selected ? "on" : "off"), false);
                });
        this.checkbox(c, "Log module states at startup", config.debugLogModuleStates(),
                "Print every module's state and reason to the log at startup.",
                selected -> {
                    config.setBoolean("debug.logModuleStates", selected);
                    this.markDirty("Startup module logging " + (selected ? "on" : "off"), false);
                });

        c.heading("SCHEDULER & MEMORY");
        this.slider(c, "Recompile quota", 0, 16, config.recompileQuota(),
                value -> {
                    config.setInt("scheduler.recompileQuota", value);
                    this.markDirty("Recompile quota " + value + " — restart to apply", false);
                });
        this.slider(c, "Upload park (µs)", 1, 500, config.spinParkMicros(),
                value -> {
                    config.setInt("scheduler.spinParkMicros", value);
                    this.markDirty("Upload park " + value + " µs", false);
                });
        this.slider(c, "Snapshot cache size", 1, 64, config.snapshotCacheSize(),
                value -> {
                    config.setInt("memory.snapshotCacheSize", value);
                    this.markDirty("Snapshot cache " + value + " — restart to apply", false);
                });
    }

    // ---------------------------------------------------------------- content helpers

    /** Mutable layout cursor for one page body. */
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
                    Component.literal(text).withStyle(style -> style.withColor(ACCENT)), font).setMaxWidth(this.w);
            widget.setX(this.x);
            widget.setY(this.y);
            register(widget);
            this.y += widget.getHeight() + 2;
            chromeItems.add(new HLine(this.x, this.y, this.w));
            this.y += 7;
        }

        MultiLineTextWidget info(String text) {
            MultiLineTextWidget widget = new MultiLineTextWidget(Component.literal(text), font).setMaxWidth(this.w);
            widget.setX(this.x);
            widget.setY(this.y);
            register(widget);
            this.y += widget.getHeight() + 8;
            return widget;
        }

        void button(int width, String label, Button.OnPress onPress, String tooltip) {
            Button button = Button.builder(Component.literal(label), onPress)
                    .bounds(this.x, this.y, width, 20)
                    .tooltip(Tooltip.create(Component.literal(tooltip)))
                    .build();
            register(button);
            this.y += 26;
        }
    }

    private void checkbox(Cursor c, String label, boolean selected, String tooltip,
                          java.util.function.Consumer<Boolean> onChange) {
        this.checkbox(c, label, selected, tooltip, 0, onChange);
    }

    private void checkbox(Cursor c, String label, boolean selected, String tooltip, int reserveRight,
                          java.util.function.Consumer<Boolean> onChange) {
        Checkbox box = Checkbox.builder(Component.literal(label), this.font)
                .pos(c.x, c.y)
                .selected(selected)
                .maxWidth(Math.max(60, c.w - reserveRight))
                .tooltip(Tooltip.create(Component.literal(tooltip)))
                .onValueChange((checkbox, value) -> onChange.accept(value))
                .build();
        this.register(box);
        c.y += ROW;
    }

    private void slider(Cursor c, String label, int min, int max, int current, IntConsumer onChange) {
        int span = Math.max(1, max - min);
        double initial = Math.max(0.0, Math.min(1.0, (current - min) / (double) span));
        AbstractSliderButton slider = new AbstractSliderButton(c.x, c.y, c.w, 20, Component.literal(label), initial) {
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
        this.register(slider);
        c.y += ROW + 2;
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
            Integer base = this.baseY.get(widget);
            if (base != null) {
                widget.setY(base - this.scrollOffset);
            }
            // Restore X too, so a content widget can never drift to the screen corner (0,0).
            Integer baseWidgetX = this.baseX.get(widget);
            if (baseWidgetX != null && widget.getX() != baseWidgetX) {
                widget.setX(baseWidgetX);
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
        // GLFW key codes: PAGE_UP = 266, PAGE_DOWN = 267 (blaze3d InputConstants has no aliases).
        int key = event.key();
        if (key == 266) {
            this.scrollBy(-60);
            return true;
        }
        if (key == 267) {
            this.scrollBy(60);
            return true;
        }
        return super.keyPressed(event);
    }

    // ---------------------------------------------------------------- rendering

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        // NOTE: do not call extractBackground() here — Screen.extractRenderStateWithTooltipAndSubtitles
        // already extracted the blurred background for this frame; a second call throws
        // "Can only blur once per frame".
        this.drawChrome(graphics);

        // Scrollable content: decorative items first (clipped), then content widgets.
        graphics.enableScissor(this.contentX - 2, this.contentTop, this.contentX + this.contentW + 2, this.contentBottom);
        this.drawChromeItems(graphics);
        for (AbstractWidget widget : this.contentWidgets) {
            widget.extractRenderState(graphics);
        }
        graphics.disableScissor();

        // Fixed chrome widgets (sidebar tabs, footer buttons) on top, unclipped.
        for (var child : this.children()) {
            if (child instanceof Renderable renderable && !this.contentWidgets.contains(child)) {
                renderable.extractRenderState(graphics);
            }
        }

        this.drawScrollbar(graphics);
        this.drawFooterStatus(graphics);
    }

    private void drawChrome(GuiGraphicsExtractor g) {
        // Uniform dim over the whole screen first: whatever the parent screen (e.g. ModMenu)
        // left in the margins around our panel must not peek through as stray dark blocks in
        // the corners.
        g.fill(0, 0, this.width, this.height, 0xC0050810);
        // Outer panel
        this.panel(g, this.panelX, this.panelY, this.panelW, this.panelH, PANEL, PANEL_BORDER);
        // Header band
        int headerH = 34;
        this.panel(g, this.panelX + 2, this.panelY + 2, this.panelW - 4, headerH, 0xFF16222F, PANEL_BORDER);
        g.fillGradient(this.panelX + 2, this.panelY + 2 + headerH, this.panelX + this.panelW - 2, this.panelY + 2 + headerH + 2, ACCENT, 0xFF818CF8);
        // Mod icon
        g.blit(ICON, this.panelX + 10, this.panelY + 8, 0, 0, 22, 22, 128, 128);

        // Engine status pill (right side of header); short form on narrow panels so the title
        // and pill can never collide at small window widths / large GUI scales.
        boolean loaded = NativeEngine.loaded();
        String pill = this.panelW >= 400
                ? (loaded ? "● Native ABI " + NativeEngine.abiVersion() : "● Java fallback")
                : (loaded ? "● Native" : "● Java");
        int pillColor = loaded ? GREEN : AMBER;
        int pillTextW = this.font.width(pill);
        int pillW = pillTextW + 16;
        int pillX = this.panelX + this.panelW - 12 - pillW;
        int pillY = this.panelY + 9;

        // Title, truncated to whatever fits left of the pill.
        g.text(this.font, Component.literal("FCR").withStyle(style -> style.withBold(true)),
                this.panelX + 40, this.panelY + 8, TEXT);
        int title2X = this.panelX + 40 + this.font.width("FCR ") + 2;
        int title2Max = pillX - title2X - 6;
        if (title2Max > 24) {
            String title2 = this.font.plainSubstrByWidth("Fast Chunk Renderer", title2Max);
            g.text(this.font, Component.literal(title2).withStyle(style -> style.withColor(MUTED)),
                    title2X, this.panelY + 8, MUTED);
        }
        int subMax = pillX - (this.panelX + 40) - 6;
        if (subMax > 24) {
            String sub = this.font.plainSubstrByWidth("Rust terrain engine · Minecraft 26.4.1", subMax);
            g.text(this.font, Component.literal(sub).withStyle(style -> style.withColor(MUTED)),
                    this.panelX + 40, this.panelY + 20, MUTED);
        }

        this.panel(g, pillX, pillY, pillW, 16, 0xFF0E1B14, pillColor);
        g.text(this.font, Component.literal(pill).withStyle(style -> style.withColor(pillColor)), pillX + 8, pillY + 4, pillColor);

        // Sidebar panel + selection indicator (same adaptive step/height as the tab buttons)
        this.panel(g, this.sidebarX - 4, this.contentTop - 4, this.sidebarW + 8, this.footerY - this.contentTop + 24, PANEL, PANEL_BORDER);
        int tabAvail = Math.max(16, this.footerY - this.contentTop - 4);
        int tabStep = Math.max(15, Math.min(24, tabAvail / Page.values().length));
        int tabH = Math.max(12, tabStep - 4);
        int tabY = this.contentTop;
        for (Page p : Page.values()) {
            if (p == this.page) {
                g.fill(this.sidebarX, tabY, this.sidebarX + 3, tabY + tabH, ACCENT);
                this.panel(g, this.sidebarX + 6, tabY, this.sidebarW - 6, tabH, ACCENT_DARK, ACCENT);
            }
            tabY += tabStep;
        }
        // Content panel
        this.panel(g, this.contentX - 6, this.contentTop - 4, this.contentW + 12, this.footerY - this.contentTop + 4, PANEL, PANEL_BORDER);
    }

    private void drawChromeItems(GuiGraphicsExtractor g) {
        for (Object item : this.chromeItems) {
            if (item instanceof Card card) {
                int y = card.y() - this.scrollOffset;
                if (y + card.h() < this.contentTop || y > this.contentBottom) {
                    continue;
                }
                this.panel(g, card.x(), y, card.w(), card.h(), CARD, CARD_BORDER);
                g.fill(card.x(), y, card.x() + card.w(), y + 2, card.accent());
                int textMax = Math.max(16, card.w() - 12);
                g.text(this.font, Component.literal(this.font.plainSubstrByWidth(card.label(), textMax)).withStyle(style -> style.withColor(MUTED)), card.x() + 6, y + 5, MUTED);
                g.text(this.font, Component.literal(this.font.plainSubstrByWidth(card.value(), textMax)).withStyle(style -> style.withBold(true)), card.x() + 6, y + 14, TEXT);
                g.text(this.font, Component.literal(this.font.plainSubstrByWidth(card.sub(), textMax)).withStyle(style -> style.withColor(MUTED)), card.x() + 6, y + 24, MUTED);
            } else if (item instanceof HLine line) {
                int y = line.y() - this.scrollOffset;
                if (y < this.contentTop || y > this.contentBottom) {
                    continue;
                }
                g.fill(line.x(), y, line.x() + line.w(), y + 1, CARD_BORDER);
            } else if (item instanceof RightText text) {
                int y = text.y() - this.scrollOffset;
                if (y < this.contentTop || y > this.contentBottom) {
                    continue;
                }
                int tx = text.x() + text.w() - this.font.width(text.text());
                g.text(this.font, Component.literal(text.text()).withStyle(style -> style.withColor(text.color())), tx, y, text.color());
            }
        }
    }

    private void drawScrollbar(GuiGraphicsExtractor g) {
        int viewport = Math.max(10, this.contentBottom - this.contentTop);
        if (this.contentHeight <= viewport) {
            return;
        }
        int trackX = this.contentX + this.contentW + 4;
        int trackH = viewport;
        g.fill(trackX, this.contentTop, trackX + 3, this.contentTop + trackH, CARD_BORDER);
        int thumbH = Math.max(12, trackH * viewport / this.contentHeight);
        int maxScroll = Math.max(1, this.contentHeight - viewport);
        int thumbY = this.contentTop + (trackH - thumbH) * this.scrollOffset / maxScroll;
        g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, ACCENT);
    }

    /**
     * Single footer line on the same row as the Apply/Done buttons, strictly left of them and
     * truncated to the available width — it can never run underneath the buttons or the sidebar
     * tabs at any window size. Priority: status message, then the unsaved-changes note, then a
     * short hint.
     */
    private void drawFooterStatus(GuiGraphicsExtractor g) {
        int applyX = this.panelX + this.panelW - 12 - 92 - 6 - 92;
        int maxW = applyX - this.panelX - 20;
        if (maxW < 36) {
            return;
        }
        String text;
        int color;
        if (!this.statusLine.isEmpty()) {
            text = this.statusLine;
            color = this.statusColor;
        } else if (this.dirty) {
            text = "Unsaved changes — Apply or Done";
            color = AMBER;
        } else {
            text = "Esc = Done · wheel scrolls";
            color = MUTED;
        }
        String clipped = this.font.plainSubstrByWidth(text, maxW);
        g.text(this.font, Component.literal(clipped).withStyle(style -> style.withColor(color)),
                this.panelX + 12, this.footerY + 6, color);
    }

    /**
     * Pill switch widget (green ON with the knob left, soft-red OFF with the knob right, like
     * mobile toggle switches). Holds its own value; the callback fires on click only.
     */
    private static final class ToggleWidget extends AbstractWidget {
        private static final int PILL_W = 104;
        private static final int PILL_ON = 0xFF4FAE7A;
        private static final int PILL_OFF = 0xFFE05260;
        private static final int KNOB_LIGHT = 0xFFF2F5F8;
        private static final int KNOB_SHADE = 0xFFB9C4D0;

        private final net.minecraft.client.gui.Font font;
        private final java.util.function.Consumer<Boolean> onChange;
        private boolean value;

        ToggleWidget(int x, int y, int w, int h, net.minecraft.client.gui.Font font,
                     Component label, boolean initial, java.util.function.Consumer<Boolean> onChange) {
            super(x, y, w, h, label);
            this.font = font;
            this.value = initial;
            this.onChange = onChange;
        }

        @Override
        protected void extractWidgetRenderState(GuiGraphicsExtractor g) {
            int textColor = this.active ? TEXT : MUTED;
            g.text(this.font, this.getMessage(), this.getX() + 2, this.getY() + (this.height - 9) / 2, textColor);

            int pillW = Math.min(PILL_W, Math.max(64, this.width / 3));
            int pillH = Math.min(18, this.height);
            int pillX = this.getX() + this.width - pillW;
            int pillY = this.getY() + (this.height - pillH) / 2;
            int pillColor = this.value ? PILL_ON : PILL_OFF;
            // Pill body (border + fill + hover sheen)
            g.fill(pillX, pillY, pillX + pillW, pillY + pillH, 0xFF0B1526);
            g.fill(pillX + 1, pillY + 1, pillX + pillW - 1, pillY + pillH - 1, pillColor);
            if (this.isHovered()) {
                g.fill(pillX + 1, pillY + 1, pillX + pillW - 1, pillY + pillH - 1, 0x33FFFFFF);
            }
            // ON/OFF caption opposite the knob
            String caption = this.value ? "ON" : "OFF";
            int captionW = this.font.width(caption);
            int captionX = this.value ? pillX + pillW - 12 - captionW : pillX + 12;
            g.text(this.font, Component.literal(caption).withStyle(style -> style.withBold(true)),
                    captionX, pillY + (pillH - 9) / 2, 0xFFFFFFFF);
            // Silver knob disc (knob left when ON, right when OFF)
            int r = Math.max(4, (pillH - 4) / 2);
            int knobCx = this.value ? pillX + r + 3 : pillX + pillW - r - 3;
            int knobCy = pillY + pillH / 2;
            disc(g, knobCx, knobCy, r, KNOB_SHADE);
            disc(g, knobCx, knobCy - 1, r - 1, KNOB_LIGHT);
        }

        private static void disc(GuiGraphicsExtractor g, int cx, int cy, int r, int color) {
            for (int dy = -r; dy <= r; dy++) {
                int half = (int) Math.sqrt(Math.max(0, r * r - dy * dy));
                g.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, color);
            }
        }

        @Override
        protected void updateWidgetNarration(net.minecraft.client.gui.narration.NarrationElementOutput output) {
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
                    // click sound is decoration only
                }
                this.onChange.accept(this.value);
                return true;
            }
            return false;
        }
    }

    /** Rounded-corner-ish panel: border rect behind a slightly inset fill. */
    private void panel(GuiGraphicsExtractor g, int x, int y, int w, int h, int fill, int border) {
        g.fill(x, y, x + w, y + h, border);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        // Cut corners for a softer silhouette
        g.fill(x, y, x + 2, y + 1, PANEL);
        g.fill(x + w - 2, y, x + w, y + 1, PANEL);
        g.fill(x, y + h - 1, x + 2, y + h, PANEL);
        g.fill(x + w - 2, y + h - 1, x + w, y + h, PANEL);
    }
}
