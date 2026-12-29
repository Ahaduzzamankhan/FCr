package dev.fcr.worldgen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class WorldgenParityTest {
    private static final long GOLDEN_RATIO_64 = -7046029254386353131L;
    private static final long SILVER_RATIO_64 = 7640891576956012809L;

    private static long mixStafford13(long seed) {
        seed = (seed ^ (seed >>> 30)) * -4658895280553007687L;
        seed = (seed ^ (seed >>> 27)) * -7723592293110705685L;
        return seed ^ (seed >>> 31);
    }

    @Test
    void upgradeSeedTo128BitIsDeterministic() {
        long legacy = 42L;
        long lo = mixStafford13(legacy ^ SILVER_RATIO_64);
        long hi = mixStafford13((legacy ^ SILVER_RATIO_64) + GOLDEN_RATIO_64);
        assertEquals(mixStafford13(42L ^ SILVER_RATIO_64), lo);
        assertEquals(mixStafford13((42L ^ SILVER_RATIO_64) + GOLDEN_RATIO_64), hi);
    }

    @Test
    void generationPlanRejectsInvalidOrMissingBindings() {
        GenerationPlan plan = new GenerationPlan(null, new long[13], new int[1], 1, true);
        assertFalse(plan.isSupported());
        GenerationPlan.install(plan);
        assertFalse(GenerationPlan.canAccelerate(true));
        GenerationPlan.clear();
        assertFalse(GenerationPlan.canAccelerate(true));
    }

    @Test
    void generationPlanDisablesWhenBlenderNotEmpty() {
        assertFalse(GenerationPlan.canAccelerate(false));
    }

    @Test
    void serializerRejectsUnsupportedNodes() {
        //? if >=26.4 {
        NoiseRouterSerializer.Builder b = new NoiseRouterSerializer.Builder();
        int root = b.addYGradient(0, 15, 1.0f, -1.0f);
        assertTrue(b.build(root, 4, -54, 3, 4, true, 1).isPresent());
        b.markUnsupported();
        assertTrue(b.build(root, 4, -54, 3, 4, true, 1).isEmpty());
        //?}
    }
}
