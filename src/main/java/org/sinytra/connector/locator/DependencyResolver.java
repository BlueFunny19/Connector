package org.sinytra.connector.locator;

import static cpw.mods.modlauncher.api.LambdaExceptionUtils.uncheck;

import java.lang.module.ModuleDescriptor;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.common.base.Suppliers;
import com.google.common.collect.BiMap;
import com.google.common.collect.HashBiMap;
import com.mojang.logging.LogUtils;
import cpw.mods.jarhandling.SecureJar;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.FMLModMetadata;
import net.fabricmc.loader.impl.discovery.BuiltinMetadataWrapper;
import net.fabricmc.loader.impl.discovery.ModCandidateImpl;
import net.fabricmc.loader.impl.discovery.ModResolutionException;
import net.fabricmc.loader.impl.discovery.ModResolver;
import net.fabricmc.loader.impl.game.GameProvider;
import net.fabricmc.loader.impl.metadata.BuiltinModMetadata;
import net.fabricmc.loader.impl.metadata.DependencyOverrides;
import net.fabricmc.loader.impl.metadata.VersionOverrides;
import net.fabricmc.loader.impl.util.version.VersionParser;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import net.neoforged.fml.ModLoadingException;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;

import org.sinytra.connector.ConnectorEarlyLoader;
import org.sinytra.connector.transformer.DependencyConfiguration;
import org.sinytra.connector.transformer.jar.JarTransformer.TransformableJar;

public final class DependencyResolver {
    private static final String MIXINEXTRAS_MODID = "mixinextras";
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final VersionOverrides VERSION_OVERRIDES = new VersionOverrides();
    public static final Supplier<DependencyOverrides> DEPENDENCY_OVERRIDES = Suppliers
            .memoize(() -> loadConfigFile("fabric_loader_dependencies.json",
                    () -> new DependencyOverrides(FMLPaths.CONFIGDIR.get())));

    record Selection(List<TransformableJar> jars, Set<String> ids) {
    }

    static Selection resolveDependencies(Map<String, TransformableJar> jars,
            Map<String, ModOrigin> origins, Collection<IModFile> loadedMods,
            Map<IModFile, FabricModsDiscoverer.Source> nativeOrigins,
            List<FabricModsDiscoverer.Candidate> disabled) {
        var candidates = createCandidates(jars, origins);

        var nativeMods = loadedMods.stream()
                .flatMap(modFile -> modFile.getModFileInfo() != null ? modFile.getModInfos().stream() : Stream.empty())
                .toList();
        var installed = nativeMods.stream().map(IModInfo::getModId).collect(Collectors.toSet());
        Stream<ModCandidateImpl> forgeCandidates = nativeMods.stream().map(mod -> {
            var file = mod.getOwningFile().getFile();
            var metadata = nativeMetadata(mod, installed);
            var source = nativeOrigins.get(file);
            if (source == null) {
                return ModCandidateImpl.createPlain(List.of(file.getFilePath()), metadata, false, List.of());
            }

            var parent = candidates.get(jars.get(source.origin().getParentModId()));
            var child = ModCandidateImpl.createNested(source.origin().getParentSubLocation(), source.path(), metadata,
                    List.of());
            child.addParent(parent);
            parent.getNestedMods().add(child);
            return child;
        });
        Stream<ModCandidateImpl> builtinCandidates = Stream
                .of(createJavaMod(), createFabricLoaderMod(), createMixinExtrasMod(loadedMods))
                .filter(Objects::nonNull);

        List<ModCandidateImpl> allCandidates = Stream
                .of(candidates.values().stream(), forgeCandidates, builtinCandidates)
                .flatMap(Function.identity()).toList();

        EnvType envType = FabricLoader.getInstance().getEnvironmentType();
        try {
            List<ModCandidateImpl> resolved = ModResolver.resolve(allCandidates, envType, disabledCandidates(disabled));
            List<TransformableJar> candidateJars = resolved.stream()
                    .map(candidates.inverse()::get)
                    .filter(Objects::nonNull)
                    .toList();
            LOGGER.info("Dependency resolution found {} candidates to load", candidateJars.size());
            return new Selection(candidateJars,
                    resolved.stream().map(ModCandidateImpl::getId).collect(Collectors.toSet()));
        } catch (ModResolutionException e) {
            throw new ModLoadingException(
                    ConnectorEarlyLoader.createLoadingIssue(e, "{0}", false, e.getMessage().replace("\t", "  ")));
        }
    }

    static Set<String> missingParents(FabricModsDiscoverer.Result scan, DependencyConfiguration dependencies) {
        var unavailable = new HashSet<String>();
        for (var mod : scan.mods()) {
            if (!mod.source().nested()) {
                continue;
            }
            for (var dep : mod.metadata().getDependencies()) {
                if (dep.getKind() != ModDependency.Kind.DEPENDS) {
                    continue;
                }
                String id = dep.getModId();
                if (id.equals("java") || id.equals("fabricloader") || id.equals(MIXINEXTRAS_MODID)
                        || dependencies.knownMods().contains(id) || dependencies.findAlternative(id) != null) {
                    continue;
                }
                // Loader can soften a legacy dependency disabled for the current environment.
                if (mod.metadata().getSchemaVersion() < 2 && scan.disabled().stream()
                        .anyMatch(other -> other.metadata().getId().equals(id)
                                && dep.matches(other.metadata().getVersion()))) {
                    continue;
                }
                unavailable.add(mod.id());
                break;
            }
        }
        return unavailable;
    }

