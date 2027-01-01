package dev.fcr.worldgen;

import dev.fcr.compatibility.nativebridge.NativeEngine;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class PlanHandleLifecycleTest {
    @AfterAll
    static void shutdown() {
        NativeEngine.shutdown();
    }

    private static WorldgenBindings loadWorldgenBindings() {
        NativeEngine.initialize(Path.of("build", "test-native"), true, 1, 0, 4);
        Assumptions.assumeTrue(NativeEngine.loaded(), "native library is not bundled for this platform");
        WorldgenBindings bindings = NativeEngine.worldgen();
        Assumptions.assumeTrue(bindings != null, "native worldgen bindings are not loaded");
        return bindings;
    }

    private static byte[] minimalTerrainPlan() {
        ByteBuffer buf = ByteBuffer.allocate(2048).order(ByteOrder.LITTLE_ENDIAN);
        buf.put("FCV2".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(1);
        buf.put((byte) 0);
        buf.putInt(63);
        buf.putInt(-54);
        buf.putInt(0);
        buf.putInt(16);
        buf.putInt(1);
        buf.putInt(2);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(0);
        buf.put((byte) 0);
        for (int i = 0; i < 3; i++) {
            buf.put((byte) 0);
            buf.putLong(0L);
            buf.putLong(0L);
        }
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(0);
        for (int i = 0; i < 6; i++) {
            buf.putInt(0);
        }
        for (int c = 0; c < 192; c++) {
            buf.putInt(0);
        }
        buf.putLong(0L);
        buf.putLong(0L);
        buf.putLong(0L);
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(1);
        buf.putInt(1);
        buf.put((byte) 0);
        buf.putInt(1);
        buf.putInt(0);
        buf.putInt(1);
        buf.put((byte) 0);
        for (int i = 0; i < 8; i++) {
            buf.putDouble(0.0);
        }
        buf.putInt(0);
        buf.putInt(1);
        buf.put((byte) 1);
        return Arrays.copyOf(buf.array(), buf.position());
    }

    private static byte[] minimalBiomePlan() {
        ByteBuffer buf = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        buf.put("FBV1".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(1);
        for (int i = 0; i < 6; i++) {
            buf.putInt(0);
        }
        buf.putInt(0);
        buf.putInt(1);
        buf.put((byte) 0);
        for (int i = 0; i < 8; i++) {
            buf.putDouble(0.0);
        }
        buf.putInt(0);
        buf.putInt(1);
        for (int d = 0; d < 6; d++) {
            buf.putLong(-10000L);
            buf.putLong(10000L);
        }
        buf.putLong(0L);
        buf.putInt(7);
        return Arrays.copyOf(buf.array(), buf.position());
    }

    private static int buildTerrain(WorldgenBindings bindings, long handle) {
        return bindings.buildChunkV2(
                handle,
                0,
                0,
                1,
                null,
                0,
                new short[4096],
                new long[]{0L},
                new float[]{0.8f},
                new byte[]{0},
                new int[4096],
                new long[64]);
    }

    private static int resolveBiome(WorldgenBindings bindings, long handle, int[] out) {
        out[0] = -1;
        return bindings.resolveNoiseBiomesV2(handle, 0, 0, 0, 1, 1, 1, out);
    }

    private static Class<?> findPlanClass(String... names) throws ClassNotFoundException {
        ClassNotFoundException last = null;
        for (String name : names) {
            try {
                return Class.forName(name);
            } catch (ClassNotFoundException e) {
                last = e;
            }
        }
        throw last;
    }

    @Test
    void terrainPlanHandleStaysAliveUntilLastRelease() throws Exception {
        WorldgenBindings bindings = loadWorldgenBindings();
        Assumptions.assumeTrue(bindings.supportsFullTerrain(), "native terrain plans are not supported");
        long handle = bindings.createTerrainPlan(minimalTerrainPlan());
        assertNotEquals(0L, handle);
        assertEquals(WorldgenBindings.WG_OK, buildTerrain(bindings, handle));

        Class<?> planClass = findPlanClass(
                "dev.fcr.worldgen.FullTerrainPlanCompiler$NativePlan",
                "dev.fcr.worldgen.LegacyTerrainPlanCompiler$NativePlan");
        Constructor<?> ctor = planClass.getDeclaredConstructor(
                WorldgenBindings.class, long.class, BlockState[].class, int.class, int.class);
        ctor.setAccessible(true);
        Object plan = ctor.newInstance(bindings, handle, new BlockState[0], 0, 16);
        Method retain = planClass.getDeclaredMethod("retain");
        Method release = planClass.getDeclaredMethod("release");
        retain.setAccessible(true);
        release.setAccessible(true);

        retain.invoke(plan);
        release.invoke(plan);
        assertEquals(WorldgenBindings.WG_OK, buildTerrain(bindings, handle));

        release.invoke(plan);
        assertEquals(-2, buildTerrain(bindings, handle));

        retain.invoke(plan);
        release.invoke(plan);
        release.invoke(plan);
        assertEquals(-2, buildTerrain(bindings, handle));
    }

    @Test
    void biomePlanHandleStaysAliveUntilLastRelease() throws Exception {
        WorldgenBindings bindings = loadWorldgenBindings();
        Assumptions.assumeTrue(bindings.supportsBiomePlan(), "native biome plans are not supported");
        long handle = bindings.createBiomePlan(minimalBiomePlan());
        assertNotEquals(0L, handle);
        int[] out = new int[1];
        assertEquals(WorldgenBindings.WG_OK, resolveBiome(bindings, handle, out));
        assertEquals(7, out[0]);

        Class<?> planClass = findPlanClass(
                "dev.fcr.worldgen.NativeBiomeSourceCompiler$PalettePlan",
                "dev.fcr.worldgen.LegacyTerrainPlanCompiler$BiomePalettePlan");
        Constructor<?> ctor = planClass.getDeclaredConstructor(WorldgenBindings.class, long.class, List.class);
        ctor.setAccessible(true);
        Object plan = ctor.newInstance(bindings, handle, List.of());
        assertNotNull(plan);

        Method retain = planClass.getDeclaredMethod("retain");
        Method release = planClass.getDeclaredMethod("release");
        retain.setAccessible(true);
        release.setAccessible(true);

        retain.invoke(plan);
        release.invoke(plan);
        assertEquals(WorldgenBindings.WG_OK, resolveBiome(bindings, handle, out));
        assertEquals(7, out[0]);

        release.invoke(plan);
        assertEquals(-2, resolveBiome(bindings, handle, out));

        retain.invoke(plan);
        release.invoke(plan);
        assertEquals(-2, resolveBiome(bindings, handle, out));
    }
}
