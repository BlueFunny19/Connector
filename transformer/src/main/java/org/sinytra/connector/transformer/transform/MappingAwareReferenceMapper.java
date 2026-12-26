package org.sinytra.connector.transformer.transform;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jetbrains.annotations.Nullable;

import net.neoforged.srgutils.IMappingFile;

import org.sinytra.connector.transformer.jar.IntermediateMapping;

public class MappingAwareReferenceMapper {
    private static final Pattern METHOD_REF_PATTERN = Pattern.compile(
            "^(?<owner>L.+?;)?+(?<name>[\\w$<>]+)?(?<desc>\\((?:\\[*(?:[ZCBSIFJD]|L[\\w/$]+;))*\\)(?:\\[*(?:[VZCBSIFJD]|L[\\w/$]+;)))?$");
    private static final Pattern FIELD_REF_PATTERN = Pattern
            .compile("^(?<owner>L[\\w/$]+;)?(?<name>\\w+):(?<desc>.+)$");

    private final IMappingFile mappingFile;
    private final IntermediateMapping flatMappings;

    public MappingAwareReferenceMapper(IMappingFile mappingFile, IntermediateMapping flatMappings) {
        this.mappingFile = mappingFile;
        this.flatMappings = flatMappings;
    }

    public SimpleRefmap remap(SimpleRefmap refmap, Map<String, String> replacements) {
        Map<String, Map<String, String>> mappings = remapReferences(refmap.mappings);
        Map<String, Map<String, Map<String, String>>> data = new HashMap<>();
        for (Map.Entry<String, Map<String, Map<String, String>>> entry : refmap.data.entrySet()) {
            String key = entry.getKey();
            data.put(replacements.getOrDefault(key, key), remapReferences(entry.getValue()));
        }
        return new SimpleRefmap(mappings, data);
    }

    private Map<String, Map<String, String>> remapReferences(Map<String, Map<String, String>> map) {
        Map<String, Map<String, String>> mapped = new HashMap<>();
        for (Map.Entry<String, Map<String, String>> entry : map.entrySet()) {
            Map<String, String> refEntries = new HashMap<>();
            for (Map.Entry<String, String> refEntry : entry.getValue().entrySet()) {
                String reference = refEntry.getValue();
                refEntries.put(refEntry.getKey(), remapRef(reference));
            }
            mapped.put(entry.getKey(), refEntries);
        }
        return mapped;
    }

    private String remapRef(String reference) {
        Matcher method = METHOD_REF_PATTERN.matcher(reference);
        if (method.matches()) {
            return remapEntry(method, false);
        }

        Matcher field = FIELD_REF_PATTERN.matcher(reference);
        if (field.matches()) {
            return remapEntry(field, true);
        }

        return this.mappingFile.remapClass(reference);
    }

    private String remapEntry(Matcher matcher, boolean field) {
        String owner = matcher.group("owner");
        String name = matcher.group("name");
        String desc = matcher.group("desc");

        String mappedOwner = owner != null ? this.mappingFile.remapDescriptor(owner) : "";
        String mappedName = name != null ? mapMember(owner, name, desc, field) : "";
        String mappedDesc = desc != null ? this.mappingFile.remapDescriptor(desc) : "";
        return mappedOwner + mappedName + (field ? ":" : "") + mappedDesc;
    }

    private String mapMember(@Nullable String owner, String name, @Nullable String desc, boolean field) {
        // Intermediary reuses some names, including field_28859 in ServerLevel and Items.
        if (owner != null && desc != null) {
            var type = this.mappingFile.getClass(owner.substring(1, owner.length() - 1));
            if (type != null) {
                var member = field ? type.getField(name) : type.getMethod(name, desc);
                if (member != null) {
                    return member.getMapped();
                }
            }
        }

        // Inherited and ownerless selectors can still be resolved by their descriptor.
        String mapped = field ? this.flatMappings.mapField(name, desc) : this.flatMappings.mapMethod(name, desc);
        return Objects.requireNonNullElse(mapped, name);
    }

    public static class SimpleRefmap {
        public final Map<String, Map<String, String>> mappings;
        public final Map<String, Map<String, Map<String, String>>> data;

        @SuppressWarnings("unused")
        public SimpleRefmap() {
            this.mappings = new HashMap<>();
            this.data = new HashMap<>();
        }

        public SimpleRefmap(Map<String, Map<String, String>> mappings,
                Map<String, Map<String, Map<String, String>>> data) {
            this.mappings = mappings;
            this.data = data;
        }

        public SimpleRefmap merge(SimpleRefmap other) {
            Map<String, Map<String, String>> mergeMappings = new HashMap<>(this.mappings);
            mergeMappings.putAll(other.mappings);
            Map<String, Map<String, Map<String, String>>> mergeData = new HashMap<>(this.data);
            mergeData.putAll(other.data);
            return new SimpleRefmap(mergeMappings, mergeData);
        }
    }
}