    private static BuiltinMetadataWrapper nativeMetadata(IModInfo mod, Set<String> installed) {
        var metadata = new FMLModMetadata(mod);
        // Match FabricLoaderImpl.addFmlMods: an alias cannot displace a real native ID or its version.
        var aliases = metadata.getProvides().stream().filter(id -> !installed.contains(id)).toList();
        return new BuiltinMetadataWrapper(metadata) {
            @Override
            public Collection<String> getProvides() {
                return aliases;
            }
        };
    }

    private static Map<String, Set<ModCandidateImpl>> disabledCandidates(
            List<FabricModsDiscoverer.Candidate> disabled) {
        Map<String, Set<ModCandidateImpl>> result = new HashMap<>();
        for (var candidate : disabled) {
            var mod = ModCandidateImpl.createPlain(List.of(candidate.source().path()), candidate.metadata(), false,
                    List.of());
            result.computeIfAbsent(mod.getId(), key -> new HashSet<>()).add(mod);
        }
        return result;
    }

    private static BiMap<TransformableJar, ModCandidateImpl> createCandidates(Map<String, TransformableJar> jars,
            Map<String, ModOrigin> origins) {
        BiMap<TransformableJar, ModCandidateImpl> candidates = HashBiMap.create();
        for (var entry : jars.entrySet()) {
            var jar = entry.getValue();
            var origin = origins.get(entry.getKey());
            var metadata = jar.modPath().metadata().modMetadata();
            var path = jar.input().toPath();
            var children = new ArrayList<ModCandidateImpl>();

            if (origin.getKind() == ModOrigin.Kind.NESTED && jars.containsKey(origin.getParentModId())) {
                candidates.put(jar,
                        ModCandidateImpl.createNested(origin.getParentSubLocation(), path, metadata, children));
            } else {
                candidates.put(jar, ModCandidateImpl.createPlain(List.of(path), metadata, false, children));
            }
        }

        // A later mod can provide a newer copy of a child. Link only the selected copies.
        for (var entry : jars.entrySet()) {
            var origin = origins.get(entry.getKey());
            if (origin.getKind() != ModOrigin.Kind.NESTED) {
                continue;
            }

            var parent = candidates.get(jars.get(origin.getParentModId()));
            var child = candidates.get(entry.getValue());
            if (parent != null && child.addParent(parent)) {
                parent.getNestedMods().add(child);
            }
        }
        return candidates;
    }

    private static ModCandidateImpl createJavaMod() {
        ModMetadata metadata = new BuiltinModMetadata.Builder("java",
                System.getProperty("java.specification.version").replaceFirst("^1\\.", ""))
                .setName(System.getProperty("java.vm.name"))
                .build();
        GameProvider.BuiltinMod builtinMod = new GameProvider.BuiltinMod(
                Collections.singletonList(Paths.get(System.getProperty("java.home"))), metadata);

        return ModCandidateImpl.createBuiltin(builtinMod, VERSION_OVERRIDES, DEPENDENCY_OVERRIDES.get());
    }

    private static ModCandidateImpl createFabricLoaderMod() {
        String version = Objects.requireNonNull(EmbeddedDependencies.getFabricLoaderVersion(),
                "Missing Fabric-Loader-Version in Connector manifest");
        ModMetadata metadata = new BuiltinModMetadata.Builder("fabricloader", parseVersionUnchecked(version))
                .setName("Fabric Loader")
                .build();
        GameProvider.BuiltinMod builtinMod = new GameProvider.BuiltinMod(
                Collections.singletonList(Path.of(
                        uncheck(() -> FabricLoader.class.getProtectionDomain().getCodeSource().getLocation().toURI()))),
                metadata);

        return ModCandidateImpl.createBuiltin(builtinMod, VERSION_OVERRIDES, DEPENDENCY_OVERRIDES.get());
    }

    @Nullable
    private static ModCandidateImpl createMixinExtrasMod(Collection<IModFile> loadedMods) {
        SecureJar mixinExJar = loadedMods.stream()
                .map(IModFile::getSecureJar)
                .filter(j -> j.name().contains(MIXINEXTRAS_MODID))
                .findFirst()
                .orElse(null);
        if (mixinExJar == null) {
            return null;
        }

        String version = mixinExJar.moduleDataProvider().descriptor().version()
                .map(ModuleDescriptor.Version::toString)
                .orElse(null);

        ModMetadata metadata = new BuiltinModMetadata.Builder(MIXINEXTRAS_MODID, parseVersionUnchecked(version))
                .setName(mixinExJar.name())
                .build();
        GameProvider.BuiltinMod builtinMod = new GameProvider.BuiltinMod(List.of(mixinExJar.getPrimaryPath()),
                metadata);

        return ModCandidateImpl.createBuiltin(builtinMod, VERSION_OVERRIDES, DEPENDENCY_OVERRIDES.get());
    }

    private static <T> T loadConfigFile(String name, Supplier<T> supplier) {
        try {
            return supplier.get();
        } catch (Throwable t) {
            throw new ModLoadingException(
                    ConnectorEarlyLoader.createGenericLoadingIssue(t, "Invalid config file " + name));
        }
    }

    private static Version parseVersionUnchecked(String str) {
        try {
            return VersionParser.parse(str, true);
        } catch (VersionParsingException e) {
            throw new RuntimeException(e);
        }
    }
}
