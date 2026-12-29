import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class WorldgenParityDump {
    private static final long GOLDEN_RATIO_64 = -7046029254386353131L;
    private static final long SILVER_RATIO_64 = 7640891576956012809L;

    private static long mixStafford13(long seed) {
        seed = (seed ^ (seed >>> 30)) * -4658895280553007687L;
        seed = (seed ^ (seed >>> 27)) * -7723592293110705685L;
        return seed ^ (seed >>> 31);
    }

    private static long[] upgradeSeedTo128Bit(long legacySeed) {
        long lo = legacySeed ^ SILVER_RATIO_64;
        long hi = lo + GOLDEN_RATIO_64;
        return new long[]{mixStafford13(lo), mixStafford13(hi)};
    }

    private static final class Xoroshiro {
        private long lo;
        private long hi;

        Xoroshiro(long lo, long hi) {
            this.lo = lo;
            this.hi = hi;
            if ((lo | hi) == 0L) {
                this.lo = GOLDEN_RATIO_64;
                this.hi = SILVER_RATIO_64;
            }
        }

        long nextLong() {
            long l = this.lo;
            long h = this.hi;
            long result = Long.rotateLeft(l + h, 17) + l;
            h ^= l;
            this.lo = Long.rotateLeft(l, 49) ^ h ^ (h << 21);
            this.hi = Long.rotateLeft(h, 28);
            return result;
        }
    }

    private static final class LegacyRng {
        private long seed;

        LegacyRng(long seed) {
            this.seed = (seed ^ 25214903917L) & ((1L << 48) - 1L);
        }

        int nextBits(int bits) {
            this.seed = (this.seed * 25214903917L + 11L) & ((1L << 48) - 1L);
            return (int) (this.seed >>> (48 - bits));
        }

        int nextInt() {
            return nextBits(32);
        }
    }

    private static float evalCubicHermite(float x, float x0, float y0, float d0, float x1, float y1, float d1) {
        if (x <= x0) {
            return y0 + d0 * (x - x0);
        }
        if (x >= x1) {
            return y1 + d1 * (x - x1);
        }
        float dx = x1 - x0;
        float t = (x - x0) / dx;
        float t2 = t * t;
        float t3 = t2 * t;
        return (2.0f * t3 - 3.0f * t2 + 1.0f) * y0
                + (t3 - 2.0f * t2 + t) * dx * d0
                + (-2.0f * t3 + 3.0f * t2) * y1
                + (t3 - t2) * dx * d1;
    }

    public static void main(String[] args) throws IOException {
        long testSeed = 42L;
        long[] s128 = upgradeSeedTo128Bit(testSeed);
        Xoroshiro xo = new Xoroshiro(s128[0], s128[1]);
        LegacyRng lr = new LegacyRng(testSeed);

        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"seed\": ").append(testSeed).append(",\n");
        sb.append("  \"seed128\": [").append(Long.toUnsignedString(s128[0]))
                .append(", ").append(Long.toUnsignedString(s128[1])).append("],\n");
        sb.append("  \"xoroshiro_next_u64\": [");
        for (int i = 0; i < 8; i++) {
            if (i > 0) sb.append(", ");
            sb.append(Long.toUnsignedString(xo.nextLong()));
        }
        sb.append("],\n");
        sb.append("  \"legacy_next_i32\": [");
        for (int i = 0; i < 8; i++) {
            if (i > 0) sb.append(", ");
            sb.append(lr.nextInt());
        }
        sb.append("],\n");
        sb.append("  \"spline_mid\": ").append(evalCubicHermite(0.5f, 0.0f, 0.0f, 0.0f, 1.0f, 10.0f, 0.0f)).append(",\n");
        sb.append("  \"distance_3_4_0\": ").append((float) Math.sqrt(3.0 * 3.0 + 4.0 * 4.0)).append(",\n");
        sb.append("  \"y_gradient_clamp_0_4\": [-0.25, -0.25, 0.0, 0.5, 0.75]\n");
        sb.append("}\n");

        Path out = Path.of(args.length > 0 ? args[0] : "native/chunk/golden_parity.json");
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, sb.toString(), StandardCharsets.UTF_8);
        System.out.println("Wrote golden parity vectors to " + out);
    }
}
