package org.sinytra.connector.transformer.transform;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.fabricmc.loader.api.SemanticVersion;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.impl.util.SystemProperties;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;

import net.neoforged.art.api.Transformer;

import org.sinytra.adapter.api.ClassTransformer;
import org.sinytra.adapter.api.DynamicPatches;
import org.sinytra.adapter.api.MethodPatch;
import org.sinytra.adapter.api.PatchEnvironment;
import org.sinytra.adapter.api.PatchResult;
import org.sinytra.adapter.api.Patcher;
import org.sinytra.adapter.model.constant.MixinAnnotations;
import org.sinytra.adapter.pipeline.ctx.PatchContextImpl;
import org.sinytra.adapter.types.FieldTypeUsageTransformer;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.patch.EnvironmentStripperTransformer;

public class MixinPatchTransformer implements Transformer {
    private static final String MIXINEXTRAS_MIN_VERSION = "0.5.0";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Logger LOGGER = LogUtils.getLogger();

    private final PatchEnvironment environment;
    @Nullable
    private final Collection<String> transformMixinClasses;

    // Applied to all classes including non-mixins
    private final List<ClassTransformer> classTransforms;
    // Applied to mixins only
    private final Patcher patcher;

    public MixinPatchTransformer(TransformerEnvironment runtimeEnvironment, PatchEnvironment environment,
            List<MethodPatch> patches, @Nullable Collection<String> transformMixinClasses) {
        this.environment = environment;
        this.transformMixinClasses = transformMixinClasses;

        this.classTransforms = Boolean.getBoolean(SystemProperties.DISABLE_ENVIRONMENT_STRIP)
                ? List.of(new FieldTypeUsageTransformer())
                : List.of(new EnvironmentStripperTransformer(runtimeEnvironment.getEnvType()),
                        new FieldTypeUsageTransformer());

        this.patcher = Patcher.builder(this.environment)
                .classTransformers(DynamicPatches.CLASS_PATCHES)
                .methodTransformers(DynamicPatches.methodTransformers(patches))
                .build();
    }

    public void finalize(Path zipRoot, Collection<String> configs,
            Map<String, MappingAwareReferenceMapper.SimpleRefmap> refmapFiles, Set<String> dirtyRefmaps)
            throws IOException {
        var generatedClasses = new ArrayList<>(this.environment.classGenerator().getGeneratedMixinClasses().keySet());
        generatedClasses.sort(String::compareTo);

        for (String config : configs) {
            Path entry = zipRoot.resolve(config);
            if (!Files.exists(entry)) {
                continue;
            }

            JsonObject json;
            try (Reader reader = Files.newBufferedReader(entry)) {
                json = JsonParser.parseReader(reader).getAsJsonObject();
            }
            boolean changed = requireMixinExtrasVersion(json, config);

            if (json.has("package") && !generatedClasses.isEmpty()) {
                String prefix = json.get("package").getAsString().replace('.', '/') + "/";
                JsonArray mixins = json.has("mixins") ? json.getAsJsonArray("mixins") : new JsonArray();
                // Multiple configurations can share a package. Emit each generated mixin once.
                boolean added = generatedClasses.removeIf(name -> {
                    if (!name.startsWith(prefix)) {
                        return false;
                    }
                    mixins.add(name.substring(prefix.length()).replace('/', '.'));
                    return true;
                });

                if (added) {
                    json.add("mixins", mixins);
                    changed = true;
                }
            }

            if (changed) {
                Files.writeString(entry, GSON.toJson(json));
            }
        }

        for (String name : dirtyRefmaps) {
            Path path = zipRoot.resolve(name);
            if (refmapFiles.containsKey(name) && Files.isRegularFile(path)) {
                Files.writeString(path, GSON.toJson(refmapFiles.get(name)));
            }
        }

        stripMissingProviders(zipRoot);
    }

