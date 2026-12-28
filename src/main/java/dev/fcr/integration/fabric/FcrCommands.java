package dev.fcr.integration.fabric;

import com.mojang.brigadier.CommandDispatcher;
import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.compatibility.fallback.ModuleRegistry;
import dev.fcr.compatibility.nativebridge.NativeEngine;
import dev.fcr.compatibility.ownership.OwnershipDecision;
import dev.fcr.config.FcrConfig;
import dev.fcr.integration.fabric.gui.FcrConfigScreen;
import dev.fcr.core.optimization.ModuleState;
import dev.fcr.core.optimization.OptimizationModule;
import dev.fcr.core.profiling.Counter;
import dev.fcr.core.profiling.Counters;
import dev.fcr.core.profiling.FrameStats;
import dev.fcr.core.profiling.GcStats;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.Locale;

/** Client-side {@code /fcr} command: module status, live stats and benchmark recording. */
public final class FcrCommands {
    private FcrCommands() {
    }

    public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommands.literal("fcr")
                .then(ClientCommands.literal("status").executes(FcrCommands::status))
                .then(ClientCommands.literal("stats").executes(FcrCommands::stats))
                .then(ClientCommands.literal("gui").executes(FcrCommands::gui))
                .then(ClientCommands.literal("bench")
                        .then(ClientCommands.literal("start").executes(FcrCommands::benchStart))
                        .then(ClientCommands.literal("stop").executes(FcrCommands::benchStop))));
    }

    private static int status(com.mojang.brigadier.context.CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        ModuleRegistry registry = FcrRuntime.registry();
        if (registry == null) {
            source.sendFeedback(Component.literal("FCR is not initialised yet."));
            return 0;
        }
        RendererCapabilities capabilities = FcrRuntime.capabilities();
        source.sendFeedback(Component.literal("FCR status"));
        if (capabilities != null) {
            source.sendFeedback(Component.literal(" " + capabilities.describe()));
            for (String error : capabilities.adapterErrors()) {
                source.sendFeedback(Component.literal(" adapter error: " + error));
            }
        }
        OwnershipDecision ownership = FcrRuntime.ownership();
        if (ownership != null) {
            source.sendFeedback(Component.literal(" primary renderer: " + (ownership.requestedPrimary() ? "ON" : "OFF")
                    + " (active renderer: " + ownership.activeRendererId() + ", FCr ownership: "
                    + (ownership.fcrActive() ? "active" : "off") + ")"));
            source.sendFeedback(Component.literal(" owned capabilities: " + ownership.describeOwners()));
            source.sendFeedback(Component.literal(" " + ownership.detail()));
            for (String note : ownership.notes()) {
                source.sendFeedback(Component.literal(" takeover: " + note));
            }
            String restart = FcrRuntime.pendingRestartReason();
            if (restart != null || ownership.restartRequired()) {
                source.sendFeedback(Component.literal(" restart required: " + (restart == null ? ownership.detail() : restart)));
            }
        }
        source.sendFeedback(Component.literal(" " + NativeEngine.describe()));
        for (OptimizationModule module : OptimizationModule.values()) {
            ModuleState state = registry.state(module);
            source.sendFeedback(Component.literal(" " + module.configKey() + ": " + state + " - " + registry.reason(module)));
        }
        FcrConfig config = FcrRuntime.config();
        Path path = config.path();
        source.sendFeedback(Component.literal(" config: " + (path == null ? "(memory only)" : path.toString())));
        return 1;
    }

    private static int stats(com.mojang.brigadier.context.CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        FrameStats stats = FcrRuntime.frameStats();
        Counters counters = FcrRuntime.counters();
        GcStats.Snapshot gc = FcrRuntime.gcStats().snapshot();
        long compiles = counters.get(Counter.COMPILE_TASKS);
        double compileAvgMs = compiles > 0 ? counters.get(Counter.COMPILE_NANOS) / (double) compiles / 1_000_000.0 : 0.0;
        source.sendFeedback(Component.literal("FCR stats"));
        source.sendFeedback(Component.literal(String.format(Locale.ROOT,
                " frames: %d samples, avg %.1f FPS, 1%% low %.1f FPS, avg %.2f ms, max %.2f ms",
                stats.sampleCount(), stats.averageFps(), stats.lowOnePercentFps(), stats.averageFrameMs(), stats.maxFrameMs())));
        source.sendFeedback(Component.literal(String.format(Locale.ROOT,
                " heap: %.1f / %.1f MB, GC %d collections, %d ms",
                gc.heapUsedBytes() / (1024.0 * 1024.0), gc.heapMaxBytes() / (1024.0 * 1024.0), gc.gcCount(), gc.gcTimeMs())));
        source.sendFeedback(Component.literal(String.format(Locale.ROOT,
                " chunk tasks: added %d, polled %d, cancelled dropped %d",
                counters.get(Counter.TASKS_ADDED), counters.get(Counter.TASKS_POLLED), counters.get(Counter.TASKS_CANCELLED_DROPPED))));
        source.sendFeedback(Component.literal(String.format(Locale.ROOT,
                " compiles: %d (avg %.3f ms), recompile picks %d",
                compiles, compileAvgMs, counters.get(Counter.RECOMPILE_TASKS))));
        source.sendFeedback(Component.literal(String.format(Locale.ROOT,
                " visibility: resolves %d, fallbacks %d, frustum reuses %d",
                counters.get(Counter.VISGRAPH_RESOLVES), counters.get(Counter.VISGRAPH_FALLBACKS), counters.get(Counter.FRUSTUM_REUSED))));
        source.sendFeedback(Component.literal(String.format(Locale.ROOT,
                " memory: snapshots reused %d, copies %d; spin parks %d; hook errors %d",
                counters.get(Counter.SNAPSHOT_REUSED), counters.get(Counter.SNAPSHOT_COPIES),
                counters.get(Counter.SPIN_PARKS), counters.get(Counter.HOOK_ERRORS))));
        source.sendFeedback(Component.literal(" native: " + NativeEngine.describe()));
        source.sendFeedback(Component.literal(String.format(Locale.ROOT,
                " visibility path: native %d, native fallbacks %d; profile %s",
                counters.get(Counter.NATIVE_VISIBILITY), counters.get(Counter.NATIVE_FALLBACKS),
                FcrRuntime.config().profile().displayName())));
        var pacer = NativeEngine.pacer();
        source.sendFeedback(Component.literal(String.format(Locale.ROOT,
                " pacer: batch %d, upload %.0f KiB/f, skipped empty %d / opaque %d, coalesced %d, ttv %.2f ms",
                pacer.allowedTasksThisFrame(),
                pacer.uploadBudgetBytesThisFrame() / 1024.0,
                pacer.skippedEmptyCount(),
                pacer.skippedOpaqueCount(),
                pacer.coalescedCount(),
                pacer.ewmaTimeToVisibleMs())));
        return 1;
    }

    private static int gui(com.mojang.brigadier.context.CommandContext<FabricClientCommandSource> context) {
        Minecraft client = Minecraft.getInstance();
        client.gui.setScreen(new FcrConfigScreen(client.gui.screen()));
        return 1;
    }

    private static int benchStart(com.mojang.brigadier.context.CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        Path file = FcrBridge.startBenchmarkRecording();
        if (file == null) {
            source.sendFeedback(Component.literal("FCR benchmark could not start. See the log."));
            return 0;
        }
        source.sendFeedback(Component.literal("FCR benchmark recording to " + file));
        return 1;
    }

    private static int benchStop(com.mojang.brigadier.context.CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        Path file = FcrBridge.stopBenchmarkRecording();
        if (file == null) {
            source.sendFeedback(Component.literal("FCR benchmark is not running."));
            return 0;
        }
        source.sendFeedback(Component.literal("FCR benchmark saved to " + file));
        return 1;
    }
}
