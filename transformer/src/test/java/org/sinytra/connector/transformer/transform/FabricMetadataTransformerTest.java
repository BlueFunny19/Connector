package org.sinytra.connector.transformer.transform;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.impl.metadata.DependencyOverrides;
import net.fabricmc.loader.impl.metadata.ModDependencyImpl;
import net.fabricmc.loader.impl.metadata.ModMetadataParser;
import net.fabricmc.loader.impl.metadata.ParseMetadataException;
import net.fabricmc.loader.impl.metadata.VersionOverrides;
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
    void preservesGameVersionsAndOtherDependencyConstraints() throws VersionParsingException {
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
        assertEquals(">=0.116+1.21.1 <0.117.2", api.get(0).getAsString());
        assertEquals("=0.115.9", api.get(1).getAsString());
        assertApiMatches(api, List.of("0.115.9", "0.116.5+1.21.1", "0.117.1+1.21.1"),
                List.of("0.115.8+1.21.1", "0.115.10+1.21.1", "0.117.2+1.21.1"));
    }

    @Test
    void preservesSameMinorIntervalsDuringDiscoveryAndConversion() throws VersionParsingException {
        for (String requirement : List.of("\">=0.116.1 <0.116.5\"", "[\">=0.116.1 <0.116.5\"]")) {
            String input = """
                    {
                      "id": "test",
                      "depends": {"fabric-api": %s}
                    }
                    """.formatted(requirement);
            var discovery = JsonParser.parseString(input).getAsJsonObject();
            new FabricMetadataTransformer(null).prepareForDiscovery(discovery);
            var converted = transform(input, null);

            var api = converted.getAsJsonObject("depends").get("fabric-api");
            assertEquals(discovery.getAsJsonObject("depends").get("fabric-api"), api);
            assertApiMatches(api, List.of("0.116.0+1.21.1", "0.116.1", "0.116.4+1.21.1"),
                    List.of("0.115.99+1.21.1", "0.116.5+1.21.1", "0.117.0+1.21.1"));
        }
    }

    @Test
    void preservesStrictExactAndCompatiblePredicates() throws VersionParsingException {
        var result = transform("""
                {
                  "id": "test",
                  "depends": {
                    "fabric-api": ["0.115.5", ">0.116.1 <=0.116.5", "~0.118.5", "^1.118.5"]
                  }
                }
                """, null);

        assertApiMatches(result.getAsJsonObject("depends").get("fabric-api"),
                List.of("0.115.5", "0.116.2", "0.116.5", "0.118.5", "1.118.5"),
                List.of("0.115.4", "0.116.1+1.21.1", "0.116.6", "0.118.4", "1.118.4"));
    }

    @Test
    void onlySubstitutesMissingDependenciesWithInstalledAlternatives() {
        var aliases = new DependencyConfiguration(Set.of("native", "fallback", "existing"),
                Map.of("native", List.of("alias", "existing"), "fallback", List.of("different"), "absent",
                        List.of("unknown")));
        var result = transform("""
                {
                  "id": "test",
                  "depends": {"alias":"2", "different":"5", "native":">=1", "existing":"3", "unknown":"4"}
                }
                """, aliases);

        var depends = result.getAsJsonObject("depends");
        assertFalse(depends.has("alias"));
        assertFalse(depends.has("different"));
        assertEquals(">=1", depends.get("native").getAsString());
        assertEquals("*", depends.get("fallback").getAsString());
        assertEquals("3", depends.get("existing").getAsString());
        assertEquals("4", depends.get("unknown").getAsString());
    }

    @Test
    void rewritesMandatoryProviderAliasesAndRetainsConvergingPredicates()
            throws IOException, ParseMetadataException, VersionParsingException {
        var result = transform("""
                {
                  "id": "consumer",
                  "depends": {
                    "class": [">=2 <3", "~4.1.2"],
                    "legacy_api": "<=4.1.5",
                    "class_nojpms": ">=2.2",
                    "existing": "=7",
                    "unrelated_alias": "~8.1.2"
                  },
                  "recommends": {"legacy_api": ">=1"}
                }
                """, providerConfiguration());

        var depends = result.getAsJsonObject("depends");
        assertEquals(Set.of("class_nojpms", "existing", "unrelated_alias"), depends.keySet());
        assertDependencyMatches("class_nojpms", depends.get("class_nojpms"),
                List.of("2.2", "2.9", "4.1.2", "4.1.5"), List.of("2.1", "3.0", "4.1.1", "4.1.6"));
        assertEquals("=7", depends.get("existing").getAsString());
        assertEquals("~8.1.2", depends.get("unrelated_alias").getAsString());
        assertEquals(">=1", result.getAsJsonObject("recommends").get("legacy_api").getAsString());
    }

    @Test
    void rejectsContradictoryMandatoryProviderPredicatesRatherThanDroppingThem()
            throws IOException, ParseMetadataException {
        var dependencies = providerConfiguration();
        var failure = assertThrows(IllegalArgumentException.class, () -> transform("""
                {
                  "id": "consumer",
                  "depends": {"legacy_api": "<2", "class_nojpms": ">=2"}
                }
                """, dependencies));

        assertTrue(failure.getMessage().contains("class_nojpms"));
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

    private static DependencyConfiguration providerConfiguration() throws IOException, ParseMetadataException {
        var json = """
                {"schemaVersion":1,"id":"class","version":"2.2.0","provides":["legacy_api","existing"]}
                """;
        var provider = ModMetadataParser.parseMetadata(new ByteArrayInputStream(json.getBytes(UTF_8)),
                "provider.jar", List.of(), new VersionOverrides(), new DependencyOverrides(Path.of("nonexistent")),
                false);
        return DependencyConfiguration.withProviders(Set.of("existing", "configured"),
                Map.of("configured", List.of("legacy_api"), "absent", List.of("unrelated_alias")), List.of(provider));
    }

    private static void assertApiMatches(JsonElement requirement, List<String> accepted, List<String> rejected)
            throws VersionParsingException {
        assertDependencyMatches("fabric-api", requirement, accepted, rejected);
    }

    private static void assertDependencyMatches(String modId, JsonElement requirement, List<String> accepted,
            List<String> rejected) throws VersionParsingException {
        var predicates = requirement instanceof JsonArray alternatives
                ? alternatives.asList().stream().map(JsonElement::getAsString).toList()
                : List.of(requirement.getAsString());
        var dependency = new ModDependencyImpl(ModDependency.Kind.DEPENDS, modId, predicates);
        for (String version : accepted) {
            assertTrue(dependency.matches(Version.parse(version)), () -> version + " should match " + requirement);
        }
        for (String version : rejected) {
            assertFalse(dependency.matches(Version.parse(version)), () -> version + " should not match " + requirement);
        }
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
