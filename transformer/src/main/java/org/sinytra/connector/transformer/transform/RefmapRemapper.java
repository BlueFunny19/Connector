package org.sinytra.connector.transformer.transform;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.ProviderNotFoundException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.mojang.logging.LogUtils;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

public final class RefmapRemapper {
    private RefmapRemapper() {
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final String INTERMEDIARY_MAPPING_ENV = "named:intermediary";
    private static final String MOJ_MAPPING_ENV = "mojang";

    public record RefmapFiles(MappingAwareReferenceMapper.SimpleRefmap merged,
            Map<String, MappingAwareReferenceMapper.SimpleRefmap> files) {
    }

    public static RefmapFiles processRefmaps(Path input, Collection<String> refmaps,
            MappingAwareReferenceMapper remapper, List<Path> libs) throws IOException {
        MappingAwareReferenceMapper.SimpleRefmap results = new MappingAwareReferenceMapper.SimpleRefmap(Map.of(),
                Map.of());
        Map<String, MappingAwareReferenceMapper.SimpleRefmap> refmapFiles = new HashMap<>();
        try (FileSystem fs = FileSystems.newFileSystem(input)) {
            for (String refmap : refmaps) {
                Path refmapPath = fs.getPath(refmap);
                String data = Files.isRegularFile(refmapPath)
                        ? Files.readString(refmapPath)
                        : findRefmapOnClasspath(refmap, input, libs);
                if (data != null) {
                    MappingAwareReferenceMapper.SimpleRefmap remapped = remapRefmapInPlace(data, remapper);
                    refmapFiles.put(refmap, remapped);
                    results = results.merge(remapped);
                } else {
                    LOGGER.warn("Refmap remapper could not find refmap file {}", refmap);
                }
            }
        }
        return new RefmapFiles(results, refmapFiles);
    }

    @Nullable
    private static String findRefmapOnClasspath(String resource, Path exclude, List<Path> libs) {
        for (Path lib : libs) {
            if (lib.equals(exclude)) {
                continue;
            }

            try {
                if (Files.isDirectory(lib)) {
                    Path path = lib.resolve(resource).normalize();
                    if (path.startsWith(lib) && Files.isRegularFile(path)) {
                        return Files.readString(path);
                    }
                } else if (Files.isRegularFile(lib)) {
                    try (FileSystem fs = FileSystems.newFileSystem(lib)) {
                        Path path = fs.getPath(resource);
                        if (Files.isRegularFile(path)) {
                            return Files.readString(path);
                        }
                    }
                }
            } catch (IOException | ProviderNotFoundException e) {
                LOGGER.debug("Could not look for refmap {} in {}", resource, lib, e);
            }
        }
        return null;
    }

    private static MappingAwareReferenceMapper.SimpleRefmap remapRefmapInPlace(String data,
            MappingAwareReferenceMapper remapper) {
        var refmap = GSON.fromJson(data, MappingAwareReferenceMapper.SimpleRefmap.class);
        return remapper.remap(refmap, Map.of(INTERMEDIARY_MAPPING_ENV, MOJ_MAPPING_ENV));
    }
}
