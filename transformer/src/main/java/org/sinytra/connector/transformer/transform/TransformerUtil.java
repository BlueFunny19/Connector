package org.sinytra.connector.transformer.transform;

import static cpw.mods.modlauncher.api.LambdaExceptionUtils.uncheck;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

import com.google.common.hash.Hashing;
import com.google.common.io.MoreFiles;
import cpw.mods.modlauncher.api.ServiceRunner;
import org.jetbrains.annotations.Nullable;
import sun.misc.Unsafe;

public final class TransformerUtil {
    public static final Unsafe UNSAFE = uncheck(() -> {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        return (Unsafe) theUnsafe.get(null);
    });
    public static final String FABRIC_MOD_JSON = "fabric.mod.json";
    public static final String METADATA_MARKER = "connector:active";
    public static final String MODS_TOML = "META-INF/neoforge.mods.toml";
    public static final String AT_PATH = "META-INF/accesstransformer.cfg";
    public static final long ZIP_TIME = 318211200000L;

    private static final boolean CACHE_ENABLED = Boolean.parseBoolean(
            System.getProperty("connector.cache.enabled", "true"));

    public static CacheFile getCached(@Nullable Path input, Path output, String cacheVersion) {
        return getCached(input, output, cacheVersion, null);
    }

    public static CacheFile getCached(@Nullable Path input, Path output, String cacheVersion,
            @Nullable CacheFile companion) {
        try {
            String checksum = cacheVersion;
            if (CACHE_ENABLED && input != null) {
                checksum += "," + digest(input);
            }

            var file = new CacheFile(output, checksum, companion);
            Path stamp = file.stampPath();
            if (CACHE_ENABLED && Files.isRegularFile(output) && Files.isRegularFile(stamp)) {
                String hash = digest(output);
                if (Arrays.equals(Files.readAllBytes(stamp), file.stamp(hash))) {
                    file.outputChecksum = hash;
                    return file;
                }
            }

            // A failed retry must never leave new output paired with an old, valid checksum.
            Files.deleteIfExists(stamp);
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String digest(Path path) throws IOException {
        return MoreFiles.asByteSource(path).hash(Hashing.sha256()).toString();
    }

    public static void replace(Path temporary, Path output) throws IOException {
        try {
            Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static void cache(@Nullable Path input, Path output, ServiceRunner action, String cacheVersion) {
        CacheFile cacheFile = getCached(input, output, cacheVersion);
        if (!cacheFile.isUpToDate()) {
            try {
                cacheFile.discard();
                action.run();
                cacheFile.save();
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
    }

    @SuppressWarnings("unchecked")
    public static <U> U allocateInstance(Class<U> clazz) throws InstantiationException {
        return (U) UNSAFE.allocateInstance(clazz);
    }

    public static final class CacheFile {
        private final Path output;
        private final String inputChecksum;
        @Nullable
        private final CacheFile companion;
        @Nullable
        private String outputChecksum;

        private CacheFile(Path output, String inputChecksum, @Nullable CacheFile companion) {
            this.output = output;
            this.inputChecksum = inputChecksum;
            this.companion = companion;
        }

        private Path stampPath() {
            return this.output.resolveSibling(this.output.getFileName() + ".input");
        }

        private byte[] stamp(String hash) {
            String result = this.inputChecksum + "," + hash;
            if (this.companion != null) {
                // A transformed jar may reference classes generated during the same run.
                String generated = this.companion.outputChecksum;
                result += ",adapter=" + (generated == null ? "none" : generated);
            }
            return result.getBytes(StandardCharsets.UTF_8);
        }

        public boolean isUpToDate() {
            return this.outputChecksum != null;
        }

        public void discard() throws IOException {
            this.outputChecksum = null;
            Files.deleteIfExists(stampPath());
            Files.deleteIfExists(this.output);
        }

        public void save() throws IOException {
            if (CACHE_ENABLED) {
                String hash = digest(this.output);
                Path temporary = Files.createTempFile(this.output.toAbsolutePath().getParent(), "stamp-", ".tmp");
                try {
                    Files.write(temporary, stamp(hash));
                    replace(temporary, stampPath());
                    this.outputChecksum = hash;
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
        }
    }

    private TransformerUtil() {
    }
}
