package org.sinytra.connector.transformer.transform;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import net.neoforged.art.api.Transformer.ResourceEntry;

import org.sinytra.connector.transformer.DependencyConfiguration;

class FabricMetadataTransformerTest {
    @Test
    void keepsOriginalIdsAndSkipsRedundantMixinExtrasBootstrap() {
        var result = transform("""
                {
                  "id": "example-mod",
                  "provides": ["old", "example-mod", "example_mod"],
                  "entrypoints": {
                    "main": [
                      "com.llamalad7.mixinextras.MixinExtrasBootstrap::init",
                      {"value": "com.llamalad7.mixinextras.MixinExtrasBootstrap"},
                      {"adapter": "kotlin", "value": "test.Example"}
                    ]
                  },
                  "custom": {"owner": "test"}
                }
                """, null);

        assertEquals("example_mod", result.get("id").getAsString());
        assertEquals(JsonParser.parseString("[\"old\",\"example-mod\"]"), result.get("provides"));

        var main = result.getAsJsonObject("entrypoints").getAsJsonArray("main");
        assertEquals(1, main.size());
        assertEquals("kotlin", main.get(0).getAsJsonObject().get("adapter").getAsString());

        var custom = result.getAsJsonObject("custom");
        assertEquals("test", custom.get("owner").getAsString());
        assertTrue(custom.get("connector:active").getAsBoolean());
        assertEquals("class_nojpms", FabricMetadataTransformer.normalizeModId("class"));
    }

    @Test
    void preservesGameVersionsAndOtherDependencyConstraints() {
        var result = transform("""
                {
                  "id": "test",
                  "depends": {
                    "fabric-api": [">=0.116.16+1.21.1 <0.117.2", "=0.115.9"],
                    "other": "1.2.3"
                  }
                }
                """, null);

        var depends = result.getAsJsonObject("depends");
        assertEquals("1.2.3", depends.get("other").getAsString());
        var api = depends.getAsJsonArray("fabric-api");
        assertEquals(">=0.116+1.21.1 <0.117", api.get(0).getAsString());
        assertEquals("=0.115", api.get(1).getAsString());
    }

    @Test
    void onlySubstitutesMissingDependenciesWithInstalledAlternatives() {
        var aliases = new DependencyConfiguration(Set.of("native", "existing"),
                Map.of("native", List.of("alias", "existing"), "absent", List.of("unknown")));
        var result = transform("""
                {
                  "id": "test",
                  "depends": {"alias":"2", "native":">=1", "existing":"3", "unknown":"4"}
                }
                """, aliases);

        var depends = result.getAsJsonObject("depends");
        assertFalse(depends.has("alias"));
        assertEquals(">=1", depends.get("native").getAsString());
        assertEquals("3", depends.get("existing").getAsString());
        assertEquals("4", depends.get("unknown").getAsString());

        assertEquals(Map.of("alias", "native"), aliases.activeAliases());
        var changed = new DependencyConfiguration(Set.of("native", "alias", "existing"), aliases.aliases());
        assertTrue(changed.activeAliases().isEmpty());
        assertNotEquals(aliases.cacheKey(), changed.cacheKey());
        assertEquals("", changed.cacheKey());
    }

    @Test
    void resolvesTheSameOverridesDuringDiscoveryAndConversion() {
        String input = """
                {
                  "id": "example-mod",
                  "depends": {"absent": "*"},
                  "custom": {
                    "connector:overrides": {
                      "depends": {"fabricloader": ">=0.19.5", "fabric-api": ">=0.116.15+1.21.1"}
                    }
                  }
                }
                """;
        var discovery = JsonParser.parseString(input).getAsJsonObject();
        new FabricMetadataTransformer(null).prepareForDiscovery(discovery);
        var output = transform(input, null);

        assertEquals("example-mod", discovery.get("id").getAsString());
        assertEquals("example_mod", output.get("id").getAsString());
        assertEquals(discovery.get("depends"), output.get("depends"));
        var depends = discovery.getAsJsonObject("depends");
        assertFalse(depends.has("absent"));
        assertEquals(">=0.19.5", depends.get("fabricloader").getAsString());
        assertEquals(">=0.116+1.21.1", depends.get("fabric-api").getAsString());
        assertTrue(discovery.getAsJsonObject("custom").get("connector:active").getAsBoolean());
    }

    @Test
    void removesTheDiscoveryPlaceholder() {
        var transformer = new FabricMetadataTransformer(null);
        var placeholder = ResourceEntry.create("META-INF/neoforge.mods.toml", 0, new byte[0]);

        assertNull(transformer.process(placeholder));
    }

    private static JsonObject transform(String json, DependencyConfiguration dependencies) {
        var transformer = new FabricMetadataTransformer(dependencies);
        var entry = ResourceEntry.create("fabric.mod.json", 25L, json.getBytes(UTF_8));
        var output = transformer.process(entry);

        assertEquals(entry.getTime(), output.getTime());
        assertEquals(entry.getName(), output.getName());
        return JsonParser.parseString(new String(output.getData(), UTF_8)).getAsJsonObject();
    }
}
