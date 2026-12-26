package org.sinytra.connector.transformer.runner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A work directory may also contain input jars. Check each destination before invalidating
 * reports or handing a path to the transformer, which replaces files on a cache miss.
 */
public final class ProbeWorkspace {
    private final Path directory;
    private final List<Path> inputs;

    public ProbeWorkspace(Path directory, List<Path> sources, Path clean, List<Path> classPath) {
        this.directory = directory.toAbsolutePath().normalize();
        this.inputs = new ArrayList<>(sources);
        this.inputs.add(clean);
        this.inputs.addAll(classPath);
    }

    Path jar(String filename) throws IOException {
        output(filename + ".input");
        return output(filename);
    }

    public Path output(String filename) throws IOException {
        Path path = this.directory.resolve(filename);
        if (!this.directory.equals(path.getParent())) {
            throw new IOException("Invalid Probe output filename: " + filename);
        }

        if (Files.exists(path)) {
            for (Path input : this.inputs) {
                if (Files.exists(input) && Files.isSameFile(input, path)) {
                    throw new IOException("Probe output would overwrite input: " + input);
                }
            }
        }
        return path;
    }
}
