package org.sinytra.connector.transformer.runner.discovery;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.neoforged.art.api.ClassProvider;

class ProbeModDiscovererTest {
    @Test
    void resolvesMultipleLevelsAndSharesIdenticalCopies(@TempDir Path directory) throws IOException {
        byte[] leaf = jar("content", "first".getBytes(UTF_8));
        byte[] other = jar("content", "second".getBytes(UTF_8));
        byte[] middle = jar("META-INF/jarjar/library.jar", leaf);
        var first = Files.write(directory.resolve("first.jar"), jar("META-INF/jars/middle.jar", middle));
        var duplicate = Files.write(directory.resolve("duplicate.jar"), jar("META-INF/jarjar/library.jar", leaf));
        var distinct = Files.write(directory.resolve("distinct.jar"), jar("META-INF/jarjar/library.jar", other));

        Path temp = directory.resolve("temp");
        var nested = ProbeModDiscoverer.resolveClassPath(List.of(first), temp);
        assertEquals(3, nested.size());
        assertArrayEquals(leaf, Files.readAllBytes(nested.getLast()));

        var all = ProbeModDiscoverer.resolveClassPath(List.of(first, duplicate, distinct), temp);
        assertEquals(6, all.size());
        var libraries = all.stream()
                .filter(path -> path.getFileName().toString().equals("library.jar"))
                .toList();
        assertEquals(2, libraries.size());
        assertNotEquals(libraries.getFirst().getParent(), libraries.getLast().getParent());
        assertArrayEquals(leaf, Files.readAllBytes(libraries.getFirst()));
        assertArrayEquals(other, Files.readAllBytes(libraries.getLast()));
    }

    @Test
    void resolvesOnlyDeclaredLibrariesOutsideStandardFolders(@TempDir Path directory) throws IOException {
        byte[] declared = jar("provider", "first".getBytes(UTF_8));
        var parent = directory.resolve("support.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(parent))) {
            jar.putNextEntry(new JarEntry("fabric.mod.json"));
            jar.write("""
                    {"schemaVersion":1,"id":"support","version":"1","jars":[{"file":"libs/provider.jar"}]}
                    """.getBytes(UTF_8));
            jar.putNextEntry(new JarEntry("libs/provider.jar"));
            jar.write(declared);
            jar.putNextEntry(new JarEntry("libs/unrelated.jar"));
            jar.write(jar("provider", "second".getBytes(UTF_8)));
        }

        var resolved = ProbeModDiscoverer.resolveClassPath(List.of(parent), directory.resolve("temp"));
        assertEquals(2, resolved.size());
        assertArrayEquals(declared, Files.readAllBytes(resolved.getLast()));
    }

    @Test
    void staleFabricMetadataDoesNotHideNativeNestedClasses(@TempDir Path directory) throws IOException {
        String name = ProbeModDiscovererTest.class.getName().replace('.', '/');
        byte[] header;
        try (var input = getClass().getResourceAsStream("/" + name + ".class")) {
            header = input.readAllBytes();
        }

        for (String metadata : List.of("{\"jars\":null}", "{broken", "{\"jars\":[{}]}")) {
            Path library = Files.createTempFile(directory, "support-", ".jar");
            try (var jar = new JarOutputStream(Files.newOutputStream(library))) {
                jar.putNextEntry(new JarEntry("META-INF/neoforge.mods.toml"));
                jar.write("[[mods]]\nmodId=\"support\"\n".getBytes(UTF_8));
                jar.putNextEntry(new JarEntry("fabric.mod.json"));
                jar.write(metadata.getBytes(UTF_8));
                jar.putNextEntry(new JarEntry("META-INF/jars/helper.jar"));
                jar.write(jar(name + ".class", header));
            }

            var resolved = ProbeModDiscoverer.resolveClassPath(List.of(library), directory.resolve("temp"));
            try (var classes = ClassProvider.fromPaths(resolved.toArray(Path[]::new))) {
                assertArrayEquals(header, classes.getClassBytes(name).orElseThrow());
            }
        }
    }

    @Test
    void replacesDamagedNestedFiles(@TempDir Path directory) throws IOException {
        byte[] library = jar("content", "nested".getBytes(UTF_8));
        var parent = Files.write(directory.resolve("parent.jar"), jar("META-INF/jars/library.jar", library));
        var temp = directory.resolve("temp");
        var first = ProbeModDiscoverer.resolveClassPath(List.of(parent), temp);
        Files.write(first.getLast(), new byte[library.length]);

        var restored = ProbeModDiscoverer.resolveClassPath(List.of(parent), temp);

        assertEquals(first, restored);
        assertArrayEquals(library, Files.readAllBytes(restored.getLast()));
    }

    private static byte[] jar(String name, byte[] contents) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(bytes)) {
            jar.putNextEntry(new JarEntry(name));
            jar.write(contents);
        }
        return bytes.toByteArray();
    }
}
