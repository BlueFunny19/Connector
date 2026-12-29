package org.sinytra.connector.transformer.transform;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
import com.google.gson.JsonPrimitive;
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

import org.sinytra.adapter.api.DynamicPatches;
import org.sinytra.adapter.api.MethodPatch;
import org.sinytra.adapter.api.MixinClassGenerator.GeneratedClass;
import org.sinytra.adapter.api.PatchEnvironment;
import org.sinytra.adapter.api.PatchResult;
import org.sinytra.adapter.api.Patcher;
import org.sinytra.adapter.model.constant.MixinAnnotations;
import org.sinytra.adapter.pipeline.ctx.PatchContextImpl;
import org.sinytra.adapter.types.FieldTypeUsageTransformer;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.patch.EnvironmentStripperTransformer;
import org.sinytra.connector.transformer.patch.SimpleRefmap;

public class MixinPatchTransformer implements Transformer {
    private static final String MIXINEXTRAS_MIN_VERSION = "0.5.0";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Logger LOGGER = LogUtils.getLogger();

    private final PatchEnvironment environment;

    @Nullable
    private final EnvironmentStripperTransformer environmentStripper;
    private final FieldTypeUsageTransformer fieldTypes = new FieldTypeUsageTransformer();
    private final Patcher patcher;

    public MixinPatchTransformer(TransformerEnvironment runtimeEnvironment, PatchEnvironment environment,
            List<MethodPatch> patches) {
        this.environment = environment;

        this.environmentStripper = Boolean.getBoolean(SystemProperties.DISABLE_ENVIRONMENT_STRIP)
                ? null
                : new EnvironmentStripperTransformer(runtimeEnvironment.getEnvType());

        this.patcher = Patcher.builder(this.environment)
                .classTransformers(DynamicPatches.CLASS_PATCHES)
                .methodTransformers(DynamicPatches.methodTransformers(patches))
                .build();
    }

    public void finalize(Path zipRoot, Collection<String> configs, Collection<String> oppositeSideConfigs,
            Map<String, SimpleRefmap> refmapFiles, Collection<String> dirtyRefmaps)
            throws IOException {
        updateMixinConfigs(zipRoot, configs, oppositeSideConfigs,
                this.environment.classGenerator().getGeneratedMixinClasses().values());

        // A class worker may copy refmap entries while ART is processing resources on another thread.
        // Serialize the final maps only after all class workers have finished.
        for (String refmap : dirtyRefmaps) {
            Path path = zipRoot.resolve(refmap);
            if (Files.isRegularFile(path)) {
                Files.writeString(path, GSON.toJson(refmapFiles.get(refmap)));
            }
        }

        stripMissingProviders(zipRoot);
    }

    static void updateMixinConfigs(Path zipRoot, Collection<String> configs, Collection<String> oppositeSideConfigs,
            Collection<GeneratedClass> generated) throws IOException {
        Map<Path, JsonObject> owners = new LinkedHashMap<>();
        Map<Path, JsonObject> changed = new LinkedHashMap<>();
        for (String config : configs) {
            Path entry = zipRoot.resolve(config);
            if (!Files.exists(entry)) {
                continue;
            }

            JsonObject json = readMixinConfig(entry);
            if (requireMixinExtrasVersion(json, config)) {
                changed.put(entry, json);
            }
            if (!generated.isEmpty() && json.has("package")) {
                owners.put(entry, json);
            }
        }

        if (!generated.isEmpty()) {
            Set<String> inactiveOwners = null;
            var sorted = new ArrayList<>(generated);
            sorted.sort(Comparator.comparing(GeneratedClass::generatedName));
            for (var mixin : sorted) {
                Path fallback = registerDeclaredMixin(mixin, owners, changed);
                if (fallback != null) {
                    if (inactiveOwners == null) {
                        inactiveOwners = readInactiveMixinOwners(zipRoot, configs, oppositeSideConfigs);
                    }
                    if (!inactiveOwners.contains(mixin.originalName())) {
                        // A plugin may supply an undeclared mixin dynamically.
                        var json = owners.get(fallback);
                        addMixin(json, "mixins", mixin);
                        changed.put(fallback, json);
                    }
                }
            }
        }
        for (var entry : changed.entrySet()) {
            Files.writeString(entry.getKey(), GSON.toJson(entry.getValue()));
        }
    }

