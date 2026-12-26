package org.sinytra.connector.transformer.runner.cli;

import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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

@Command(name = "probe", subcommands = {
        HelpCommand.class
}, mixinStandardHelpOptions = true)
public class Main implements Callable<Integer> {
    private static final Logger LOGGER = LoggerFactory.getLogger(Main.class);

    @Option(names = "--source", arity = "1..*", scope = ScopeType.INHERIT, description = "Specifies one or more jar paths to transform", required = true)
    List<Path> sources = new ArrayList<>();

    @Option(names = "--clean", scope = ScopeType.INHERIT, description = "Compiled unpatched vanilla jar", required = true)
    Path cleanPath;

    @Option(names = "--classpath", arity = "*", scope = ScopeType.INHERIT, description = "Specifies transformation classpath")
    List<Path> classPath = new ArrayList<>();

    @Option(names = "--game-version", scope = ScopeType.INHERIT, description = "Specifies game version used in cache file names", required = true)
    String gameVersion;

    @Option(names = "--work-dir", scope = ScopeType.INHERIT, description = "Where temporary working directories are stored.", required = true)
    Path workDir;

    public static void main(String[] args) {
        int exitCode = new CommandLine(new Main()).execute(args);
        System.exit(exitCode);
    }

    @Override
    public Integer call() throws Exception {
        LOGGER.info("Running Probe Transformer version {}", getVersion());
        Path primarySource = sources.getFirst();
        PortableTransformerFrontend.TransformOutput result = new PortableTransformerFrontend().transform(sources,
                workDir, primarySource, cleanPath, classPath, gameVersion);

        Path output = workDir.resolve("output.json");
        Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        try (Writer writer = Files.newBufferedWriter(output)) {
            gson.toJson(result, writer);
        }

        return result.success() ? 0 : 1;
    }

    private static String getVersion() {
        String ver = Main.class.getPackage().getImplementationVersion();
        return ver == null ? "(unknown)" : ver;
    }
}
