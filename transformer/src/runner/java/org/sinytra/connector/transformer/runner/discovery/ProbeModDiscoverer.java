package org.sinytra.connector.transformer.runner.discovery;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.sinytra.connector.transformer.jar.NestedJars;
import org.sinytra.connector.transformer.transform.TransformerUtil;

public final class ProbeModDiscoverer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ProbeModDiscoverer.class);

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
                Set<String> declared = declaredLibraries(jar);
                var entries = jar.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.endsWith(".jar") && (declared.contains(name)
                            || name.startsWith("META-INF/jarjar/") || name.startsWith("META-INF/jars/"))) {
                        pending.add(NestedJars.extract(jar, entry, directory));
                    }
                }
            }
        }
        return List.copyOf(resolved);
    }

    // A classpath library need not be a loadable mod. Read only its declared archive paths.
    private static Set<String> declaredLibraries(JarFile jar) throws IOException {
        var entry = jar.getJarEntry(TransformerUtil.FABRIC_MOD_JSON);
        if (entry == null) {
            return Set.of();
        }
        try (var reader = new InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8)) {
            var metadata = JsonParser.parseReader(reader);
            if (metadata instanceof JsonObject root) {
                if (!root.has("jars")) {
                    return Set.of();
                }
                if (root.get("jars") instanceof JsonArray jars) {
                    var paths = new HashSet<String>();
                    for (var nested : jars) {
                        if (nested instanceof JsonObject child && child.get("file") instanceof JsonPrimitive file
                                && file.isString()) {
                            paths.add(file.getAsString());
                        } else {
                            LOGGER.warn("Ignoring an invalid nested jar declaration in {}", jar.getName());
                        }
                    }
                    return paths;
                }
            }
            LOGGER.warn("Ignoring invalid Fabric library metadata in {}", jar.getName());
        } catch (JsonSyntaxException e) {
            LOGGER.warn("Cannot parse optional Fabric metadata in {}", jar.getName(), e);
        }
        return Set.of();
    }
}
