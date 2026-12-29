package org.sinytra.connector.transformer.jar;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntFunction;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;

import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;

public final class FabricCandidateSelection {
    private FabricCandidateSelection() {
    }

    public static <T> List<T> select(List<T> candidates, Function<T, LoaderModMetadata> metadata,
            ToIntFunction<T> depth, EnvType side, Collection<String> nativeIds) {
        // Keep the first eligible occurrence's ID order, even when a later candidate replaces it.
        var selected = new LinkedHashMap<String, T>();
        for (T candidate : candidates) {
            LoaderModMetadata info = metadata.apply(candidate);
            String id = info.getId();
            if (!info.loadsInEnvironment(side) || nativeIds.contains(FabricMetadataTransformer.normalizeModId(id))) {
                continue;
            }
            T previous = selected.get(id);
            if (previous != null) {
                int version = info.getVersion().compareTo(metadata.apply(previous).getVersion());
                if (version < 0 || version == 0 && depth.applyAsInt(candidate) >= depth.applyAsInt(previous)) {
                    continue;
                }
            }
            selected.put(id, candidate);
        }
        return List.copyOf(selected.values());
    }
}
