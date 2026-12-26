package org.sinytra.connector.transformer.transform;

import static cpw.mods.modlauncher.api.LambdaExceptionUtils.uncheck;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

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
        Path inputCache = cachePath(output);
        try {
            if (!CACHE_ENABLED) {
                Files.deleteIfExists(inputCache);
                return new CacheFile(null, null, false);
            }

            String checksum = cacheVersion;
            if (input != null) {
                checksum += "," + MoreFiles.asByteSource(input).hash(Hashing.sha256());
            }

            boolean hit = Files.isRegularFile(output) && Files.isRegularFile(inputCache)
                    && Files.readString(inputCache).equals(cacheStamp(checksum, output));
            if (!hit) {
                // A failed retry must never leave new output paired with an old, valid checksum.
                Files.deleteIfExists(inputCache);
            }
            return new CacheFile(output, checksum, hit);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path cachePath(Path output) {
        return output.resolveSibling(output.getFileName() + ".input");
    }

    private static String cacheStamp(String inputChecksum, Path output) throws IOException {
        return inputChecksum + "," + MoreFiles.asByteSource(output).hash(Hashing.sha256());
    }

    public static void cache(@Nullable Path input, Path output, ServiceRunner action, String cacheVersion) {
        CacheFile cacheFile = getCached(input, output, cacheVersion);
        if (!cacheFile.isUpToDate()) {
            try {
                Files.deleteIfExists(output);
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

    public static class CacheFile {
        private final Path output;
        private final String inputChecksum;
        private boolean isUpToDate;

        private CacheFile(@Nullable Path output, @Nullable String inputChecksum, boolean isUpToDate) {
            this.output = output;
            this.inputChecksum = inputChecksum;
            this.isUpToDate = isUpToDate;
        }

        public boolean isUpToDate() {
            return this.isUpToDate;
        }

        public void save() {
            if (this.output != null) {
                try {
                    Files.writeString(cachePath(this.output), cacheStamp(this.inputChecksum, this.output));
                    this.isUpToDate = true;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
    }

    private TransformerUtil() {
    }
}
