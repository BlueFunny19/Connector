package org.sinytra.connector.transformer.runner;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sinytra.connector.transformer.runner.ProbeTestJars.writeJar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipException;

import com.google.common.base.Throwables;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PortableTransformerFrontendTest {
    @Test
    void identifiesRenamedCoremodsByModuleNameRatherThanFilename(@TempDir Path directory) throws IOException {
        Path unrelated = writeJar(directory.resolve("net.neoforged.neoforge-coremods-sources.jar"), Map.of());
        Path library = writeJar(directory.resolve("library.jar"), Map.of("META-INF/MANIFEST.MF", """
                Manifest-Version: 1.0
                Automatic-Module-Name: neoforge.coremods
                FMLModType: LIBRARY

                """.getBytes(UTF_8)));

        var result = PortableTransformerFrontend.scanNativeLibraries(List.of(unrelated, library));
        assertEquals(library, result.coremods());
    }

    @Test
    void rejectsNonZipCleanInputAsSetupFailure(@TempDir Path directory) throws IOException {
        Path source = writeFabricJar(directory.resolve("source.jar"), "primary");
        Path clean = Files.writeString(directory.resolve("clean.jar"), "not a ZIP archive");
        Path work = directory.resolve("work");

        var error = assertThrows(IOException.class, () -> new PortableTransformerFrontend()
                .transform(List.of(source), work, source, clean, List.of(), "26.3"));

        assertTrue(error.getMessage().contains(clean.toString()));
        assertInstanceOf(ZipException.class, Throwables.getRootCause(error));
    }

    @Test
    void reportsTheRequestedPrimaryRatherThanTheFirstSource(@TempDir Path directory) throws IOException {
        Path first = writeFabricJar(directory.resolve("first.jar"), "first");
        Path primary = writeFabricJar(directory.resolve("primary.jar"), "requested");
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of());
        Path requestedPath = directory.resolve(".").resolve(primary.getFileName());

        var result = new PortableTransformerFrontend().transform(List.of(first, primary), directory.resolve("work"),
                requestedPath, clean, List.of(), "26.3");

        assertTrue(result.success());
        assertEquals("requested", result.primaryModid());
    }

    private static Path writeFabricJar(Path path, String id) throws IOException {
        return writeJar(path, Map.of("fabric.mod.json", """
                {"schemaVersion":1,"id":"%s","version":"1","custom":{"fabric-loom:generated":true}}
                """.formatted(id).getBytes(UTF_8)));
    }
}
