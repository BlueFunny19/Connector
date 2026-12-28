package org.sinytra.connector.transformer.runner.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import org.sinytra.connector.transformer.runner.PortableRuntimeEnvironment;
import org.sinytra.connector.transformer.runner.ProbeWorkspace;

class ProbeCliTest {
    @Test
    void protectsSourceCleanAndClasspathFilesInTheWorkDirectory(@TempDir Path directory) throws IOException {
        Path original = Files.writeString(directory.resolve("generated.jar"), "original");
        Path clean = Files.writeString(directory.resolve("clean.jar"), "clean");
        Path dependency = Files.writeString(directory.resolve("lib_mapped_moj_1.21.1.jar"), "dependency");
        var workspace = new ProbeWorkspace(directory, List.of(original), clean, List.of(dependency));

        assertThrows(IOException.class, () -> new PortableRuntimeEnvironment(workspace, clean, "1.21.1"));
        assertThrows(IOException.class, () -> workspace.output("clean.jar"));
        assertThrows(IOException.class, () -> workspace.output("../outside.jar"));

        assertThrows(IOException.class, () -> workspace.output(dependency.getFileName().toString()));
        assertEquals("original", Files.readString(original));
        assertEquals("dependency", Files.readString(dependency));
    }

    @Test
    void aCompetingRunDoesNotReplaceTheActiveReport(@TempDir Path directory) throws IOException {
        Path output = Files.writeString(directory.resolve("output.json"), "active");
        Path lockFile = Files.createFile(directory.resolve("cache.lock"));
        try (var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE); var lock = channel.lock()) {
            int status = new CommandLine(new Main()).execute(
                    "--source", directory.resolve("mod.jar").toString(),
                    "--clean", directory.resolve("absent.jar").toString(),
                    "--game-version", "1.21.1",
                    "--work-dir", directory.toString());
            assertEquals(1, status);
            assertEquals("active", Files.readString(output));
        }
    }

    @Test
    void replacesPreviousSuccessOnDiscoveryFailure(@TempDir Path directory) throws IOException {
        Path output = Files.writeString(directory.resolve("output.json"), """
                {"success":true,"primaryModid":"previous"}
                """);

        int status = new CommandLine(new Main()).execute(
                "--source", directory.resolve("mod.jar").toString(),
                "--clean", directory.resolve("absent.jar").toString(),
                "--game-version", "1.21.1",
                "--work-dir", directory.toString());

        var report = JsonParser.parseString(Files.readString(output)).getAsJsonObject();
        assertEquals(1, status);
        assertFalse(report.get("success").getAsBoolean());
        assertFalse(report.get("dependenciesChecked").getAsBoolean());
        assertFalse(report.has("primaryModid"));
    }
}
