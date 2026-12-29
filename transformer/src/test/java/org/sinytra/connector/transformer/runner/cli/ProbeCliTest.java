package org.sinytra.connector.transformer.runner.cli;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sinytra.connector.transformer.runner.ProbeTestJars.jarBytes;
import static org.sinytra.connector.transformer.runner.ProbeTestJars.writeJar;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class ProbeCliTest {
    @TempDir
    Path directory;

    @Test
    void handlesHelpAndRejectsAnEmptySourceOption() {
        Path work = directory.resolve("work");

        assertEquals(0, execute("--help"));
        assertEquals(2, execute("--source", "--clean", "vanilla.jar", "--game-version", "26.3",
                "--work-dir", work.toString()));
        assertFalse(Files.exists(work));
    }

    @Test
    void replacesStaleReportsAndGeneratedArtifactsAfterInvalidInput() throws IOException {
        Path work = Files.createDirectory(directory.resolve("work"));
        Path report = Files.writeString(work.resolve("output.json"), "{\"success\":true,\"primaryModid\":\"old\"}");
        Path audit = Files.writeString(work.resolve("audit_log.txt"), "previous audit");
        Path generated = Files.writeString(work.resolve("generated.jar"), "previous jar");
        Path stamp = Files.writeString(work.resolve("generated.jar.input"), "previous key");
        Path unrelated = Files.writeString(work.resolve("other_tx_26.3.jar"), "unrelated");
        Path source = writeFabricJar(directory.resolve("source.jar"), "primary", "payload");

        assertEquals(1, execute(args(work, directory.resolve("missing-clean.jar"), List.of(source))));

        assertFalse(readReport(report).get("success").getAsBoolean());
        assertFalse(readReport(report).has("primaryModid"));
        assertFalse(Files.exists(audit));
        assertFalse(Files.exists(generated));
        assertFalse(Files.exists(stamp));
        assertEquals("unrelated", Files.readString(unrelated));
    }

    @Test
    void reportsSetupFailureForNonZipCleanInput() throws IOException {
        Path work = directory.resolve("work");
        Path clean = Files.writeString(directory.resolve("clean.jar"), "not a ZIP archive");
        Path source = writeFabricJar(directory.resolve("source.jar"), "primary", "payload");

        assertEquals(1, execute(args(work, clean, List.of(source))));

        var report = readReport(work.resolve("output.json"));
        assertFalse(report.get("success").getAsBoolean());
        assertFalse(report.has("primaryModid"));
        assertFalse(Files.exists(work.resolve("source_tx_26.3.jar")));
    }

    @Test
    void reportsSetupFailureForCleanZipWithDotPathComponent() throws IOException {
        Path work = directory.resolve("work");
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of("./net/minecraft/Probe.class", new byte[0]));
        Path source = writeFabricJar(directory.resolve("source.jar"), "primary", "payload");

        assertEquals(1, execute(args(work, clean, List.of(source))));

        var report = readReport(work.resolve("output.json"));
        assertFalse(report.get("success").getAsBoolean());
        assertFalse(report.has("primaryModid"));
        assertFalse(Files.exists(work.resolve("source_tx_26.3.jar")));
    }

    @Test
    void protectsInputsThatCoincideWithReservedOutputs() throws IOException {
        Path work = Files.createDirectory(directory.resolve("work"));
        Path clean = writeJar(work.resolve("generated.jar"), Map.of());
        Path source = writeFabricJar(directory.resolve("source.jar"), "primary", "payload");
        byte[] cleanBytes = Files.readAllBytes(clean);

        assertEquals(1, execute(args(work, clean, List.of(source))));
        assertArrayEquals(cleanBytes, Files.readAllBytes(clean));

        Path report = writeJar(work.resolve("output.json"), Map.of());
        byte[] reportBytes = Files.readAllBytes(report);
        assertEquals(1, execute(args(work, clean, List.of(source), report)));
        assertArrayEquals(reportBytes, Files.readAllBytes(report));
    }

    @Test
    void preservesAnExplodedClasspathAtAReservedOutputPath() throws IOException {
        Path work = Files.createDirectory(directory.resolve("work"));
        Path library = Files.createDirectory(work.resolve("audit_log.txt"));
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of());
        Path source = writeFabricJar(directory.resolve("source.jar"), "primary", "payload");

        assertEquals(1, execute(args(work, clean, List.of(source), library)));
        assertTrue(Files.isDirectory(library));
    }

    @Test
    void rejectsGameVersionsThatAreNotFilenameComponents() throws IOException {
        Path source = writeFabricJar(directory.resolve("source.jar"), "primary", "payload");
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of());
        Path work = directory.resolve("work");

        assertEquals(1, execute("--source", source.toString(), "--clean", clean.toString(),
                "--game-version", "../../26.3", "--work-dir", work.toString()));
        assertFalse(readReport(work.resolve("output.json")).get("success").getAsBoolean());
    }

    @Test
    void reportsACompletedFailedAnalysisForPrimaryProvidedByTransitiveNativeLibrary() throws IOException {
        Path source = writeFabricJar(directory.resolve("source.jar"), "primary-mod", "payload");
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of());
        byte[] nativeMod = jarBytes(Map.of("META-INF/neoforge.mods.toml", """
                license="MIT"
                [[mods]]
                modId="replacement"
                version="1"
                [modproperties.replacement]
                "fabric:provides"=["primary-mod"]
                """.getBytes(UTF_8)));
        byte[] middle = jarBytes(Map.of("META-INF/jarjar/native.jar", nativeMod));
        Path library = writeJar(directory.resolve("library.jar"), Map.of("META-INF/jars/middle.jar", middle));
        Path work = directory.resolve("work");

        assertEquals(0, execute(args(work, clean, List.of(source))));
        assertEquals("payload", readPayload(work.resolve("source_tx_26.3.jar")));
        assertEquals(0, execute(args(work, clean, List.of(source), library)));

        var report = readReport(work.resolve("output.json"));
        assertFalse(report.get("success").getAsBoolean());
        assertEquals("primary-mod", report.get("primaryModid").getAsString());
        try (var files = Files.list(work)) {
            assertEquals(List.of("output.json"), files.map(path -> path.getFileName().toString()).toList());
        }
    }

    @Test
    void reportsTheOriginalPrimaryIdWhenANativeModProvidesItsNormalizedId() throws IOException {
        Path source = writeFabricJar(directory.resolve("source.jar"), "primary-mod", "payload");
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of());
        Path library = Files.createDirectory(directory.resolve("library"));
        Files.writeString(library.resolve("fabric.mod.json"), """
                {"jars":[{"file":"lib/native.jar"}]}
                """);
        writeJar(Files.createDirectory(library.resolve("lib")).resolve("native.jar"), Map.of(
                "META-INF/neoforge.mods.toml", """
                        license="MIT"
                        [[mods]]
                        modId="primary_mod"
                        version="1"
                        """.getBytes(UTF_8)));
        Path work = directory.resolve("work");

        assertEquals(0, execute(args(work, clean, List.of(source), library)));

        var report = readReport(work.resolve("output.json"));
        assertFalse(report.get("success").getAsBoolean());
        assertEquals("primary-mod", report.get("primaryModid").getAsString());
        assertFalse(Files.exists(work.resolve("source_tx_26.3.jar")));
    }

    @Test
    void transformsOnlyModsNotProvidedByNativeAliases() throws IOException {
        Path primary = writeFabricJar(directory.resolve("primary.jar"), "primary-mod", "primary");
        Path secondary = writeFabricJar(directory.resolve("secondary.jar"), "secondary-mod", "secondary");
        Path reserved = writeFabricJar(directory.resolve("reserved.jar"), "class", "reserved");
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of());
        Path library = Files.createDirectory(directory.resolve("library"));
        Path nested = Files.createDirectories(library.resolve("META-INF/jarjar"));
        writeJar(nested.resolve("native.jar"), Map.of("META-INF/neoforge.mods.toml", """
                license="MIT"
                [[mods]]
                modId="replacement"
                version="1"
                [modproperties.replacement]
                "fabric:provides"=["secondary_mod","class_nojpms"]
                """.getBytes(UTF_8)));
        Path work = directory.resolve("work");

        var sources = List.of(primary, secondary, reserved);
        assertEquals(0, execute(args(work, clean, sources)));
        assertEquals("secondary", readPayload(work.resolve("secondary_tx_26.3.jar")));
        assertEquals("reserved", readPayload(work.resolve("reserved_tx_26.3.jar")));
        assertEquals(0, execute(args(work, clean, sources, library.resolve("."), library)));

        var report = readReport(work.resolve("output.json"));
        assertTrue(report.get("success").getAsBoolean());
        assertEquals("primary-mod", report.get("primaryModid").getAsString());
        assertEquals("primary", readPayload(work.resolve("primary_tx_26.3.jar")));
        assertFalse(Files.exists(work.resolve("secondary_tx_26.3.jar")));
        assertFalse(Files.exists(work.resolve("reserved_tx_26.3.jar")));
    }

    @Test
    void ignoresFabricPlaceholdersAndAcceptsNonModuleFilenames() throws IOException {
        Path source = writeFabricJar(directory.resolve("true.jar"), "primary", "payload");
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of());
        byte[] placeholder = jarBytes(Map.of(
                "fabric.mod.json", """
                        {"schemaVersion":1,"id":"embedded","version":"1"}
                        """.getBytes(UTF_8),
                "META-INF/neoforge.mods.toml", """
                        [properties]
                        "connector:placeholder"=true
                        """.getBytes(UTF_8)));
        Path library = writeJar(directory.resolve("false.jar"), Map.of("META-INF/jars/fabric.jar", placeholder));
        Path work = directory.resolve("work");

        assertEquals(0, execute(args(work, clean, List.of(source), library)));
        assertTrue(readReport(work.resolve("output.json")).get("success").getAsBoolean());
        assertEquals("payload", readPayload(work.resolve("true_tx_26.3.jar")));
    }

    @Test
    void rerunsWithoutClasspathAndWritesDistinctJarsForEqualSourceNames() throws IOException {
        Path clean = writeJar(directory.resolve("clean.jar"), Map.of());
        Path first = writeFabricJar(Files.createDirectory(directory.resolve("one")).resolve("mod.jar"),
                "primary", "one");
        Path second = writeFabricJar(Files.createDirectory(directory.resolve("two")).resolve("mod.jar"),
                "secondary", "two");
        Path work = directory.resolve("work");
        String[] command = args(work, clean, List.of(first, second));

        assertEquals(0, execute(command));
        Path reportPath = work.resolve("output.json");
        var report = readReport(reportPath);
        assertTrue(report.get("success").getAsBoolean());
        assertEquals("primary", report.get("primaryModid").getAsString());
        assertEquals("one", readPayload(work.resolve("mod_tx_26.3.jar")));
        assertEquals("two", readPayload(work.resolve("mod-2_tx_26.3.jar")));

        Path audit = Files.writeString(work.resolve("audit_log.txt"), "stale audit");
        Files.writeString(work.resolve("mod_tx_26.3.jar"), "stale transformed jar");
        Files.writeString(reportPath, "{\"success\":false,\"primaryModid\":\"old\"}");

        assertEquals(0, execute(command));
        assertEquals(report, readReport(reportPath));
        assertEquals("one", readPayload(work.resolve("mod_tx_26.3.jar")));
        assertEquals("two", readPayload(work.resolve("mod-2_tx_26.3.jar")));
        assertNotEquals("stale audit", Files.readString(audit));
    }

    private static Path writeFabricJar(Path path, String id, String payload) throws IOException {
        return writeJar(path, Map.of(
                "fabric.mod.json", """
                        {"schemaVersion":1,"id":"%s","version":"1","custom":{"fabric-loom:generated":true}}
                        """.formatted(id).getBytes(UTF_8),
                "payload.txt", payload.getBytes(UTF_8)));
    }

    private static String readPayload(Path path) throws IOException {
        try (var jar = new JarFile(path.toFile()); var input = jar.getInputStream(jar.getJarEntry("payload.txt"))) {
            return new String(input.readAllBytes(), UTF_8);
        }
    }

    private static JsonObject readReport(Path path) throws IOException {
        try (var input = Files.newBufferedReader(path)) {
            return JsonParser.parseReader(input).getAsJsonObject();
        }
    }

    private static String[] args(Path work, Path clean, List<Path> sources, Path... libraries) {
        var args = new ArrayList<>(List.of("--clean", clean.toString(), "--game-version", "26.3",
                "--work-dir", work.toString(), "--source"));
        for (Path source : sources) {
            args.add(source.toString());
        }
        if (libraries.length != 0) {
            args.add("--classpath");
            for (Path library : libraries) {
                args.add(library.toString());
            }
        }
        return args.toArray(String[]::new);
    }

    private static int execute(String... args) {
        var output = new PrintWriter(new StringWriter());
        return new CommandLine(new Main()).setOut(output).setErr(output).execute(args);
    }
}
