package org.sinytra.connector.transformer.jar;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sinytra.connector.transformer.runner.ProbeTestJars.writeJar;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.neoforged.fml.jarcontents.JarContents;

class MetadataReaderTest {
    @TempDir
    Path directory;

    @Test
    void generatedMetadataDoesNotMakeARealModIntoAPlainLibrary() throws IOException {
        for (String tool : List.of("fabric-loom", "unimined")) {
            String custom = "\"custom\":{\"" + tool + ":generated\":true}";
            assertTrue(generated(custom, false));
            assertFalse(generated(custom, true));
            assertFalse(generated(custom + ",\"entrypoints\":{\"main\":[\"test.Initializer\"]}", false));
            assertFalse(generated(custom + ",\"mixins\":[\"example.json\"]", false));
            assertFalse(generated(custom + ",\"jars\":[{\"file\":\"nested.jar\"}]", false));
        }
        assertFalse(generated("\"custom\":{\"fabric-loom:generated\":false}", false));
    }

    private boolean generated(String attributes, boolean remap) throws IOException {
        String json = "{\"schemaVersion\":1,\"id\":\"test\",\"version\":\"1\"," + attributes + "}";
        String manifest = "Manifest-Version: 1.0\r\nFabric-Loom-Remap: " + remap + "\r\n\r\n";
        Path file = writeJar(directory.resolve("input.jar"), Map.of("fabric.mod.json", json.getBytes(UTF_8),
                "META-INF/MANIFEST.MF", manifest.getBytes(UTF_8)));
        try (var contents = JarContents.ofPath(file)) {
            return MetadataReader.isGeneratedLibraryJarMetadata(contents.getManifest(),
                    MetadataReader.readModMetadata(contents));
        }
    }
}
