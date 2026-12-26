package org.sinytra.connector.transformer.jar;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModJarMetadataTest {
    @TempDir
    Path directory;

    @Test
    void nativeMetadataWinsEvenIfFabricMetadataIsPresent() throws IOException {
        var mod = inspect("""
                [[mods]]
                modId = "example"
                provides = ["legacy-name"]

                [modproperties.example]
                "fabric:provides" = ["current-name"]

                [[mods]]
                modId = "other"
                """, false);

        assertTrue(mod.neoForge());
        assertFalse(mod.fabric());
        assertEquals(Set.of("example", "other", "legacy-name", "current-name"), mod.nativeIds());
    }

    @Test
    void aPlaceholderDoesNotClaimTheFabricMod() throws IOException {
        var mod = inspect("""
                [properties]
                "connector:placeholder" = true
                [[mods]]
                modId = "placeholder"
                """, false);

        assertTrue(mod.fabric());
        assertFalse(mod.neoForge());
        assertTrue(mod.nativeIds().isEmpty());
    }

    @Test
    void recognizesManifestOnlyNativeLibraries() throws IOException {
        var mod = inspect(null, true);

        assertTrue(mod.neoForge());
        assertFalse(mod.fabric());
    }

    private ModJarMetadata inspect(String toml, boolean library) throws IOException {
        Path input = directory.resolve("mod.jar");
        var manifest = new Manifest();
        var attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (library) {
            attributes.putValue("FMLModType", "GAMELIBRARY");
        }
        try (var jar = new JarOutputStream(Files.newOutputStream(input), manifest)) {
            jar.putNextEntry(new JarEntry("fabric.mod.json"));
            jar.write("{}".getBytes(UTF_8));
            if (toml != null) {
                jar.putNextEntry(new JarEntry("META-INF/neoforge.mods.toml"));
                jar.write(toml.getBytes(UTF_8));
            }
        }
        return ModJarMetadata.read(input);
    }
}
