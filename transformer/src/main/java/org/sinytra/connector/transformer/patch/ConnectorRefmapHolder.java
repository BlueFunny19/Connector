package org.sinytra.connector.transformer.patch;

import java.util.Map;
import java.util.Optional;

import org.sinytra.adapter.api.RefmapHolder;
import org.sinytra.connector.transformer.transform.MappingAwareReferenceMapper;

public class ConnectorRefmapHolder implements RefmapHolder {
    private final MappingAwareReferenceMapper.SimpleRefmap merged;
    private final Map<String, MappingAwareReferenceMapper.SimpleRefmap> refmapFiles;

    public ConnectorRefmapHolder(MappingAwareReferenceMapper.SimpleRefmap merged,
            Map<String, MappingAwareReferenceMapper.SimpleRefmap> refmapFiles) {
        this.merged = merged;
        this.refmapFiles = refmapFiles;
    }

    @Override
    public synchronized String remap(String cls, String reference) {
        String cleanReference = reference.replace(" ", "");
        return Optional.ofNullable(this.merged.mappings.get(cls))
                .or(() -> Optional.ofNullable(this.merged.mappings.get(cls.replace('.', '/'))))
                .map(map -> map.get(cleanReference))
                .orElse(reference);
    }

    @Override
    public synchronized void copyEntries(String from, String to) {
        copyMapEntries(this.merged, from, to);
        for (var refmap : this.refmapFiles.values()) {
            copyMapEntries(refmap, from, to);
        }
    }

    private static void copyMapEntries(MappingAwareReferenceMapper.SimpleRefmap refmap, String from, String to) {
        copyClass(refmap.mappings, from, to);
        for (var mappings : refmap.data.values()) {
            copyClass(mappings, from, to);
        }
    }

    private static void copyClass(Map<String, Map<String, String>> mappings, String from, String to) {
        var references = mappings.get(from);
        if (references != null) {
            mappings.put(to, references);
        }
    }
}
