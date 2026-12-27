package dev.fcr.core.profiling;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/** Lock-free counters for optimizations and hooks. Cheap enough to call on hot paths. */
public final class Counters {
    private final EnumMap<Counter, LongAdder> values = new EnumMap<>(Counter.class);

    public Counters() {
        for (Counter counter : Counter.values()) {
            this.values.put(counter, new LongAdder());
        }
    }

    public void increment(Counter counter) {
        this.values.get(counter).increment();
    }

    public void add(Counter counter, long amount) {
        if (amount != 0L) {
            this.values.get(counter).add(amount);
        }
    }

    public long get(Counter counter) {
        return this.values.get(counter).sum();
    }

    public Map<Counter, Long> snapshot() {
        EnumMap<Counter, Long> copy = new EnumMap<>(Counter.class);
        for (Map.Entry<Counter, LongAdder> entry : this.values.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().sum());
        }
        return copy;
    }
}