    static void stripMissingProviders(Path zipRoot) throws IOException {
        Path services = zipRoot.resolve("META-INF/services");
        if (!Files.isDirectory(services)) {
            return;
        }

        try (Stream<Path> stream = Files.list(services)) {
            for (Path path : stream.filter(Files::isRegularFile).toList()) {
                List<String> providers = Files.readAllLines(path);
                boolean removed = providers.removeIf(line -> {
                    String provider = line.split("#", 2)[0].trim();
                    return !provider.isEmpty()
                            && !Files.isRegularFile(zipRoot.resolve(provider.replace('.', '/') + ".class"));
                });

                if (removed) {
                    if (providers.stream().allMatch(line -> line.isBlank() || line.stripLeading().startsWith("#"))) {
                        Files.delete(path);
                    } else {
                        Files.write(path, providers);
                    }
                }
            }
        }
    }

    static boolean requireMixinExtrasVersion(JsonObject json, String config) {
        JsonObject mixinExtras = json.get("mixinextras") instanceof JsonObject object ? object : new JsonObject();
        JsonElement declared = mixinExtras.has("minVersion")
                ? mixinExtras.get("minVersion")
                : json.get("minMixinExtrasVersion");
        if (declared != null && declared.isJsonPrimitive()
                && isGreaterOrEqual(declared.getAsString(), MIXINEXTRAS_MIN_VERSION)) {
            return false;
        }
        LOGGER.debug("Requiring MixinExtras {} in config {}", MIXINEXTRAS_MIN_VERSION, config);
        mixinExtras.addProperty("minVersion", MIXINEXTRAS_MIN_VERSION);
        json.add("mixinextras", mixinExtras);
        return true;
    }

    private static boolean isGreaterOrEqual(String version, String minimum) {
        try {
            return SemanticVersion.parse(version).compareTo((Version) SemanticVersion.parse(minimum)) >= 0;
        } catch (VersionParsingException e) {
            return false;
        }
    }

    @Override
    public ClassEntry process(ClassEntry entry) {
        PatchResult patchResult = PatchResult.PASS;

        String className = entry.getClassName();
        ClassReader reader = new ClassReader(entry.getData());
        ClassNode node = new ClassNode();
        reader.accept(node, 0);

        // Some mods generate their mixin configs at runtime, therefore we must scan all classes
        // regardless of whether they're listed in present config files (see Andromeda)
        if (isMixinClass(node)
                && (this.transformMixinClasses == null || this.transformMixinClasses.contains(className))) {
            PatchResult txResult = this.patcher.process(node);
            patchResult = patchResult.or(txResult);
        } else {
            for (ClassTransformer transform : this.classTransforms) {
                patchResult = patchResult
                        .or(transform.apply(node, new PatchContextImpl(node, null, List.of(), this.environment)));
            }
        }

        // TODO if a mixin method is extracted, roll back the status from compute frames to apply,
        // Alternatively, change the order of patches so that extractmixin comes first
        if (patchResult != PatchResult.PASS) {
            ClassWriter writer = new InheritingClassWriter(
                    ClassWriter.COMPUTE_MAXS
                            | (patchResult == PatchResult.COMPUTE_FRAMES ? ClassWriter.COMPUTE_FRAMES : 0),
                    this.environment);
            node.accept(writer);
            return ClassEntry.create(entry.getName(), entry.getTime(), writer.toByteArray());
        }

        return entry;
    }

    @Override
    public Collection<? extends Entry> getExtras() {
        List<Entry> entries = new ArrayList<>();
        this.environment.classGenerator().getGeneratedMixinClasses().forEach((name, cls) -> {
            this.patcher.process(cls.node());

            ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
            cls.node().accept(writer);
            byte[] bytes = writer.toByteArray();
            entries.add(ClassEntry.create(name + ".class", TransformerUtil.ZIP_TIME, bytes));
        });
        return entries;
    }

    private static boolean isMixinClass(ClassNode classNode) {
        if (classNode.invisibleAnnotations != null) {
            for (AnnotationNode annotation : classNode.invisibleAnnotations) {
                if (annotation.desc.equals(MixinAnnotations.MIXIN)) {
                    return true;
                }
            }
        }
        return false;
    }
}
