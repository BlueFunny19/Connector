package org.sinytra.connector.transformer.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.tree.ClassNode;

import org.sinytra.adapter.api.MixinClassGenerator.GeneratedClass;
import org.sinytra.connector.transformer.jar.FabricJarReader;
import org.sinytra.connector.transformer.runner.PortableRuntimeEnvironment;
import org.sinytra.connector.transformer.runner.ProbeWorkspace;

class MixinPatchTransformerTest {
    @Test
    void requiresMixinExtrasWithoutLoweringAnExistingMinimum() {
        var config = JsonParser.parseString("""
                {"mixinextras":{"minVersion":"0.3.1","other":true}}
                """).getAsJsonObject();

        assertTrue(MixinPatchTransformer.requireMixinExtrasVersion(config, "example.json"));
        var extras = config.getAsJsonObject("mixinextras");
        assertEquals("0.5.0", extras.get("minVersion").getAsString());
        assertTrue(extras.get("other").getAsBoolean());
        assertFalse(MixinPatchTransformer.requireMixinExtrasVersion(config, "example.json"));

        extras.addProperty("minVersion", "0.6.0");
        assertFalse(MixinPatchTransformer.requireMixinExtrasVersion(config, "example.json"));
        config.remove("mixinextras");
        config.addProperty("minMixinExtrasVersion", "0.6.0");
        assertFalse(MixinPatchTransformer.requireMixinExtrasVersion(config, "example.json"));
    }

    @Test
    void generatedMixinsPreferTheDeclaredConfigRegardlessOfZipOrder(@TempDir Path root) throws IOException {
        checkConfig(root, "first", List.of("unused", "active"), "\"mixins\":[\"active.mixins.json\"]", "active");
        checkConfig(root, "last", List.of("active", "unused"), "\"mixins\":[\"active.mixins.json\"]", "active");
        checkConfig(root, "override", List.of("unused", "active"), """
                "mixins":["unused.mixins.json"],
                "custom":{"connector:overrides":{"mixins":["active.mixins.json"]}}
                """, "active");
        checkConfig(root, "dynamic", List.of("fallback"), "\"mixins\":[]", "fallback");
    }

    @Test
    void followsOriginalMixinToItsOwnConfigAndSide(@TempDir Path root) throws IOException {
        var generated = new GeneratedClass("example/mixin/sub/Original", "example/mixin/sub/Generated",
                new ClassNode());
        for (String side : List.of("mixins", "server", "client")) {
            for (var order : List.of(List.of("a.json", "b.json"), List.of("b.json", "a.json"))) {
                Files.writeString(root.resolve("a.json"), """
                        {"package":"example.mixin","plugin":"example.RejectGenerated","mixins":["Other"]}
                        """);
                Files.writeString(root.resolve("b.json"), """
                        {"package":"example.mixin","%s":["sub.Original"]}
                        """.formatted(side));
                MixinPatchTransformer.updateMixinConfigs(root, order, List.of(generated));

                var first = JsonParser.parseString(Files.readString(root.resolve("a.json"))).getAsJsonObject();
                var second = JsonParser.parseString(Files.readString(root.resolve("b.json"))).getAsJsonObject();
                assertEquals("[\"Other\"]", first.get("mixins").toString());
                assertEquals("[\"sub.Original\",\"sub.Generated\"]", second.get(side).toString());
                assertEquals(side.equals("mixins"), second.has("mixins"));
            }
        }
    }

    @Test
    void retainsBothSideDeclarationsWithoutPromotingThemToCommon(@TempDir Path root) throws IOException {
        var generated = new GeneratedClass("example/B", "example/G", new ClassNode());
        var client = root.resolve("client.json");
        var server = root.resolve("server.json");
        for (boolean split : List.of(false, true)) {
            Files.writeString(client, split
                    ? "{\"package\":\"example\",\"client\":[\"B\"]}"
                    : "{\"package\":\"example\",\"client\":[\"B\"],\"server\":[\"B\"]}");
            Files.writeString(server, "{\"package\":\"example\",\"server\":[\"B\"]}");
            MixinPatchTransformer.updateMixinConfigs(root, List.of("client.json", "server.json"), List.of(generated));
            var first = JsonParser.parseString(Files.readString(client)).getAsJsonObject();
            var second = JsonParser.parseString(Files.readString(server)).getAsJsonObject();
            assertEquals("[\"B\",\"G\"]", first.get("client").toString());
            assertEquals("[\"B\",\"G\"]", (split ? second : first).get("server").toString());
            assertFalse(first.has("mixins") || second.has("mixins"));
            if (!split) {
                assertEquals("[\"B\"]", second.get("server").toString());
            }
        }
    }

    private static void checkConfig(Path root, String id, List<String> names, String metadata, String expected)
            throws IOException {
        Path source = root.resolve(id + ".jar");
        try (var zip = FileSystems.newFileSystem(source, Map.of("create", "true"))) {
            for (var name : names) {
                Files.writeString(zip.getPath(name + ".mixins.json"), "{\"package\":\"example.mixin\"}");
            }
            Files.writeString(zip.getPath("fabric.mod.json"),
                    "{\"schemaVersion\":1,\"id\":\"" + id + "\",\"version\":\"1.0.0\"," + metadata + "}");
        }
        Path clean = root.resolve("clean.jar");
        var workspace = new ProbeWorkspace(root, List.of(source), clean, List.of());
        var environment = new PortableRuntimeEnvironment(workspace, clean, "1.21.1");
        var mod = FabricJarReader.readModMetadata(source.toFile(), environment, null);

        try (var zip = FileSystems.newFileSystem(source)) {
            MixinPatchTransformer.updateMixinConfigs(zip.getPath("/"), mod.mixinConfigs(),
                    List.of(new GeneratedClass("example/mixin/Dynamic", "example/mixin/Generated", new ClassNode())));
            for (var name : names) {
                var path = zip.getPath(name + ".mixins.json");
                var config = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
                if (expected.equals(name)) {
                    assertEquals("[\"Generated\"]", config.get("mixins").toString());
                } else {
                    assertFalse(config.has("mixins"));
                }
            }
        }
    }

    @Test
    void preservesCommentedServiceEntriesWithExistingClasses(@TempDir Path root) throws IOException {
        Path services = Files.createDirectories(root.resolve("META-INF/services"));
        Path mixed = services.resolve("example.Mixed");
        Path missing = services.resolve("example.Missing");
        Files.write(mixed, List.of("# Example", "  example.Valid # keep", "example.Absent"));
        Files.write(missing, List.of("# Example", "example.Absent"));
        Files.createFile(Files.createDirectories(root.resolve("example")).resolve("Valid.class"));

        MixinPatchTransformer.stripMissingProviders(root);

        assertEquals(List.of("# Example", "  example.Valid # keep"), Files.readAllLines(mixed));
        assertFalse(Files.exists(missing));
    }
}
