package dev.fcr.integration.mixin;

import java.util.concurrent.atomic.AtomicInteger;

final class FacpPendingTracker {
    private static final AtomicInteger PENDING_ESTIMATE = new AtomicInteger();

    private FacpPendingTracker() {
    }

    static void recordSubmitted(int count) {
        if (count > 0) {
            PENDING_ESTIMATE.addAndGet(count);
        }
    }

    static boolean hasPending() {
        return PENDING_ESTIMATE.get() > 0;
    }

    static void recordPolled(int count) {
        if (count <= 0) {
            return;
        }
        int cur;
        int next;
        do {
            cur = PENDING_ESTIMATE.get();
            next = Math.max(0, cur - count);
        } while (!PENDING_ESTIMATE.compareAndSet(cur, next));
    }
}
