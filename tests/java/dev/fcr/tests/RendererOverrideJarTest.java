package dev.fcr.tests;

import dev.fcr.compatibility.ownership.RendererOverrideJar;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RendererOverrideJarTest {
    @Test
    void overrideJarContainsOnlyOverlappingRendererOptions() throws Exception {
        byte[] jar = RendererOverrideJar.buildJarBytes();
        Map<String, String> entries = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertTrue(entries.containsKey("fabric.mod.json"));
        String json = entries.get("fabric.mod.json");
        assertTrue(RendererOverrideJar.modId().startsWith(RendererOverrideJar.MOD_ID + "-"));
        assertTrue(RendererOverrideJar.fileName().equals(RendererOverrideJar.modId() + ".jar"));
        assertTrue(json.contains("\"id\": \"" + RendererOverrideJar.modId() + "\""));
        assertTrue(json.contains("\"sodium:options\""));
        assertTrue(json.contains("\"embeddium:options\""));
        for (String option : RendererOverrideJar.OPTIONS.keySet()) {
            assertTrue(json.contains("\"" + option + "\":false"), option);
        }
        assertTrue(json.contains("\"mixin.features.render.immediate\":false"));
        assertTrue(!json.contains("\"mixin.features.gui\""));
        assertTrue(!json.contains("\"mixin.workarounds\""));
    }
}
