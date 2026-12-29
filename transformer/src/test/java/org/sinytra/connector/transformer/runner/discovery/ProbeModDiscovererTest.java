package org.sinytra.connector.transformer.runner.discovery;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.sinytra.connector.transformer.runner.ProbeTestJars.jarBytes;
import static org.sinytra.connector.transformer.runner.ProbeTestJars.writeJar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.sinytra.connector.transformer.runner.PortableRuntimeEnvironment;

class ProbeModDiscovererTest {
    @TempDir
    Path directory;

    @Test
    void resolvesTransitiveLibrariesAndDistinguishesEqualFilenames() throws IOException {
        byte[] leaf = jarBytes(Map.of("payload", "one".getBytes(UTF_8)));
        byte[] distinct = jarBytes(Map.of("payload", "two".getBytes(UTF_8)));
        byte[] middle = jarBytes(Map.of("META-INF/jarjar/library.jar", leaf));
        Path first = writeJar(directory.resolve("first.jar"), Map.of("META-INF/jars/middle.jar", middle));
        Path second = writeJar(directory.resolve("second.jar"), Map.of("META-INF/jarjar/library.jar", distinct));
        Path duplicate = writeJar(directory.resolve("duplicate.jar"), Map.of("META-INF/jarjar/library.jar", leaf));

        Path extraction = directory.resolve("nested");
        var resolved = ProbeModDiscoverer.resolveClassPath(List.of(first, second, duplicate), extraction);
        assertEquals(List.of(first, second, duplicate), resolved.subList(0, 3));
        assertEquals(6, resolved.size());
        var libraries = resolved.stream().filter(path -> path.getFileName().toString().equals("library.jar")).toList();
        assertEquals(2, libraries.size());
        assertNotEquals(libraries.getFirst().getParent(), libraries.getLast().getParent());
        assertArrayEquals(distinct, Files.readAllBytes(libraries.getFirst()));
        assertArrayEquals(leaf, Files.readAllBytes(libraries.getLast()));
    }

    @Test
    void resolvesTheSameNestedLibrariesFromAnArchiveAndAnExplodedClasspath() throws IOException {
        byte[] leaf = jarBytes(Map.of("payload", "leaf".getBytes(UTF_8)));
        byte[] middle = jarBytes(Map.of("META-INF/jarjar/leaf.jar", leaf));
        byte[] selected = jarBytes(Map.of("payload", "selected".getBytes(UTF_8)));
        var entries = Map.of(
                "fabric.mod.json", """
                        {"jars":[{"file":"lib/selected.jar"},{"file":"../outside.jar"}]}
                        """.getBytes(UTF_8),
                "META-INF/jarjar/first.jar", leaf,
                "META-INF/jars/middle.jar", middle,
                "lib/selected.jar", selected,
                "lib/ignored.jar", leaf);
        Path archive = writeJar(directory.resolve("library.jar"), entries);
        Path exploded = Files.createDirectory(directory.resolve("exploded"));
        for (var entry : entries.entrySet()) {
            Path file = exploded.resolve(entry.getKey());
            Files.createDirectories(file.getParent());
            Files.write(file, entry.getValue());
        }
        Files.write(directory.resolve("outside.jar"), leaf);

        Path extraction = directory.resolve("nested");
        var archived = ProbeModDiscoverer.resolveClassPath(List.of(archive), extraction);
        var unpacked = ProbeModDiscoverer.resolveClassPath(List.of(exploded.resolve("."), exploded), extraction);

        assertEquals(exploded.toRealPath(), unpacked.getFirst());
        assertEquals(List.of("first.jar", "middle.jar", "selected.jar", "leaf.jar"),
                unpacked.subList(1, unpacked.size())
                        .stream().map(path -> path.getFileName().toString()).toList());
        assertEquals(archived.subList(1, archived.size()), unpacked.subList(1, unpacked.size()));
    }

    @Test
    void keepsStandardLibrariesWhenOptionalMetadataIsInvalid() throws IOException {
        byte[] library = jarBytes(Map.of("payload", "library".getBytes(UTF_8)));
        Path extraction = directory.resolve("nested");
        Path parent = directory.resolve("parent.jar");
        for (String metadata : List.of("{broken", "{\"jars\":null}", "{\"jars\":[{}, {\"file\":\"../bad.jar\"}]}")) {
            writeJar(parent, Map.of(
                    "fabric.mod.json", metadata.getBytes(UTF_8),
                    "META-INF/jarjar/library.jar", library));
            var resolved = ProbeModDiscoverer.resolveClassPath(List.of(parent), extraction);
            assertEquals(2, resolved.size());
            assertArrayEquals(library, Files.readAllBytes(resolved.getLast()));
        }
    }

    @Test
    void restoresDamagedExtractedJarsAndReadsExplicitDeclarations() throws IOException {
        byte[] library = jarBytes(Map.of("payload", "library".getBytes(UTF_8)));
        Path parent = writeJar(directory.resolve("parent.jar"), Map.of(
                "fabric.mod.json", "{\"jars\":[{\"file\":\"lib/selected.jar\"}]}".getBytes(UTF_8),
                "lib/selected.jar", library,
                "lib/ignored.jar", library));
        Path extraction = directory.resolve("nested");
        var original = ProbeModDiscoverer.resolveClassPath(List.of(parent), extraction);
        assertEquals(2, original.size());
        assertEquals("selected.jar", original.getLast().getFileName().toString());
        Files.write(original.getLast(), new byte[library.length]);

        var restored = ProbeModDiscoverer.resolveClassPath(List.of(parent), extraction);

        assertEquals(original, restored);
        assertArrayEquals(library, Files.readAllBytes(restored.getLast()));
    }

    @Test
    void recognizesFabricAndPlainNestedJarsWithTheSameName() throws IOException {
        byte[] childOne = jarBytes(Map.of("fabric.mod.json", """
                {"schemaVersion":1,"id":"child_one","version":"1","jars":[{"file":"lib/helper.jar"}]}
                """.getBytes(UTF_8), "lib/helper.jar", jarBytes(Map.of("payload", "plain".getBytes(UTF_8)))));
        byte[] childTwo = jarBytes(Map.of("fabric.mod.json", """
                {"schemaVersion":1,"id":"child_two","version":"1"}
                """.getBytes(UTF_8)));
        Path parent = writeJar(directory.resolve("parent.jar"), Map.of(
                "fabric.mod.json", """
                        {"schemaVersion":1,"id":"parent","version":"1","jars":[
                            {"file":"a/child.jar"},{"file":"b/child.jar"},{"file":"missing.jar"}
                        ]}
                        """.getBytes(UTF_8),
                "a/child.jar", childOne,
                "b/child.jar", childTwo));
        var environment = new PortableRuntimeEnvironment(directory, directory.resolve("audit_log.txt"),
                directory.resolve("clean.jar"), directory.resolve("generated.jar"), "26.3");
        var libraries = new ArrayList<Path>();

        var discovered = new JarInspector(environment, directory.resolve("nested")).discover(List.of(parent),
                libraries);

        assertEquals(List.of("parent", "child_one", "child_two"), discovered.stream()
                .map(jar -> jar.metadata().modMetadata().getId()).toList());
        assertEquals(Set.of("parent", "parent$child", "parent$child-2"), discovered.stream()
                .map(JarInspector.FabricJar::outputName).collect(Collectors.toSet()));
        assertEquals(1, libraries.size());
        assertEquals("helper.jar", libraries.getFirst().getFileName().toString());
    }
}
