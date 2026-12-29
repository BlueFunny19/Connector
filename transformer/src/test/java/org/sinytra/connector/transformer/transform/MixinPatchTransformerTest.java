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
import java.util.Optional;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.api.EnvType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import net.neoforged.fml.jarcontents.JarContents;

import org.sinytra.adapter.api.MixinClassGenerator.GeneratedClass;
import org.sinytra.adapter.edit.MixinClassGeneratorImpl;
import org.sinytra.connector.transformer.jar.FabricModFileMetadata;
import org.sinytra.connector.transformer.jar.MetadataReader;
import org.sinytra.connector.transformer.runner.PortableRuntimeEnvironment;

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
                MixinPatchTransformer.updateMixinConfigs(root, order, List.of(), List.of(generated));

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
            MixinPatchTransformer.updateMixinConfigs(root, List.of("client.json", "server.json"), List.of(),
                    List.of(generated));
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

    @Test
    void registersCommonAndClientHandlersInSeparateGeneratedMixins(@TempDir Path root) throws IOException {
        Path common = root.resolve("common.json");
        Path client = root.resolve("client.json");
        Files.writeString(common, """
                {"package":"example.mixin","mixins":["CommonMixin"]}
                """);
        Files.writeString(client, """
                {"package":"example.mixin","client":["ClientMixin"]}
                """);

        var target = new ClassNode();
        target.name = "example/Target";
        var generator = new MixinClassGeneratorImpl(name -> Optional.of(target).filter(node -> node.name.equals(name)));
        addGeneratedHandler(generator, "CommonMixin", target.name, "commonHandler");
        addGeneratedHandler(generator, "ClientMixin", target.name, "clientHandler");

        var generated = generator.getGeneratedMixinClasses();
        MixinPatchTransformer.updateMixinConfigs(root, List.of("client.json", "common.json"), List.of(),
                generated.values());

        var commonConfig = JsonParser.parseString(Files.readString(common)).getAsJsonObject();
        var clientConfig = JsonParser.parseString(Files.readString(client)).getAsJsonObject();
        assertRegisteredHandler(commonConfig, "mixins", "CommonMixin", "commonHandler", generated);
        assertRegisteredHandler(clientConfig, "client", "ClientMixin", "clientHandler", generated);
        assertFalse(commonConfig.has("client") || commonConfig.has("server"));
        assertFalse(clientConfig.has("mixins") || clientConfig.has("server"));
    }

    @Test
    void onlyUndeclaredMixinsUseTheDynamicFallback(@TempDir Path root) throws IOException {
        Path source = root.resolve("sides.jar");
        String inactive = """
                {"package":"example.mixin","mixins":["sub.Inactive"]}
                """;
        try (var zip = FileSystems.newFileSystem(source, Map.of("create", "true"))) {
            Files.writeString(zip.getPath("fabric.mod.json"), """
                    {"schemaVersion":1,"id":"sides","version":"1.0.0","mixins":[
                      "active.mixins.json",{"config":"inactive.json","environment":"server"}
                    ]}
                    """);
            Files.writeString(zip.getPath("active.mixins.json"), "{\"package\":\"example.mixin\"}");
            Files.writeString(zip.getPath("inactive.json"), inactive);
        }
        var environment = new PortableRuntimeEnvironment(root, root.resolve("audit.txt"), root.resolve("clean.jar"),
                root.resolve("generated.jar"), "26.3");
        FabricModFileMetadata mod;
        try (var contents = JarContents.ofPath(source)) {
            mod = MetadataReader.readJarMetadata(contents, MetadataReader.readModMetadata(contents), environment);
        }

        try (var zip = FileSystems.newFileSystem(source)) {
            MixinPatchTransformer.updateMixinConfigs(zip.getPath("/"), mod.mixinConfigs(),
                    mod.modMetadata().getMixinConfigs(EnvType.SERVER),
                    List.of(new GeneratedClass("example/mixin/sub/Inactive", "example/mixin/sub/InactiveGenerated",
                            new ClassNode()),
                            new GeneratedClass("example/mixin/Dynamic", "example/mixin/DynamicGenerated",
                                    new ClassNode())));

            var activeConfig = JsonParser.parseString(Files.readString(zip.getPath("active.mixins.json")))
                    .getAsJsonObject();
            assertEquals("[\"DynamicGenerated\"]", activeConfig.get("mixins").toString());
            assertEquals(inactive, Files.readString(zip.getPath("inactive.json")));
        }
    }

    private static void addGeneratedHandler(MixinClassGeneratorImpl generator, String originalName, String target,
            String handlerName) {
        var original = new ClassNode();
        original.name = "example/mixin/" + originalName;
        var handler = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC, handlerName, "()V", null, null);
        handler.visitInsn(Opcodes.RETURN);
        generator.getOrGenerateMixinClass(original, target, null).methods.add(handler);
    }

    private static void assertRegisteredHandler(JsonObject config, String side, String original, String handler,
            Map<String, GeneratedClass> generated) {
        var entries = config.getAsJsonArray(side);
        assertEquals(2, entries.size());
        assertEquals(original, entries.get(0).getAsString());
        String internalName = "example/mixin/" + entries.get(1).getAsString();
        assertEquals(List.of(handler),
                generated.get(internalName).node().methods.stream().map(method -> method.name).toList());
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
        var environment = new PortableRuntimeEnvironment(root, root.resolve("audit.txt"), clean,
                root.resolve("generated.jar"), "26.3");
        FabricModFileMetadata mod;
        try (var contents = JarContents.ofPath(source)) {
            mod = MetadataReader.readJarMetadata(contents, MetadataReader.readModMetadata(contents), environment);
        }

        try (var zip = FileSystems.newFileSystem(source)) {
            MixinPatchTransformer.updateMixinConfigs(zip.getPath("/"), mod.mixinConfigs(),
                    mod.modMetadata().getMixinConfigs(EnvType.SERVER),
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
