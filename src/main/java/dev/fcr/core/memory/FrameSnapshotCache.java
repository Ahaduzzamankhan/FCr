package dev.fcr.core.memory;

import java.util.IdentityHashMap;

public final class FrameSnapshotCache<K, V> {
    private final int maxEntries;
    private final IdentityHashMap<K, V> entries;
    private long epoch = Long.MIN_VALUE;
    private long hits;
    private long misses;

    public FrameSnapshotCache(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
        this.entries = new IdentityHashMap<>(this.maxEntries);
    }

    public synchronized void beginEpoch(long newEpoch) {
        if (this.epoch != newEpoch) {
            this.epoch = newEpoch;
            this.entries.clear();
        }
    }

    public synchronized long epoch() {
        return this.epoch;
    }

    public synchronized V get(K key) {
        V value = this.entries.get(key);
        if (value != null) {
            this.hits++;
        } else {
            this.misses++;
        }
        return value;
    }

    public synchronized void put(K key, V value) {
        if (value == null) {
            return;
        }
        if (this.entries.size() >= this.maxEntries) {
            this.entries.clear();
        }
        this.entries.put(key, value);
    }

    public synchronized int size() {
        return this.entries.size();
    }

    public synchronized long hits() {
        return this.hits;
    }

    public synchronized long misses() {
        return this.misses;
    }

    public synchronized void resetStatistics() {
        this.hits = 0L;
        this.misses = 0L;
    }

    public synchronized void clear() {
        this.entries.clear();
    }
}
