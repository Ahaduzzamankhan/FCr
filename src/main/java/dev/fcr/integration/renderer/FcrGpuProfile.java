package dev.fcr.integration.renderer;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.fcr.integration.fabric.FcrMod;

import java.util.Locale;

/**
 * Detects whether the active graphics device is an integrated GPU (iGPU / software) or a
 * dedicated GPU (dGPU), and exposes tuned memory and upload budgets.
 *
 * <p>On OpenGL 3.3 / integrated GPUs, all chunk meshing, culling, lighting, and frustum math
 * run in Rust on the CPU with tight per-frame upload caps to avoid stalling unified memory.
 * On dedicated GPUs, higher upload/flush budgets are enabled automatically.</p>
 */
public final class FcrGpuProfile {
    public enum Tier {
        INTEGRATED,
        DEDICATED
    }

    private static volatile FcrGpuProfile instance;

    private final Tier tier;
    private final String deviceName;
    private final int maxGpuCommandsPerFlush;
    private final int maxUploadBytesPerFrame;
    private final int stagingInitialBytes;
    private final long redstoneCoalesceWindowNanos;

    private FcrGpuProfile(Tier tier, String deviceName) {
        this.tier = tier;
        this.deviceName = deviceName;
        if (tier == Tier.DEDICATED) {
            this.maxGpuCommandsPerFlush = 2048;
            this.maxUploadBytesPerFrame = 4 * 1024 * 1024;
            this.stagingInitialBytes = 512 * 1024;
            this.redstoneCoalesceWindowNanos = 12_000_000L; // 12 ms
        } else {
            // Extreme iGPU tuning: avoid unified-memory bandwidth spikes and GC churn.
            this.maxGpuCommandsPerFlush = 256;
            this.maxUploadBytesPerFrame = 1024 * 1024;
            this.stagingInitialBytes = 128 * 1024;
            this.redstoneCoalesceWindowNanos = 25_000_000L; // 25 ms
        }
    }

    public static FcrGpuProfile current() {
        FcrGpuProfile cached = instance;
        if (cached != null) {
            return cached;
        }
        synchronized (FcrGpuProfile.class) {
            if (instance != null) {
                return instance;
            }
            String renderer = queryDeviceName();
            Tier tier = classify(renderer);
            FcrGpuProfile profile = new FcrGpuProfile(tier, renderer);
            instance = profile;
            FcrMod.LOGGER.info(
                    "[FCR] GPU profile: {} ({}) | flushCap={}/frame | uploadBudget={} KiB/frame | compute={}",
                    tier,
                    renderer.isEmpty() ? "unknown" : renderer,
                    profile.maxGpuCommandsPerFlush,
                    profile.maxUploadBytesPerFrame / 1024,
                    tier == Tier.DEDICATED ? "Rust CPU mesh + high GPU upload budget" : "Rust CPU mesh + bounded iGPU unified-memory uploads");
            return profile;
        }
    }

    private static String queryDeviceName() {
        try {
            var device = RenderSystem.getDevice();
            if (device == null) {
                return "";
            }
            var info = device.getDeviceInfo();
            if (info == null) {
                return "";
            }
            return info.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    static Tier classify(String raw) {
        if (raw == null || raw.isBlank()) {
            return Tier.INTEGRATED;
        }
        String s = raw.toLowerCase(Locale.ROOT);
        // Dedicated GPUs first.
        if (s.contains("nvidia") || s.contains("geforce") || s.contains("rtx") || s.contains("gtx")
                || s.contains("quadro") || s.contains("tesla")
                || s.contains("radeon rx") || s.contains("radeon pro") || s.contains("firepro")
                || s.contains("intel(r) arc") || s.contains("intel arc")) {
            return Tier.DEDICATED;
        }
        // Integrated / software fallbacks stay on CPU-first bounded path.
        return Tier.INTEGRATED;
    }

    public Tier tier() {
        return tier;
    }

    public boolean isIntegrated() {
        return tier == Tier.INTEGRATED;
    }

    public boolean isDedicated() {
        return tier == Tier.DEDICATED;
    }

    public String deviceName() {
        return deviceName;
    }

    public int maxGpuCommandsPerFlush() {
        return maxGpuCommandsPerFlush;
    }

    public int maxUploadBytesPerFrame() {
        return maxUploadBytesPerFrame;
    }

    public int stagingInitialBytes() {
        return stagingInitialBytes;
    }

    public long redstoneCoalesceWindowNanos() {
        return redstoneCoalesceWindowNanos;
    }
}
