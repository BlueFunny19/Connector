package org.sinytra.connector.transformer.runner.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.concurrent.Callable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.HelpCommand;
import picocli.CommandLine.Option;
import picocli.CommandLine.ScopeType;

import org.sinytra.connector.transformer.runner.PortableTransformerFrontend;
import org.sinytra.connector.transformer.runner.PortableTransformerFrontend.TransformOutput;
import org.sinytra.connector.transformer.transform.TransformerUtil;

@Command(
        name = "probe",
        description = {
                "Analyzes Fabric transformations using client-side mixin configurations.",
                "Probe does not resolve installed dependencies or select mod versions."
        },
        subcommands = {
                HelpCommand.class
        },
        mixinStandardHelpOptions = true)
public class Main implements Callable<Integer> {
    private static final Logger LOGGER = LoggerFactory.getLogger(Main.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    @Option(
            names = "--source",
            arity = "1..*",
            scope = ScopeType.INHERIT,
            description = "Specifies one or more jar paths to transform, primary Fabric mod first",
            required = true)
    List<Path> sources = new ArrayList<>();

    @Option(
            names = "--clean",
            scope = ScopeType.INHERIT,
            description = "Compiled unpatched vanilla jar",
            required = true)
    Path cleanPath;

    @Option(
            names = "--classpath",
            arity = "*",
            scope = ScopeType.INHERIT,
            description = "Specifies transformation classpath")
    List<Path> classPath = new ArrayList<>();

    @Option(
            names = "--game-version",
            scope = ScopeType.INHERIT,
            description = "Specifies the game version used in transformed jar filenames",
            required = true)
    String gameVersion;

    @Option(
            names = "--work-dir",
            scope = ScopeType.INHERIT,
            description = "Directory for transformed jars and analysis reports",
            required = true)
    Path workDir;

    public static void main(String[] args) {
        System.exit(new CommandLine(new Main()).execute(args));
    }

    @Override
    public Integer call() throws IOException {
        LOGGER.info("Running Probe Transformer version {}", getVersion());

        Path directory = Files.createDirectories(workDir).toRealPath();
        Path output = directory.resolve("output.json");
        PortableTransformerFrontend.checkOutputPath(output, sources, cleanPath, classPath);
        Files.deleteIfExists(output);

        Path primarySource = sources.getFirst();
        TransformOutput result;
        try {
            result = new PortableTransformerFrontend().transform(sources, directory, primarySource, cleanPath,
                    classPath, gameVersion);
        } catch (IOException | RuntimeException | LinkageError | ServiceConfigurationError e) {
            LOGGER.error("Cannot analyze {}", primarySource, e);
            writeReport(output, new TransformOutput(false, null));
            return 1;
        }

        writeReport(output, result);
        // A completed analysis reports its outcome in JSON, even when mixins fail.
        return 0;
    }

    private static void writeReport(Path output, TransformOutput result) throws IOException {
        Path temporary = Files.createTempFile(output.getParent(), ".probe-report-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) {
                GSON.toJson(result, writer);
            }
            TransformerUtil.replace(temporary, output);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String getVersion() {
        String ver = Main.class.getPackage().getImplementationVersion();
        return ver == null ? "(unknown)" : ver;
    }
}
