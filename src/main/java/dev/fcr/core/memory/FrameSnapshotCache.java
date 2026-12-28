package dev.fcr.core.memory;

import java.util.IdentityHashMap;

/**
 * Small identity-keyed cache that is valid for one region-build epoch (normally one frame). It lets
 * several snapshot objects share one immutable copy of the same source map. The cache is bounded
 * and cleared when the epoch changes, so it never holds data longer than the caller wants.
 */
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

    /** Starts a new epoch. Entries of older epochs are dropped. */
    public void beginEpoch(long newEpoch) {
        if (this.epoch != newEpoch) {
            this.epoch = newEpoch;
            this.entries.clear();
        }
    }

    public long epoch() {
        return this.epoch;
    }

    public V get(K key) {
        V value = this.entries.get(key);
        if (value != null) {
            this.hits++;
        } else {
            this.misses++;
        }
        return value;
    }

    public void put(K key, V value) {
        if (value == null) {
            return;
        }
        if (this.entries.size() >= this.maxEntries) {
            this.entries.clear();
        }
        this.entries.put(key, value);
    }

    public int size() {
        return this.entries.size();
    }

    public long hits() {
        return this.hits;
    }

    public long misses() {
        return this.misses;
    }

    public void resetStatistics() {
        this.hits = 0L;
        this.misses = 0L;
    }

    public void clear() {
        this.entries.clear();
    }
}
