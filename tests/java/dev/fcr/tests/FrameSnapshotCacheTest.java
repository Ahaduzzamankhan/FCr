package dev.fcr.tests;

import dev.fcr.core.memory.FrameSnapshotCache;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class FrameSnapshotCacheTest {

    @Test
    void sharesSnapshotForSameSourceWithinAnEpoch() {
        FrameSnapshotCache<Map<String, String>, Map<String, String>> cache = new FrameSnapshotCache<>(8);
        cache.beginEpoch(1L);
        Map<String, String> source = new LinkedHashMap<>();
        source.put("a", "1");
        assertNull(cache.get(source));
        Map<String, String> copy = Map.copyOf(source);
        cache.put(source, copy);
        assertSame(copy, cache.get(source));
        assertEquals(1L, cache.hits());
        assertEquals(1L, cache.misses());
        assertEquals(1, cache.size());
    }

    @Test
    void usesIdentityNotEquality() {
        FrameSnapshotCache<Map<String, String>, Map<String, String>> cache = new FrameSnapshotCache<>(8);
        cache.beginEpoch(1L);
        Map<String, String> first = new LinkedHashMap<>();
        first.put("a", "1");
        Map<String, String> second = new LinkedHashMap<>();
        second.put("a", "1");
        Map<String, String> firstCopy = Map.copyOf(first);
        cache.put(first, firstCopy);
        assertNull(cache.get(second), "a different map instance must not reuse another chunk's snapshot");
    }

    @Test
    void newEpochDropsOldEntries() {
        FrameSnapshotCache<Map<String, String>, Map<String, String>> cache = new FrameSnapshotCache<>(8);
        Map<String, String> source = new LinkedHashMap<>();
        source.put("a", "1");
        cache.beginEpoch(1L);
        cache.put(source, Map.copyOf(source));
        assertEquals(1, cache.size());
        cache.beginEpoch(2L);
        assertEquals(0, cache.size());
        assertNull(cache.get(source));
    }

    @Test
    void entryCountIsBounded() {
        FrameSnapshotCache<Map<String, String>, Map<String, String>> cache = new FrameSnapshotCache<>(3);
        cache.beginEpoch(1L);
        for (int i = 0; i < 10; i++) {
            Map<String, String> source = new LinkedHashMap<>();
            source.put("k", Integer.toString(i));
            cache.put(source, Map.copyOf(source));
            assertNotNull(cache.get(source));
            assertEquals(true, cache.size() <= 3);
        }
    }
}
