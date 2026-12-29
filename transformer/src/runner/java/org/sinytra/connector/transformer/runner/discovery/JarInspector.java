package org.sinytra.connector.transformer.runner.discovery;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import net.neoforged.fml.jarcontents.JarContents;

import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.jar.FabricModFileMetadata;
import org.sinytra.connector.transformer.jar.MetadataReader;

public final class JarInspector {
    private final TransformerEnvironment environment;
    private final Path tempDir;

    public JarInspector(TransformerEnvironment environment, Path tempDir) {
        this.environment = environment;
        this.tempDir = tempDir;
    }

    public List<FabricJar> discover(List<Path> sources, List<Path> libraries) throws IOException {
        var pending = new ArrayDeque<Source>(sources.size());
        for (Path source : sources) {
            pending.addLast(new Source(source.toRealPath(), null));
        }

        var seen = new HashSet<Path>();
        var outputNames = new HashSet<String>();
        var discovered = new ArrayList<FabricJar>();
        while (!pending.isEmpty()) {
            Source source = pending.removeFirst();
            Path path = source.path();
            if (!seen.add(path)) {
                continue;
            }

            try (JarContents jar = JarContents.ofPath(path)) {
                if (!jar.containsFile(MetadataReader.FMJ) || MetadataReader.isNeoForgeMod(jar)) {
                    libraries.add(path);
                    continue;
                }

                var metadata = Objects.requireNonNull(MetadataReader.readModMetadata(jar));
                String name = source.outputName();
                discovered.add(new FabricJar(path, uniqueName(name, outputNames),
                        MetadataReader.readJarMetadata(jar, metadata, this.environment)));
                // Only source jars and their declared Fabric children are transformation candidates.
                for (var child : metadata.getJars()) {
                    Path nested = ProbeModDiscoverer.extractJar(jar, child.getFile(), this.tempDir);
                    if (nested != null) {
                        pending.addLast(new Source(nested, name));
                    }
                }
            }
        }
        return discovered;
    }

    private static String uniqueName(String preferred, Set<String> used) {
        String name = preferred;
        for (int i = 2; !used.add(name.toLowerCase(Locale.ROOT)); i++) {
            name = preferred + "-" + i;
        }
        return name;
    }

    private static String fileStem(Path path) {
        String filename = path.getFileName().toString();
        int extension = filename.lastIndexOf('.');
        return extension > 0 ? filename.substring(0, extension) : filename;
    }

    private record Source(Path path, @Nullable String parentName) {
        String outputName() {
            String stem = fileStem(this.path);
            return this.parentName == null ? stem : this.parentName + "$" + stem;
        }
    }

    public record FabricJar(Path path, String outputName, FabricModFileMetadata metadata) {
    }
}
