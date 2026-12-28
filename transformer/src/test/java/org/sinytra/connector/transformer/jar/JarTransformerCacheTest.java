package org.sinytra.connector.transformer.jar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.sinytra.connector.transformer.transform.TransformerUtil;

class JarTransformerCacheTest {
    @TempDir
    Path directory;

    @Test
    void externalMappingChangesInvalidateOnlyConsumersOfTheSelectedResource() throws IOException {
        String input = TransformerUtil.digest(Files.writeString(directory.resolve("source.jar"), "source"));
        Path first = Files.createDirectory(directory.resolve("first"));
        Path second = Files.createDirectory(directory.resolve("second"));
        var mappings = List.of("mappings.json");
        var libs = List.of(first, second);
        String missing = JarTransformer.inputFingerprint(input, mappings, libs, new HashMap<>());
        Path fallback = Files.writeString(second.resolve("mappings.json"), "{}");
        String available = JarTransformer.inputFingerprint(input, mappings, libs, new HashMap<>());
        assertNotEquals(missing, available);

        Path preferred = Files.writeString(first.resolve("mappings.json"), "{\"mappings\":{}}");
        var external = new HashMap<String, String>();
        String selected = JarTransformer.inputFingerprint(input, mappings, libs, external);
        assertNotEquals(available, selected);
        assertEquals(Files.readString(preferred), external.get("mappings.json"));
        Files.writeString(fallback, "{\"data\":{}}");
        assertEquals(selected, JarTransformer.inputFingerprint(input, mappings, libs, new HashMap<>()));

        Path output = Files.writeString(directory.resolve("mapped.jar"), "mapped");
        TransformerUtil.getCached(null, output, selected).save();
        Files.writeString(preferred, "{\"mappings\":{\"Test\":{}}}");
        String changed = JarTransformer.inputFingerprint(input, mappings, libs, new HashMap<>());
        assertFalse(TransformerUtil.getCached(null, output, changed).isUpToDate());
    }

    @Test
    void addingAClassThatLinksAnImplementationToAnInterfaceInvalidatesTheOldOutput() throws IOException {
        Path output = directory.resolve("implementation.jar");
        String first = TransformerUtil.digest(Files.writeString(directory.resolve("base.jar"), "implementation"));
        String child = TransformerUtil.digest(Files.writeString(directory.resolve("child.jar"), "subclass"));
        String initial = JarTransformer.inputVersion("client", List.of(first));
        var original = TransformerUtil.getCached(null, output, initial + "," + first);
        Files.writeString(output, "unlinked");
        original.save();

        String linked = JarTransformer.inputVersion("client", List.of(first, child));
        assertFalse(TransformerUtil.getCached(null, output, linked + "," + first).isUpToDate());
    }

    @Test
    void removingOrReplacingAProducerDiscardsSharedClassesAndInvalidatesConsumers() throws IOException {
        Path generated = directory.resolve("generated.jar");
        Path output = directory.resolve("consumer.jar");
        String producer = TransformerUtil.digest(Files.writeString(directory.resolve("producer.jar"), "first"));
        String other = TransformerUtil.digest(Files.writeString(directory.resolve("other.jar"), "second"));
        String consumer = TransformerUtil.digest(Files.writeString(directory.resolve("source.jar"), "input"));
        var original = JarTransformer.inputVersion("client", List.of(producer, consumer));
        for (var next : List.of(List.of(consumer), List.of(other, consumer))) {
            var shared = JarTransformer.generatedCache(generated, original);
            Files.writeString(generated, "adapter");
            shared.save();
            Files.writeString(output, "depends on adapter");
            TransformerUtil.getCached(null, output, consumer, shared).save();

            var cached = JarTransformer.generatedCache(generated, original);
            assertTrue(TransformerUtil.getCached(null, output, consumer, cached).isUpToDate());
            var replaced = JarTransformer.generatedCache(generated, JarTransformer.inputVersion("client", next));
            assertFalse(Files.exists(generated));
            assertFalse(TransformerUtil.getCached(null, output, consumer, replaced).isUpToDate());
        }
    }
}
