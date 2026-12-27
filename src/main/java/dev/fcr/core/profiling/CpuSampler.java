package dev.fcr.core.profiling;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;

/**
 * Process CPU time reader for the benchmark CSV. Uses the JDK management bean when available;
 * returns 0 when the platform does not expose process CPU time.
 */
public final class CpuSampler {
    private final com.sun.management.OperatingSystemMXBean sunBean;

    public CpuSampler() {
        OperatingSystemMXBean bean = null;
        try {
            bean = ManagementFactory.getOperatingSystemMXBean();
        } catch (Throwable ignored) {
            // management bean unavailable: CPU columns stay 0
        }
        this.sunBean = bean instanceof com.sun.management.OperatingSystemMXBean sun ? sun : null;
    }

    /** Total CPU time used by this process in nanoseconds, or 0 when unavailable. */
    public long processCpuNanos() {
        if (this.sunBean == null) {
            return 0L;
        }
        try {
            long nanos = this.sunBean.getProcessCpuTime();
            return Math.max(0L, nanos);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public boolean available() {
        return this.sunBean != null;
    }
}
