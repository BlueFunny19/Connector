package org.sinytra.connector.transformer.runner.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class ProbeCliTest {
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
        assertFalse(report.has("primaryModid"));
    }
}
