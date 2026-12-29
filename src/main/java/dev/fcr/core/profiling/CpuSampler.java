package dev.fcr.core.profiling;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;

public final class CpuSampler {
    private final com.sun.management.OperatingSystemMXBean sunBean;

    public CpuSampler() {
        OperatingSystemMXBean bean = null;
        try {
            bean = ManagementFactory.getOperatingSystemMXBean();
        } catch (Throwable ignored) {
        }
        this.sunBean = bean instanceof com.sun.management.OperatingSystemMXBean sun ? sun : null;
    }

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
