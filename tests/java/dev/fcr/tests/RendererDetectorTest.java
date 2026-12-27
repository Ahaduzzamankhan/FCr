package dev.fcr.tests;

import dev.fcr.compatibility.detection.ModLookup;
import dev.fcr.compatibility.detection.RendererCapabilities;
import dev.fcr.compatibility.detection.RendererDetector;
import dev.fcr.compatibility.renderers.RendererIntegrations;
import dev.fcr.compatibility.renderers.SodiumIntegration;
import dev.fcr.compatibility.renderers.VanillaRendererIntegration;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RendererDetectorTest {

    private static ModLookup lookupOf(String... ids) {
        Set<String> present = Set.of(ids);
        return present::contains;
    }

    @Test
    void vanillaWhenNoRendererModIsPresent() {
        RendererCapabilities caps = RendererDetector.detect(lookupOf("lithium", "modmenu"));
        assertNull(caps.terrainOwnerId());
        assertFalse(caps.foreignTerrainOwner());
        assertTrue(caps.hasMod("lithium"));
        assertTrue(caps.optimizersPresent().contains("modmenu"));
        assertEquals(VanillaRendererIntegration.INSTANCE, RendererIntegrations.detect(lookupOf("lithium")));
    }

    @Test
    void sodiumIsDetectedAsTerrainOwner() {
        ModLookup lookup = lookupOf("sodium", "sodium-extra", "modmenu", "lithium", "immediatelyfast");
        RendererCapabilities caps = RendererDetector.detect(lookup);
        assertEquals("sodium", caps.terrainOwnerId());
        assertTrue(caps.foreignTerrainOwner());
        assertTrue(caps.hasMod("sodium"));
        assertTrue(caps.hasMod("sodium-extra"));
        assertTrue(caps.optimizersPresent().containsAll(Set.of("modmenu", "lithium", "immediatelyfast", "sodium-extra")));
        assertEquals("sodium", RendererIntegrations.detect(lookup).id());
        assertInstanceOf(SodiumIntegration.class, RendererIntegrations.detect(lookup));
    }

    @Test
    void otherRenderersAreForeignToo() {
        RendererCapabilities caps = RendererDetector.detect(lookupOf("vulkanmod"));
        assertEquals("vulkanmod", caps.terrainOwnerId());
        assertEquals("vulkanmod", RendererIntegrations.detect(lookupOf("vulkanmod")).id());
    }

    @Test
    void describeMentionsOwnerAndOptimizers() {
        String text = RendererDetector.detect(lookupOf("sodium", "lithium")).describe();
        assertTrue(text.contains("sodium"));
        assertTrue(text.contains("lithium"));
        assertTrue(RendererDetector.detect(lookupOf()).describe().contains("vanilla"));
    }
}
