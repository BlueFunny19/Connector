package org.sinytra.connector.transformer.runner.discovery;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import com.google.common.hash.Hashing;
import com.google.common.hash.HashingInputStream;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import com.mojang.logging.LogUtils;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarcontents.JarResource;

import org.sinytra.connector.transformer.transform.TransformerUtil;

public final class ProbeModDiscoverer {
    private static final Logger LOGGER = LogUtils.getLogger();

    private ProbeModDiscoverer() {
    }

    public static List<Path> resolveClassPath(List<Path> paths, Path tempDir) throws IOException {
        var resolved = new ArrayList<Path>(paths.size());
        var seen = new HashSet<Path>();
        for (Path path : paths) {
            Path realPath = path.toRealPath();
            if (seen.add(realPath)) {
                resolved.add(realPath);
            }
        }

        // Keep explicit roots ahead of embedded libraries. Probe uses these for class lookup, not version resolution.
        for (int i = 0; i < resolved.size(); i++) {
            try (JarContents jar = JarContents.ofPath(resolved.get(i))) {
                var entries = new TreeSet<String>();
                jar.visitContent("META-INF", (entry, _) -> {
                    if (entry.endsWith(".jar")
                            && (entry.startsWith("META-INF/jarjar/") || entry.startsWith("META-INF/jars/"))) {
                        entries.add(entry);
                    }
                });
                for (String entry : entries) {
                    addLibrary(jar, entry, tempDir, seen, resolved);
                }
                for (String entry : declaredLibraries(jar)) {
                    if (entries.add(entry)) {
                        addLibrary(jar, entry, tempDir, seen, resolved);
                    }
                }
            }
        }
        return resolved;
    }

    private static void addLibrary(JarContents jar, String entry, Path tempDir, Set<Path> seen, List<Path> resolved)
            throws IOException {
        Path nested = extractJar(jar, entry, tempDir);
        if (nested != null && seen.add(nested)) {
            resolved.add(nested);
        }
    }

    @Nullable
    static Path extractJar(JarContents jar, String entry, Path tempDir) throws IOException {
        JarResource resource;
        try {
            resource = jar.get(entry);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Ignoring invalid nested jar path {} in {}", entry, jar.getPrimaryPath());
            return null;
        }
        return resource == null ? null : extractNestedJar(entry, resource, tempDir);
    }

    // Classpath entries need not be Fabric mods. Read only their optional archive paths.
    private static List<String> declaredLibraries(JarContents jar) throws IOException {
        JarResource metadata = jar.get(TransformerUtil.FABRIC_MOD_JSON);
        if (metadata == null) {
            return List.of();
        }
        try (var reader = metadata.bufferedReader()) {
            if (JsonParser.parseReader(reader) instanceof JsonObject root) {
                if (!root.has("jars")) {
                    return List.of();
                }
                if (root.get("jars") instanceof JsonArray jars) {
                    var entries = new ArrayList<String>();
                    for (var nested : jars) {
                        if (nested instanceof JsonObject child && child.get("file") instanceof JsonPrimitive file
                                && file.isString() && file.getAsString().endsWith(".jar")) {
                            entries.add(file.getAsString());
                        } else {
                            LOGGER.warn("Ignoring an invalid nested jar declaration in {}", jar.getPrimaryPath());
                        }
                    }
                    return entries;
                }
            }
            LOGGER.warn("Ignoring invalid Fabric library metadata in {}", jar.getPrimaryPath());
        } catch (JsonSyntaxException e) {
            LOGGER.warn("Cannot parse optional Fabric metadata in {}", jar.getPrimaryPath(), e);
        }
        return List.of();
    }

    // Based on NeoForge's JarInJarDependencyLocator.
    /*
     * Copyright (c) Forge Development LLC and contributors
     * SPDX-License-Identifier: LGPL-2.1-only
     */
    private static Path extractNestedJar(String entry, JarResource resource, Path tempDir) throws IOException {
        String normalized = entry.replace('\\', '/');
        String filename = normalized.substring(normalized.lastIndexOf('/') + 1);
        if (filename.isEmpty() || filename.equals(".") || filename.equals("..") || filename.indexOf(':') >= 0) {
            throw new IOException("Invalid nested jar name: " + entry);
        }

        Files.createDirectories(tempDir);
        Path temporary = Files.createTempFile(tempDir, ".nested-", ".tmp");
        try {
            String checksum;
            try (var input = new HashingInputStream(Hashing.sha256(), resource.open())) {
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
                checksum = input.hash().toString();
            }

            // Keep the name used for module discovery, without collisions between different archives.
            Path output = tempDir.resolve(checksum).resolve(filename);
            if (!Files.isRegularFile(output) || Files.mismatch(temporary, output) != -1) {
                Files.createDirectories(output.getParent());
                TransformerUtil.replace(temporary, output);
            }
            return output;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