    private static JsonObject readMixinConfig(Path path) throws IOException {
        try (Reader reader = Files.newBufferedReader(path)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static Set<String> readInactiveMixinOwners(Path zipRoot, Collection<String> configs,
            Collection<String> oppositeSideConfigs) throws IOException {
        if (oppositeSideConfigs.isEmpty()) {
            return Set.of();
        }
        Set<String> owners = new HashSet<>();
        var sections = List.of("mixins", "client", "server");
        for (String config : oppositeSideConfigs) {
            if (configs.contains(config)) {
                continue;
            }
            Path path = zipRoot.resolve(config);
            if (!Files.exists(path)) {
                continue;
            }
            JsonObject json = readMixinConfig(path);
            if (!json.has("package")) {
                continue;
            }
            String prefix = json.get("package").getAsString().replace('.', '/') + "/";
            for (String side : sections) {
                if (json.get(side) instanceof JsonArray entries) {
                    for (JsonElement entry : entries) {
                        if (entry instanceof JsonPrimitive name && name.isString()) {
                            owners.add(prefix + name.getAsString().replace('.', '/'));
                        }
                    }
                }
            }
        }
        return owners;
    }

    // Return the first config for this package only when no active config declares the source.
    @Nullable
    private static Path registerDeclaredMixin(GeneratedClass mixin, Map<Path, JsonObject> configs,
            Map<Path, JsonObject> changed) {
        Path fallback = null;
        boolean client = false;
        boolean server = false;
        for (var entry : configs.entrySet()) {
            var json = entry.getValue();
            String prefix = json.get("package").getAsString().replace('.', '/') + "/";
            if (!mixin.generatedName().startsWith(prefix)) {
                continue;
            }
            if (fallback == null) {
                fallback = entry.getKey();
            }
            if (!mixin.originalName().startsWith(prefix)) {
                continue;
            }
            var original = new JsonPrimitive(mixin.originalName().substring(prefix.length()).replace('/', '.'));
            boolean common = declares(json, "mixins", original);
            boolean addClient = !client && (common || declares(json, "client", original));
            boolean addServer = !server && (common || declares(json, "server", original));
            if (!addClient && !addServer) {
                continue;
            }

            // The same source can be declared on both sides, even in separate configurations.
            if (common && addClient && addServer) {
                addMixin(json, "mixins", mixin);
            } else {
                if (addClient) {
                    addMixin(json, "client", mixin);
                }
                if (addServer) {
                    addMixin(json, "server", mixin);
                }
            }
            changed.put(entry.getKey(), json);
            client |= addClient;
            server |= addServer;
            if (client && server) {
                return null;
            }
        }

        return !client && !server ? fallback : null;
    }

    private static boolean declares(JsonObject config, String side, JsonPrimitive original) {
        return config.get(side) instanceof JsonArray entries && entries.contains(original);
    }

    private static void addMixin(JsonObject config, String side, GeneratedClass mixin) {
        if (!config.has(side)) {
            config.add(side, new JsonArray());
        }
        int prefix = config.get("package").getAsString().length() + 1;
        config.getAsJsonArray(side).add(mixin.generatedName().substring(prefix).replace('/', '.'));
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
        ClassReader reader = new ClassReader(entry.getData());
        ClassNode node = new ClassNode();
        reader.accept(node, 0);

        // Mixin resolves method owners during preprocessing. Remove opposite-side methods first
        // so a server never tries to resolve client-only references in a common mixin.
        PatchResult patchResult = this.environmentStripper == null
                ? PatchResult.PASS
                : this.environmentStripper.process(node);

        // Some mods generate their mixin configs at runtime, therefore we must scan all classes
        // regardless of whether they're listed in present config files (see Andromeda)
        if (isMixinClass(node)) {
            patchResult = patchResult.or(this.patcher.process(node));
        } else {
            var context = new PatchContextImpl(node, null, List.of(), this.environment);
            patchResult = patchResult.or(this.fieldTypes.apply(node, context));
        }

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
