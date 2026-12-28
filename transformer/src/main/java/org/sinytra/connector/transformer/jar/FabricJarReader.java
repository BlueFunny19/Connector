package org.sinytra.connector.transformer.jar;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.metadata.CustomValue;
import net.fabricmc.loader.api.metadata.CustomValue.CvType;
import net.fabricmc.loader.impl.metadata.DependencyOverrides;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.ModMetadataParser;
import net.fabricmc.loader.impl.metadata.ParseMetadataException;
import net.fabricmc.loader.impl.metadata.VersionOverrides;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import org.sinytra.connector.transformer.DependencyConfiguration;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;
import org.sinytra.connector.transformer.transform.TransformerUtil;

public class FabricJarReader {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String LOOM_GENERATED_PROPERTY = "fabric-loom:generated";
    private static final String LOOM_REMAP_ATTRIBUTE = "Fabric-Loom-Remap";

    public static LoaderModMetadata readMetadata(JarFile jar, VersionOverrides versions, DependencyOverrides overrides,
            @Nullable DependencyConfiguration dependencies) throws IOException {
        try (var stream = jar.getInputStream(jar.getJarEntry(TransformerUtil.FABRIC_MOD_JSON))) {
            return ModMetadataParser.parseMetadata(preProcessMetadata(stream, dependencies), jar.getName(),
                    List.of(), versions, overrides, false);
        } catch (ParseMetadataException e) {
            throw new IOException("Invalid Fabric metadata in " + jar.getName(), e);
        }
    }

    public static FabricModFileMetadata readModMetadata(File input, TransformerEnvironment environment,
            @Nullable LoaderModMetadata discovered) throws IOException {
        try (var jarFile = new JarFile(input, false)) {
            var raw = discovered != null
                    ? discovered
                    : readMetadata(jarFile, environment.getVersionOverrides(),
                            environment.getDependencyOverrides().get(), environment.getDependencyConfiguration());
            var metadata = environment.wrapModMetadata(raw);
            boolean useExclusiveConfigs = hasMixinConfigOverrides(raw);
            var selectedConfigs = metadata.getMixinConfigs(environment.getEnvType());
            Set<String> knownConfigs = new HashSet<>(metadata.getMixinConfigs(EnvType.CLIENT));
            knownConfigs.addAll(metadata.getMixinConfigs(EnvType.SERVER));
            // Generated mixins must go to the declared configs before any dynamically discovered fallback.
            Set<String> configs = new LinkedHashSet<>(selectedConfigs);
            boolean containsAT = jarFile.getEntry(TransformerUtil.AT_PATH) != null;

            Set<String> refmaps = new LinkedHashSet<>();
            Set<String> mixinPackages = new HashSet<>();
            Set<String> mixinClasses = new HashSet<>();
            Set<String> transformMixinClasses = useExclusiveConfigs ? new HashSet<>() : null;

            for (String configName : configs) {
                ZipEntry entry = jarFile.getEntry(configName);
                if (entry != null) {
                    Set<String> configMixinClasses = new HashSet<>();
                    readMixinConfigPackages(input, jarFile, entry, refmaps, mixinPackages, configMixinClasses);

                    mixinClasses.addAll(configMixinClasses);
                    if (useExclusiveConfigs) {
                        transformMixinClasses.addAll(configMixinClasses);
                    }
                }
            }

            if (!useExclusiveConfigs) {
                // Find additional configs that may not be listed in mod metadata
                jarFile.stream()
                        .forEach(entry -> {
                            String name = entry.getName();
                            // Already discovered and ignored due to env setting
                            if (knownConfigs.contains(name)) {
                                return;
                            }
                            if ((name.endsWith(".mixins.json") || name.startsWith("mixins.") && name.endsWith(".json"))
                                    && configs.add(name)) {
                                readMixinConfigPackages(input, jarFile, entry, refmaps, mixinPackages, mixinClasses);
                            }
                        });
            }

            Attributes manifestAttributes = Optional.ofNullable(jarFile.getManifest())
                    .map(Manifest::getMainAttributes)
                    .orElseGet(Attributes::new);
            boolean generated = isGeneratedLibraryJarMetadata(manifestAttributes, metadata);

            Set<String> externalRefmaps = new LinkedHashSet<>();
            for (String refmap : refmaps) {
                if (jarFile.getEntry(refmap) == null) {
                    externalRefmaps.add(refmap);
                }
            }

            return new FabricModFileMetadata(
                    metadata,
                    selectedConfigs,
                    configs,
                    refmaps,
                    externalRefmaps,
                    mixinPackages,
                    mixinClasses,
                    transformMixinClasses,
                    manifestAttributes,
                    containsAT,
                    generated);
        }
    }

    private static void readMixinConfigPackages(File input, JarFile jarFile, ZipEntry entry, Set<String> refmaps,
            Set<String> mixinPackages, Set<String> mixinClasses) {
        try (Reader reader = new InputStreamReader(jarFile.getInputStream(entry), StandardCharsets.UTF_8)) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
            if (json.has("refmap")) {
                String refmap = json.get("refmap").getAsString();
                refmaps.add(refmap);
            }
            if (json.has("package")) {
                String pkg = json.get("package").getAsString();
                if (pkg.isEmpty()) {
                    return;
                }
                mixinPackages.add(pkg.replace('.', '/') + '/');
                for (String type : List.of("mixins", "client", "server")) {
                    if (json.has(type)) {
                        for (JsonElement mixin : json.getAsJsonArray(type)) {
                            if (mixin.isJsonPrimitive()) {
                                String className = pkg + "." + mixin.getAsString();
                                mixinClasses.add(className.replace('.', '/'));
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.error("Error reading mixin config entry {} in file {}", entry.getName(), input.getAbsolutePath());
            throw new RuntimeException(t);
        }
    }

    public static boolean isGeneratedLibraryJarMetadata(Attributes manifestAttributes, LoaderModMetadata metadata) {
        CustomValue generatedValue = metadata.getCustomValue(LOOM_GENERATED_PROPERTY);
        if (generatedValue != null && generatedValue.getType() == CustomValue.CvType.BOOLEAN
                && generatedValue.getAsBoolean()) {
            String loomRemapAttribute = manifestAttributes.getValue(LOOM_REMAP_ATTRIBUTE);
            return loomRemapAttribute == null || !loomRemapAttribute.equals("true");
        }
        return false;
    }

    private static InputStream preProcessMetadata(InputStream ins, @Nullable DependencyConfiguration dependencies) {
        JsonObject root = JsonParser.parseReader(new InputStreamReader(ins, StandardCharsets.UTF_8)).getAsJsonObject();

        var transformer = new FabricMetadataTransformer(dependencies);
        transformer.prepareForDiscovery(root);

        String json = new Gson().toJson(root);
        return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean hasMixinConfigOverrides(LoaderModMetadata metadata) {
        return Optional.ofNullable(metadata.getCustomValue(FabricMetadataTransformer.OVERRIDES_PROPERTY))
                .map(val -> val.getType() == CvType.OBJECT && val.getAsObject().containsKey("mixins"))
                .orElse(false);
    }
}
