package org.sinytra.connector.transformer.runner.discovery;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.jar.JarFile;

import org.sinytra.connector.transformer.jar.NestedJars;

public final class ProbeModDiscoverer {
    private ProbeModDiscoverer() {
    }

    public static List<Path> resolveClassPath(List<Path> paths, Path directory) throws IOException {
        var pending = new ArrayDeque<>(paths);
        var resolved = new LinkedHashSet<Path>();

        while (!pending.isEmpty()) {
            Path path = pending.removeFirst();
            if (!resolved.add(path) || Files.isDirectory(path)) {
                continue;
            }

            try (var jar = new JarFile(path.toFile(), false)) {
                var entries = jar.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.endsWith(".jar")
                            && (name.startsWith("META-INF/jarjar/") || name.startsWith("META-INF/jars/"))) {
                        pending.add(NestedJars.extract(jar, entry, directory));
                    }
                }
            }
        }
        return List.copyOf(resolved);
    }
}
