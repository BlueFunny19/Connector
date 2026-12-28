package org.sinytra.connector.transformer.runner.cli;

import java.io.IOException;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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

import org.sinytra.connector.transformer.runner.PortableTransformerFrontend;
import org.sinytra.connector.transformer.runner.PortableTransformerFrontend.TransformOutput;
import org.sinytra.connector.transformer.runner.ProbeWorkspace;

@Command(name = "probe", subcommands = HelpCommand.class, mixinStandardHelpOptions = true)
public class Main implements Callable<Integer> {
    private static final Logger LOGGER = LoggerFactory.getLogger(Main.class);

    @Option(names = "--source", arity = "1..*", description = "Jars, primary Fabric mod first", required = true)
    List<Path> sources = new ArrayList<>();

    @Option(names = "--clean", description = "Compiled unpatched vanilla jar", required = true)
    Path cleanPath;

    @Option(names = "--classpath", arity = "*", description = "Bytecode lookup only; does not load plugins")
    List<Path> classPath = new ArrayList<>();

    @Option(names = "--game-version", description = "Game version used in output filenames", required = true)
    String gameVersion;

    @Option(names = "--work-dir", description = "Directory for jars and report", required = true)
    Path workDir;

    public static void main(String[] args) {
        int exitCode = new CommandLine(new Main()).execute(args);
        System.exit(exitCode);
    }

    @Override
    public Integer call() throws Exception {
        LOGGER.info("Running Probe Transformer version {}", getVersion());
        Files.createDirectories(workDir);
        var workspace = new ProbeWorkspace(workDir, sources, cleanPath, classPath);
        try (var channel = FileChannel.open(workspace.output("cache.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE); var lock = channel.tryLock()) {
            if (lock == null) {
                throw new IOException("Probe work directory already in use: " + workDir);
            }
            return analyze(workspace);
        }
    }

    private int analyze(ProbeWorkspace workspace) throws IOException {
        Path output = workspace.output("output.json");
        Files.deleteIfExists(output);

        Path primarySource = sources.getFirst();
        TransformOutput result;
        try {
            result = new PortableTransformerFrontend().transform(sources, workDir, primarySource, cleanPath,
                    classPath, gameVersion);
        } catch (IOException | RuntimeException | ServiceConfigurationError e) {
            LOGGER.error("Cannot analyze {}", primarySource, e);
            result = new TransformOutput(false, null);
        }

        Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        var report = gson.toJsonTree(result).getAsJsonObject();
        report.addProperty("dependenciesChecked", false);
        try (Writer writer = Files.newBufferedWriter(output)) {
            gson.toJson(report, writer);
        }

        return result.success() ? 0 : 1;
    }

    private static String getVersion() {
        String ver = Main.class.getPackage().getImplementationVersion();
        return ver == null ? "(unknown)" : ver;
    }
}
