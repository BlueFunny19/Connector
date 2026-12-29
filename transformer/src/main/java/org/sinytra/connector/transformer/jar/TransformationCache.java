package org.sinytra.connector.transformer.jar;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import com.google.common.hash.Hasher;
import com.google.common.hash.Hashing;
import com.google.common.io.MoreFiles;
import net.fabricmc.loader.impl.util.SystemProperties;

import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;
import org.sinytra.connector.transformer.transform.TransformerUtil;

/** A generated adapter and its consumers must be reused or rebuilt as one unit. */
final class TransformationCache {
    private final Path generated;
    private final Path marker;
    private final List<TransformableJar> jars;
    private final byte[] inputs;

    TransformationCache(Path generated, String version, List<TransformableJar> jars, List<Path> libraries)
            throws IOException {
        this.generated = generated;
        this.marker = generated.resolveSibling(generated.getFileName() + ".input");
        this.jars = jars;

        Hasher hash = Hashing.sha256().newHasher();
        hash.putString(version, StandardCharsets.UTF_8).putByte((byte) 0);
        hash.putBoolean(Boolean.getBoolean(SystemProperties.DISABLE_ENVIRONMENT_STRIP));
        hash.putInt(libraries.size());
        for (Path library : libraries) {
            hashFile(hash, library);
        }
        for (TransformableJar jar : jars) {
            hash.putString(jar.modPath().path().getFileName().toString(), StandardCharsets.UTF_8).putByte((byte) 0);
            hashFile(hash, jar.input().toPath());
        }
        this.inputs = hash.hash().asBytes();
    }

    boolean isCurrent() throws IOException {
        if (!Files.isRegularFile(this.marker) || Files.size(this.marker) != this.inputs.length * 2L) {
            return false;
        }
        byte[] saved = Files.readAllBytes(this.marker);
        if (!Arrays.equals(saved, 0, this.inputs.length, this.inputs, 0, this.inputs.length)) {
            return false;
        }
        for (TransformableJar jar : this.jars) {
            if (!Files.isRegularFile(jar.modPath().path())) {
                return false;
            }
        }
        return Arrays.equals(saved, this.inputs.length, saved.length, outputs(), 0, this.inputs.length);
    }

    static void invalidate(Path generated) throws IOException {
        Files.deleteIfExists(generated.resolveSibling(generated.getFileName() + ".input"));
        Files.deleteIfExists(generated);
    }

    void save() throws IOException {
        byte[] outputs = outputs();
        Path temp = Files.createTempFile(Files.createDirectories(this.marker.getParent()), "adapter-", ".input");
        try {
            try (var out = Files.newOutputStream(temp)) {
                out.write(this.inputs);
                out.write(outputs);
            }
            TransformerUtil.replace(temp, this.marker);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private byte[] outputs() throws IOException {
        Hasher hash = Hashing.sha256().newHasher();
        for (TransformableJar jar : this.jars) {
            hashFile(hash, jar.modPath().path());
        }
        if (Files.isRegularFile(this.generated)) {
            hashFile(hash, this.generated);
        }
        return hash.hash().asBytes();
    }

    private static void hashFile(Hasher hash, Path file) throws IOException {
        hash.putBytes(MoreFiles.asByteSource(file).hash(Hashing.sha256()).asBytes());
    }
}
