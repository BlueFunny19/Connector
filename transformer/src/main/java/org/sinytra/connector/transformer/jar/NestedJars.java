package org.sinytra.connector.transformer.jar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

import com.google.common.hash.Hashing;
import com.google.common.hash.HashingInputStream;

import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;

public final class NestedJars {
    private NestedJars() {
    }

    public static List<Path> extractDeclared(TransformableJar parent, Path directory) throws IOException {
        var entries = parent.modPath().metadata().modMetadata().getJars();
        if (entries.isEmpty()) {
            return List.of();
        }

        List<Path> paths = new ArrayList<>();
        try (var jar = new JarFile(parent.input(), false)) {
            for (var entry : entries) {
                var file = jar.getJarEntry(entry.getFile());
                if (file != null && !file.isDirectory()) {
                    paths.add(extract(jar, file, directory));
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
            if (!Files.isRegularFile(output)) {
                Files.createDirectories(output.getParent());
                Files.move(temporary, output);
            }
            return output;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
