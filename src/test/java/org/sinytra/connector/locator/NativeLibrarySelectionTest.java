package org.sinytra.connector.locator;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import net.fabricmc.api.EnvType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IModFile.Type;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

class NativeLibrarySelectionTest {
    @Test
    void selectsCompatibleLowerCopyAcrossModuleNamesUsingEveryNativeRange(@TempDir Path root) throws IOException {
        try (var fixture = new Fixture(root)) {
            Path nativeJar = fixture.jar("native-wire-1.0.jar", Map.of());
            IModFile wide = fixture.owner("wide", nativeJar, "test.coords", "wire", "1.0", "[1.0,4.0)");
            IModFile narrow = fixture.owner("narrow", nativeJar, "test.coords", "wire", "1.0", "[1.0,2.5)");
            IModFile nativeCopy = fixture.library(nativeJar, wide);
            IModFile compatible = fixture.generated("fabric-wire-2.0.jar", "test_coords_wire", "2.0", "*", null);
            IModFile tooNew = fixture.generated("new-wire-2.6.jar", "test_coords_wire", "2.6", "*", null);

            var result = ConnectorLocator.selectCandidates(List.of(tooNew, compatible), List.of(wide, nativeCopy),
                    List.of(wide, narrow), List.of(), EnvType.SERVER);
            assertEquals(List.of(compatible), result.selected());
            assertEquals(Set.of(compatible), result.pluginLibraries());
            assertEquals(Set.of(nativeCopy), result.replacedLibraries());
        }
    }

    @Test
    void retainsTheNativeCopyOnAnEqualKotlinVersion(@TempDir Path root) throws IOException {
        try (var fixture = new Fixture(root)) {
            Path nativeJar = fixture.jar("kotlin-stdlib-2.5.0.jar", Map.of());
            IModFile parent = fixture.owner("kff", nativeJar, "org.jetbrains.kotlin", "kotlin-stdlib", "2.5.0",
                    "[2.5.0,)");
            IModFile nativeCopy = fixture.library(nativeJar, parent);
            IModFile fabric = fixture.generated("kotlin-stdlib-fabric-copy.jar", "org_jetbrains_kotlin_kotlin-stdlib",
                    "2.5.0", "*", null);

            var result = ConnectorLocator.selectCandidates(List.of(fabric), List.of(parent, nativeCopy),
                    List.of(parent), List.of(), EnvType.SERVER);
            assertEquals(List.of(), result.selected());
            assertEquals(Set.of(), result.replacedLibraries());
        }
    }

    @Test
    void honorsSideAndRangeForAGeneratedNativeChild(@TempDir Path root) throws IOException {
        try (var fixture = new Fixture(root)) {
            String id = "test_coords_game-sdk";
            Path nativeJar = fixture.generatedJar("game-sdk-1.0.jar", id, "1.0", "client");
            IModFile parent = fixture.owner("emote", nativeJar, "test.coords", "game-sdk", "1.0", "[1.0,2.0)");
            IModFile child = fixture.stub(nativeJar, parent);
            IModFile tooNew = fixture.generated("alternate-game-sdk-2.0.jar", id, "2.0", "client", null);

            var client = ConnectorLocator.selectCandidates(List.of(tooNew, child), List.of(parent), List.of(parent),
                    List.of(), EnvType.CLIENT);
            assertEquals(List.of(child), client.selected());
            assertEquals(Set.of(child), client.pluginLibraries());

            var server = ConnectorLocator.selectCandidates(List.of(tooNew, child), List.of(parent), List.of(parent),
                    List.of(), EnvType.SERVER);
            assertEquals(List.of(), server.selected());
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final Path root;
        private final List<JarContents> open = new ArrayList<>();

        private Fixture(Path root) {
            this.root = root;
        }

        private IModFile owner(String name, Path nested, String group, String artifact, String version, String range)
                throws IOException {
            String path = "META-INF/jarjar/" + nested.getFileName();
            String metadata = """
                    {"jars":[{"identifier":{"group":"%s","artifact":"%s"},
                    "version":{"range":"%s","artifactVersion":"%s"},"path":"%s"}]}
                    """.formatted(group, artifact, range, version, path);
            String mods = """
                    modLoader="lowcodefml"
                    loaderVersion="[1,)"
                    license="MIT"
                    [[mods]]
                    modId="%s"
                    version="1.0"
                    """.formatted(name);
            Path owner = jar(name + ".jar", Map.of(JarModsDotTomlModFileReader.MODS_TOML, bytes(mods),
                    "META-INF/jarjar/metadata.json", bytes(metadata), path, Files.readAllBytes(nested)));
            return JarModsDotTomlModFileReader.createModFile(contents(owner), ModFileDiscoveryAttributes.DEFAULT);
        }

        private IModFile generated(String name, String id, String version, String side, IModFile parent)
                throws IOException {
            return stub(generatedJar(name, id, version, side), parent);
        }

        private Path generatedJar(String name, String id, String version, String side) throws IOException {
            String metadata = """
                    {"schemaVersion":1,"id":"%s","version":"%s","environment":"%s",
                    "custom":{"fabric-loom:generated":true}}
                    """.formatted(id, version, side);
            return jar(name, Map.of("fabric.mod.json", bytes(metadata)));
        }

        private IModFile stub(Path path, IModFile parent) throws IOException {
            return ConnectorModFileReader.readModFile(contents(path), attributes(parent));
        }

        private IModFile library(Path path, IModFile parent) throws IOException {
            return IModFile.create(contents(path), JarModsDotTomlModFileReader::manifestParser, Type.LIBRARY,
                    attributes(parent));
        }

        private static ModFileDiscoveryAttributes attributes(IModFile parent) {
            return parent == null
                    ? ModFileDiscoveryAttributes.DEFAULT
                    : ModFileDiscoveryAttributes.DEFAULT.withParent(parent);
        }

        private JarContents contents(Path path) throws IOException {
            JarContents contents = JarContents.ofPath(path);
            open.add(contents);
            return contents;
        }

        private Path jar(String name, Map<String, byte[]> entries) throws IOException {
            Path path = root.resolve(name);
            try (var out = new JarOutputStream(Files.newOutputStream(path))) {
                for (var entry : entries.entrySet()) {
                    out.putNextEntry(new JarEntry(entry.getKey()));
                    out.write(entry.getValue());
                    out.closeEntry();
                }
            }
            return path;
        }

        private static byte[] bytes(String value) {
            return value.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public void close() throws IOException {
            for (JarContents contents : open) {
                contents.close();
            }
        }
    }
}
