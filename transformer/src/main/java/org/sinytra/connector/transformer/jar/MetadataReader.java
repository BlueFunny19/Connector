package org.sinytra.connector.transformer.jar;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.stream.Collectors;

import com.electronwill.nightconfig.core.UnmodifiableCommentedConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.metadata.CustomValue;
import net.fabricmc.loader.impl.metadata.*;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarcontents.JarResource;
import net.neoforged.fml.loading.LogMarkers;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.fml.util.PathPrettyPrinting;

import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.transform.FabricMetadataTransformer;

public class MetadataReader {
    public static final String FMJ = "fabric.mod.json";
    public static final String PLACEHOLDER_PROPERTY = "connector:placeholder";
    private static final String LOOM_GENERATED_PROPERTY = "fabric-loom:generated";
    private static final String UNIMINED_GENERATED_PROPERTY = "unimined:generated";
    private static final String LOOM_REMAP_ATTRIBUTE = "Fabric-Loom-Remap";

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final FabricMetadataTransformer DISCOVERY = new FabricMetadataTransformer(null);
    private static final VersionOverrides VERSION_OVERRIDES = new VersionOverrides();
    private static final DependencyOverrides DEP_OVERRIDES = new DependencyOverrides(Path.of("nonexistent"));

    @Nullable
    public static LoaderModMetadata readModMetadata(JarContents jar) {
        Path path = jar.getPrimaryPath();

        JarResource fmj = jar.get(FMJ);
        if (fmj == null) {
            LOGGER.warn(LogMarkers.LOADING, "Mod file {} is missing {} file", path, FMJ);
            return null;
        }

        try (Reader reader = fmj.bufferedReader()) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
            // Discovery must see the same nested jars and mixin configuration overrides as the final jar.
            DISCOVERY.prepareForDiscovery(json);
            byte[] metadata = GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
            return ModMetadataParser.parseMetadata(new ByteArrayInputStream(metadata),
                    PathPrettyPrinting.prettyPrint(path),
                    Collections.emptyList(), VERSION_OVERRIDES, DEP_OVERRIDES, false);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read %s from %s".formatted(fmj, path), e);
        } catch (ParseMetadataException e) {
            throw new RuntimeException("Malformed %s from %s".formatted(fmj, path), e);
        }
    }

    public static boolean isNeoForgeMod(JarContents jar) {
        Manifest manifest = jar.getManifest();
        if (manifest != null) {
            if (manifest.getMainAttributes().containsKey(ModFile.TYPE)) {
                return true;
            }
        }

        if (jar.containsFile(JarModsDotTomlModFileReader.MODS_TOML)) {
            var modsToml = jar.get(JarModsDotTomlModFileReader.MODS_TOML);
            if (modsToml != null) {
                UnmodifiableCommentedConfig config;
                try (var reader = modsToml.bufferedReader()) {
                    config = TomlFormat.instance().createParser().parse(reader).unmodifiable();
                } catch (IOException e) {
                    LOGGER.error("Failed to read {} from {}", modsToml, jar.getPrimaryPath(), e);
                    return true;
                }

                return !config.contains(List.of("properties", PLACEHOLDER_PROPERTY));
            }
        }

        return false;
    }

    public static FabricModFileMetadata readJarMetadata(JarContents jar, LoaderModMetadata metadata,
            TransformerEnvironment environment) {
        Map<EnvType, Collection<String>> envMixinConfigs = Map.of(
                EnvType.CLIENT, metadata.getMixinConfigs(EnvType.CLIENT),
                EnvType.SERVER, metadata.getMixinConfigs(EnvType.SERVER));
        Set<String> allConfigs = envMixinConfigs.values().stream()
                .flatMap(Collection::stream)
                .collect(Collectors.toSet());
        Set<String> configs = new LinkedHashSet<>(envMixinConfigs.get(environment.getEnvType()));

        Set<String> refmaps = new LinkedHashSet<>();
        Set<String> mixinPackages = new HashSet<>();
        Set<String> mixinClasses = new HashSet<>();

        // Keep declared configurations first. Plugins may also discover configs dynamically.
        jar.visitContent((relativePath, resource) -> {
            if (!allConfigs.contains(relativePath) && (relativePath.endsWith(".mixins.json")
                    || relativePath.startsWith("mixins.") && relativePath.endsWith(".json"))) {
                configs.add(relativePath);
            }
        });
        for (String config : configs) {
            JarResource resource = jar.get(config);
            if (resource != null) {
                MixinConfigData data = readMixinConfig(resource);
                refmaps.addAll(data.refmaps());
                mixinPackages.addAll(data.packages());
                mixinClasses.addAll(data.classes());
            }
        }

        Manifest manifest = jar.getManifest();
        Attributes manifestAttributes = manifest == null ? new Attributes() : manifest.getMainAttributes();
        boolean generated = isGeneratedLibraryJarMetadata(manifest, metadata);

        return new FabricModFileMetadata(
                metadata,
                configs,
                refmaps,
                mixinPackages,
                mixinClasses,
                manifestAttributes,
                generated);
    }

    public static boolean isGeneratedLibraryJarMetadata(@Nullable Manifest manifest, LoaderModMetadata metadata) {
        return (isGenerated(metadata, LOOM_GENERATED_PROPERTY) || isGenerated(metadata, UNIMINED_GENERATED_PROPERTY))
                && (manifest == null
                        || !Boolean.parseBoolean(manifest.getMainAttributes().getValue(LOOM_REMAP_ATTRIBUTE)))
                && metadata.getEntrypointKeys().isEmpty() && metadata.getClassTweaker() == null
                && metadata.getMixinConfigs(EnvType.CLIENT).isEmpty()
                && metadata.getMixinConfigs(EnvType.SERVER).isEmpty()
                && metadata.getJars().isEmpty();
    }

    private static boolean isGenerated(LoaderModMetadata metadata, String key) {
        CustomValue value = metadata.getCustomValue(key);
        return value != null && value.getType() == CustomValue.CvType.BOOLEAN && value.getAsBoolean();
    }

    private static MixinConfigData readMixinConfig(JarResource file) {
        Set<String> refmaps = new HashSet<>();
        Set<String> packages = new HashSet<>();
        Set<String> classes = new HashSet<>();

        try (Reader reader = file.bufferedReader()) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();

            if (json.has("refmap")) {
                String refmap = json.get("refmap").getAsString();
                refmaps.add(refmap);
            }

            if (json.has("package")) {
                String pkg = json.get("package").getAsString();
                if (!pkg.isEmpty()) {
                    String pkgPath = pkg.replace('.', '/') + '/';
                    packages.add(pkgPath);
                }

                for (String type : List.of("mixins", "client", "server")) {
                    if (json.has(type)) {
                        for (JsonElement mixin : json.getAsJsonArray(type)) {
                            if (mixin.isJsonPrimitive()) {
                                String className = pkg + "." + mixin.getAsString();
                                classes.add(className.replace('.', '/'));
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.error("Error reading mixin config entry {}", file);
            throw new RuntimeException(t);
        }

        return new MixinConfigData(refmaps, packages, classes);
    }

    private record MixinConfigData(Set<String> refmaps, Set<String> packages, Set<String> classes) {
    }
}
