package org.sinytra.connector.transformer.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
