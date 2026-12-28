package org.sinytra.connector.transformer.jar;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import com.mojang.logging.LogUtils;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.srgutils.IMappingFile;

public class IntermediateMapping {
    private static final Map<String, IntermediateMapping> INTERMEDIATE_MAPPINGS_CACHE = new ConcurrentHashMap<>();
    // Filter out non-obfuscated method names used in mapping namespaces as those don't need
    // to be remapped and will only cause issues with our barebones find/replace remapper
    private static final Map<String, Collection<String>> MAPPING_PREFIXES = Map.of(
            "intermediary", Set.of("net/minecraft/class_", "field_", "method_", "comp_"));
    private static final Logger LOGGER = LogUtils.getLogger();

    // Original -> Mapped
    private final Map<String, String> mappings;
    // Original + Descriptor -> Mapped
    private final Map<String, String> extendedMappings;

    public static IntermediateMapping get(String sourceNamespace) {
        return INTERMEDIATE_MAPPINGS_CACHE.computeIfAbsent(sourceNamespace, namespace -> {
            LOGGER.debug(JarTransformer.TRANSFORM_MARKER, "Creating flat intermediate mapping for namespace {}",
                    namespace);
            return create(FabricLoaderImpl.INSTANCE.getMappingResolver().getCurrentMap(namespace), namespace);
        });
    }

    static IntermediateMapping create(IMappingFile file, String namespace) {
        Collection<String> prefixes = MAPPING_PREFIXES.get(namespace);
        Map<String, String> resolved = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        nodes(file).filter(node -> prefixes.stream().anyMatch(node.getOriginal()::startsWith))
                .forEach(node -> putUnique(resolved, ambiguous, node.getOriginal(), node.getMapped()));

        // Revisit all overloads, including earlier descriptors which happened to map to the same name.
        Map<String, String> extended = new HashMap<>();
        if (!ambiguous.isEmpty()) {
            Set<String> conflicts = new HashSet<>();
            nodes(file).filter(node -> ambiguous.contains(node.getOriginal()))
                    .forEach(node -> putUnique(extended, conflicts, getMappingKey(node), node.getMapped()));
        }
        return new IntermediateMapping(resolved, extended);
    }

    private static Stream<IMappingFile.INode> nodes(IMappingFile file) {
        return file.getClasses().stream().flatMap(cls -> Stream.concat(Stream.of(cls),
                Stream.concat(cls.getFields().stream(), cls.getMethods().stream())));
    }

    private static void putUnique(Map<String, String> names, Set<String> conflicts, String key, String value) {
        if (!conflicts.contains(key)) {
            String previous = names.putIfAbsent(key, value);
            if (previous != null && !previous.equals(value)) {
                names.remove(key);
                conflicts.add(key);
            }
        }
    }

    private static String getMappingKey(IMappingFile.INode node) {
        if (node instanceof IMappingFile.IField field) {
            String desc = field.getDescriptor();
            return field.getOriginal() + (desc != null ? ":" + desc : "");
        } else if (node instanceof IMappingFile.IMethod method) {
            return method.getOriginal() + Objects.requireNonNullElse(method.getDescriptor(), "");
        }
        return node.getOriginal();
    }

    public IntermediateMapping(Map<String, String> mappings, Map<String, String> extendedMappings) {
        this.mappings = mappings;
        this.extendedMappings = extendedMappings;
    }

    @Nullable
    public String map(String name) {
        return this.mappings.get(name);
    }

    @Nullable
    public String mapField(String name, @Nullable String desc) {
        String mapped = this.mappings.get(name);
        if (mapped == null) {
            String qualifier = name + ":" + desc;
            return this.extendedMappings.get(qualifier);
        }
        return mapped;
    }

    public String mapMethodOrDefault(String name, String desc) {
        String mapped = mapMethod(name, desc);
        return mapped != null ? mapped : name;
    }

    @Nullable
    public String mapMethod(String name, String desc) {
        String mapped = this.mappings.get(name);
        if (mapped == null) {
            String qualifier = name + desc;
            return this.extendedMappings.get(qualifier);
        }
        return mapped;
    }
}
