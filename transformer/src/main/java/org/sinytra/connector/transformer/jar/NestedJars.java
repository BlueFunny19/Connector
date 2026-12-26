package org.sinytra.connector.transformer.jar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

import com.google.common.hash.Hashing;
import com.google.common.hash.HashingInputStream;
import net.fabricmc.loader.impl.metadata.NestedJarEntry;

public final class NestedJars {
    private NestedJars() {
    }

    public static Map<String, Path> extractDeclared(Path parent, Collection<NestedJarEntry> entries, Path directory)
            throws IOException {
        if (entries.isEmpty()) {
            return Map.of();
        }

        Map<String, Path> paths = new LinkedHashMap<>();
        try (var jar = new JarFile(parent.toFile(), false)) {
            for (var entry : entries) {
                var file = jar.getJarEntry(entry.getFile());
                if (file != null && !file.isDirectory()) {
                    paths.put(entry.getFile(), extract(jar, file, directory));
                }
            }
        }
        return paths;
    }

    public static Path extract(JarFile jar, ZipEntry entry, Path directory) throws IOException {
        // Keep the original filename for automatic module names. The digest distinguishes libraries
        // with the same name in different mods and shares identical copies across parents.
        String name = entry.getName().replace('\\', '/');
        String filename = name.substring(name.lastIndexOf('/') + 1);
        if (filename.indexOf(':') >= 0 || !filename.endsWith(".jar")) {
            throw new IOException("Invalid nested jar name " + name + " in " + jar.getName());
        }

        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, "nested-", ".tmp");
        try {
            String checksum;
            try (var stream = new HashingInputStream(Hashing.sha256(), jar.getInputStream(entry))) {
                Files.copy(stream, temporary, StandardCopyOption.REPLACE_EXISTING);
                checksum = stream.hash().toString();
            }

            Path output = directory.resolve(checksum).resolve(filename);
            // A previous extraction may have been interrupted or changed on disk.
            if (!Files.isRegularFile(output) || Files.mismatch(temporary, output) != -1) {
                Files.createDirectories(output.getParent());
                Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
            }
            return output;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
